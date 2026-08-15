package com.personaltrack.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.ExplorationEngine
import com.personaltrack.stats.Granularity
import com.personaltrack.stats.SpeedEngine
import com.personaltrack.stats.SpeedRecords
import com.personaltrack.stats.StatsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Observes completed trips so the screen refreshes whenever a new trip lands, running
 * [StatsEngine]/[ExplorationEngine] off the main thread. Also overlays the trip currently
 * RECORDING (if any) onto the totals in real time, without paying for a heavy recompute on every
 * GPS fix.
 *
 * Two recompute tiers, both driven by the same `combine` collector (never two concurrent
 * collectors, so a heavy recompute in flight can never be raced/overwritten by a lighter one that
 * started after it):
 *  - **heavy**: [StatsEngine.hourlyProfile]/[StatsEngine.weekdayProfile]/[ExplorationEngine], plus
 *    [SpeedEngine.speedRecords]'s points-needing `topSpeedMps`/`topSpeedDate` fields — all need
 *    [TripDao.getAllPoints] — every stored point of every completed trip. Runs only when the
 *    completed-trips list actually changed (reference check against the previous emission), i.e.
 *    once per finished/edited trip, never per fix.
 *  - **light**: [StatsEngine.periodSeries]/[StatsEngine.records], plus [SpeedRecords]'s trip-only
 *    fields ([SpeedEngine.globalAvgMovingSpeedMps]/[SpeedEngine.fastestTrip]) — all only need each
 *    trip's startTs/distanceMeters/movingTimeMillis, no points at all. Cheap enough to re-run on
 *    every [recordingState] tick (each GPS fix while RECORDING): re-derived over `completed trips +
 *    a synthetic trip mirroring the live snapshot`, so the totals/period chart/speed records reflect
 *    the in-progress trip immediately. Re-running [StatsEngine.hourlyProfile] et al. per fix would
 *    mean an [TripDao.getAllPoints] database read on every fix — a contresens this split avoids.
 *
 * `topSpeedMps`/`topSpeedDate` sit in neither tier alone: the *stored* value only ever comes from
 * the heavy, points-based recompute (real fixes, real noise-filtering — see [SpeedEngine.topSpeedMps]),
 * but a session in progress can already be faster than any completed trip. [liveBoostedSpeedRecords]
 * folds [RecordingSnapshot.topSpeedMps] — [com.personaltrack.recording.TrackPointProcessor]'s own
 * live running max, propagated fix by fix — into whichever tier just ran, so the displayed record is
 * always `max(last heavy recompute's stored value, the live snapshot's)`, dated today when the live
 * value wins. It never lowers the record: a fresh session starts its own max at 0 and simply doesn't
 * raise the bar until it actually beats the standing one.
 */
class StatsViewModel(
    private val tripDao: TripDao,
    private val recordingState: StateFlow<RecordingSnapshot>,
) : ViewModel() {
    private var completedTrips: List<TripEntity> = emptyList()
    private var activeTrip: TripEntity? = null
    private var snapshot: RecordingSnapshot = RecordingSnapshot()
    private var granularity: Granularity = Granularity.WEEK

    private val _state = MutableStateFlow<StatsUiState>(StatsUiState.Loading)
    val state: StateFlow<StatsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                tripDao.observeCompletedTrips(),
                tripDao.observeActiveTrip(),
                recordingState,
            ) { completed, active, liveSnapshot -> Triple(completed, active, liveSnapshot) }
                .collect { (completed, active, liveSnapshot) ->
                    val tripsChanged = completed !== completedTrips
                    completedTrips = completed
                    activeTrip = active
                    snapshot = liveSnapshot

                    if (tripsChanged) {
                        val points = withContext(Dispatchers.IO) { tripDao.getAllPoints() }
                        _state.value =
                            withContext(Dispatchers.Default) {
                                StatsUiState.Loaded(
                                    granularity = granularity,
                                    periodSeries = StatsEngine.periodSeries(currentTrips(), granularity),
                                    records = StatsEngine.records(currentTrips()),
                                    hourlyProfile = StatsEngine.hourlyProfile(completed, points),
                                    weekdayProfile = StatsEngine.weekdayProfile(completed),
                                    exploration = ExplorationEngine.explorationStats(points),
                                    speedRecords = liveBoostedSpeedRecords(SpeedEngine.speedRecords(completed, points)),
                                )
                            }
                    } else {
                        val current = _state.value
                        if (current !is StatsUiState.Loaded) return@collect
                        _state.value =
                            withContext(Dispatchers.Default) {
                                current.copy(
                                    periodSeries = StatsEngine.periodSeries(currentTrips(), granularity),
                                    records = StatsEngine.records(currentTrips()),
                                    speedRecords = liveBoostedSpeedRecords(current.speedRecords),
                                )
                            }
                    }
                }
        }
    }

    fun selectGranularity(newGranularity: Granularity) {
        val current = _state.value
        if (granularity == newGranularity || current !is StatsUiState.Loaded) return
        granularity = newGranularity
        viewModelScope.launch {
            val newSeries = withContext(Dispatchers.Default) { StatsEngine.periodSeries(currentTrips(), newGranularity) }
            _state.value = current.copy(granularity = newGranularity, periodSeries = newSeries)
        }
    }

    /** Completed trips, plus a synthetic trip mirroring the live snapshot while a trip is
     *  RECORDING — consumed only by the light tier ([StatsEngine.periodSeries]/[StatsEngine.records]/
     *  [liveBoostedSpeedRecords]'s trip-only fields), never by the heavy, points-based engines (see
     *  class doc). */
    private fun currentTrips(): List<TripEntity> {
        val overlay = liveOverlay() ?: return completedTrips
        return completedTrips + overlay
    }

    private fun liveOverlay(): TripEntity? {
        val active = activeTrip ?: return null
        if (snapshot.status != RecordingStatus.RECORDING) return null
        return active.copy(distanceMeters = snapshot.distanceMeters, movingTimeMillis = snapshot.movingTimeMillis)
    }

    /** Recomputes [base]'s trip-only fields ([SpeedRecords.globalAvgMovingSpeedMps]/[SpeedRecords.fastestTrip]/
     *  [SpeedRecords.fastestTripAvgSpeedMps]) over [currentTrips] — same light-tier treatment as
     *  [StatsEngine.records] — and folds the live snapshot's own top speed into
     *  [SpeedRecords.topSpeedMps]/[SpeedRecords.topSpeedDate] (see class doc). [base] is either a
     *  fresh heavy recompute's output (ground truth, no live boost yet) or the previous tick's
     *  already-boosted [SpeedRecords]; either way `maxOf` against it is safe — never lowers the
     *  displayed record, only ever raises it once the live session actually exceeds it. */
    private fun liveBoostedSpeedRecords(base: SpeedRecords): SpeedRecords {
        val trips = currentTrips()
        val fastest = SpeedEngine.fastestTrip(trips)
        val liveTopSpeedMps = if (snapshot.status == RecordingStatus.RECORDING) snapshot.topSpeedMps else 0.0
        val topSpeedMps = maxOf(base.topSpeedMps, liveTopSpeedMps)
        return base.copy(
            globalAvgMovingSpeedMps = SpeedEngine.globalAvgMovingSpeedMps(trips),
            fastestTrip = fastest,
            fastestTripAvgSpeedMps = fastest?.let { SpeedEngine.avgMovingSpeedMps(it) } ?: 0.0,
            topSpeedMps = topSpeedMps,
            topSpeedDate = if (topSpeedMps > base.topSpeedMps) LocalDate.now() else base.topSpeedDate,
        )
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    StatsViewModel(container.tripDao, container.recordingController.state) as T
            }
    }
}
