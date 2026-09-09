package com.personaltrack.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.ExplorationEngine
import com.personaltrack.stats.Granularity
import com.personaltrack.stats.SpeedEngine
import com.personaltrack.stats.SpeedRecords
import com.personaltrack.stats.StatsEngine
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.TripSummary
import com.personaltrack.stats.TripSummaryCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Every Stats section — including the points-based ones (hourly/weekday rhythms, exploration, top
 * speed) — updates live while a trip is RECORDING, not just once it lands as a completed trip.
 * Two data sources feed one unified recompute, run entirely off the main thread:
 *
 *  - **Completed-trip cache** ([completedPoints]): rebuilt only when [TripDao.observeCompletedTrips]
 *    emits a *new* list reference (once per finished/edited/deleted trip, never per fix) via a
 *    single [TripDao.getAllPoints] read, filtered down to points whose `tripId` belongs to a
 *    completed trip. The filter is load-bearing, not defensive: [TripDao.getAllPoints] returns
 *    every stored point regardless of the owning trip's state, including a RECORDING trip's
 *    already-persisted points, and [com.personaltrack.recording.RecordingController.resume] flips a
 *    previously COMPLETED trip back to RECORDING (same id, points kept) — without the filter, that
 *    trip's history would sit in both this cache and the live flow below at once and get counted
 *    twice.
 *  - **Live flow** ([TripDao.observePoints]): [TripDao.observeActiveTrip] mapped to just the active
 *    trip's id, `distinctUntilChanged`, then `flatMapLatest`'d to [TripDao.observePoints] (empty flow
 *    when there is none). Keying on the id alone — not on every [recordingState] tick — means the
 *    query only resubscribes on start/stop/resume; Room's own invalidation tracker pushes a fresh
 *    emission each time the recording service inserts a point while RECORDING, with no polling.
 *
 * Every combine tick (completed trips + active trip + live points + [recordingState]) reruns *all*
 * engines — [StatsEngine.periodSeries]/[StatsEngine.records]/[StatsEngine.hourlyProfile]/
 * [StatsEngine.weekdayProfile], [ExplorationEngine.explorationStats], [SpeedEngine.speedRecords] —
 * over `completed trips + a synthetic trip mirroring the live snapshot` and `completedPoints
 * (cached) + live points (current session only)`. No code path outside the cache-rebuild branch
 * ever calls [TripDao.getAllPoints]: a GPS fix only ever grows the small, already-loaded live-points
 * list, never triggers a full-table read.
 *
 * **Throttling**: recomputing every engine on every fix would mean re-deriving hourly/weekday/
 * exploration/speed profiles (all O(total points)) many times a second. The combine flow is
 * throttled with a hand-rolled `conflate()` + post-emission `delay([liveSampleMillis])` loop rather
 * than `Flow.sample()`: `sample()` ticks on a fixed wall-clock timer, so it would delay even the
 * very first, cold-start emission by up to a full period before the screen shows anything; `debounce`
 * never fires while fixes keep arriving continuously (a few seconds apart, well under any reasonable
 * debounce window), defeating the point entirely. `conflate()` + `delay()` processes the first tick
 * immediately, then guarantees at least [liveSampleMillis] between recomputes while always resuming
 * from the freshest buffered emission once the cooldown ends.
 *
 * **Presentation.** [sessionSummary] describes one trip and shows its altitude range and its
 * ascent/descent, so it runs on presented points ([TrackPresenter]) and re-derives itself when the
 * smoothing toggle flips. Every other section here does not: [StatsEngine], [ExplorationEngine] and
 * [SpeedEngine] read distance, time, position and speed and never touch [TrackPointEntity.altitude],
 * so presentation could only change them by moving the geometry — which would make the period
 * totals disagree with each trip's own stored [TripEntity.distanceMeters], the number the recording
 * pipeline owns and that a display preference must not redefine. They stay on raw points.
 *
 * `topSpeedMps` is the one field that can still legitimately diverge from the points-based recompute:
 * [liveBoostedSpeedRecords] folds in [RecordingSnapshot.topSpeedMps] — the live running max
 * propagated fix by fix by [com.personaltrack.recording.TrackPointProcessor], ahead of that fix's own
 * DB commit and the `observePoints` re-emission it triggers — as a `maxOf` safety net over whatever
 * [SpeedEngine.speedRecords] just derived from points. It never lowers the record.
 */
class StatsViewModel(
    private val tripDao: TripDao,
    private val recordingState: StateFlow<RecordingSnapshot>,
    /** The trip whose "Session" card [sessionSummary] describes — null when Stats was opened with no
     *  trip selected (bottom-bar tab), in which case [sessionSummary] stays null and the card is
     *  never shown. */
    private val tripId: Long? = null,
    /** Floor between two unified recomputes, in ms — see class doc's "Throttling" section. Exposed
     *  so tests can pass 0 (`delay(0)` returns without suspending, no virtual-clock dispatcher
     *  needed) and get a recompute on every combine tick instead of waiting out the real cooldown. */
    private val liveSampleMillis: Long = 2_000L,
    /** Read-side presentation of stored points (see [TrackPresenter]), applied to [sessionSummary]
     *  only — see the class doc's "Presentation" section. Defaults to a presenter with neither geoid
     *  nor DEM so a unit test can build this ViewModel without the Android-backed elevation sources. */
    private val presenter: TrackPresenter = TrackPresenter(),
    /** Mirrors [com.personaltrack.data.settings.SettingsRepository.smoothedTracksEnabled]; the
     *  session card re-derives itself whenever it flips. */
    private val smoothedTracks: Flow<Boolean> = flowOf(true),
) : ViewModel() {
    private var completedTrips: List<TripEntity> = emptyList()
    private var completedPoints: List<TrackPointEntity> = emptyList()
    private var activeTrip: TripEntity? = null
    private var livePoints: List<TrackPointEntity> = emptyList()
    private var snapshot: RecordingSnapshot = RecordingSnapshot()
    private var granularity: Granularity = Granularity.WEEK

    private val _state = MutableStateFlow<StatsUiState>(StatsUiState.Loading)
    val state: StateFlow<StatsUiState> = _state.asStateFlow()

    private val _sessionSummary = MutableStateFlow<SessionSummary?>(null)

    /** Backs the Stats "Session" card for [tripId] — see this class's own doc and [SessionSummary]. */
    val sessionSummary: StateFlow<SessionSummary?> = _sessionSummary.asStateFlow()

    init {
        viewModelScope.launch {
            val livePointsFlow =
                tripDao.observeActiveTrip()
                    .map { it?.id }
                    .distinctUntilChanged()
                    .flatMapLatest { id -> id?.let { tripDao.observePoints(it) } ?: flowOf(emptyList()) }

            combine(
                tripDao.observeCompletedTrips(),
                tripDao.observeActiveTrip(),
                livePointsFlow,
                recordingState,
            ) { completed, active, points, liveSnapshot -> LiveTick(completed, active, points, liveSnapshot) }
                .conflate()
                .collect { tick ->
                    applyTick(tick)
                    if (liveSampleMillis > 0) delay(liveSampleMillis)
                }
        }

        val id = tripId
        if (id != null) {
            viewModelScope.launch {
                recordingState
                    .map { it.tripId == id && it.status == RecordingStatus.RECORDING }
                    .distinctUntilChanged()
                    .flatMapLatest { isLive -> if (isLive) liveSessionSummary(id) else storedSessionSummary(id) }
                    .collect { _sessionSummary.value = it }
            }
        }
    }

    /** While [id] is the trip currently RECORDING: live snapshot fields + its points so far, sampled
     *  at [liveSampleMillis] rather than on every fix — see class doc's "Throttling" for why a raw
     *  per-fix recompute is avoided. [liveSampleMillis] <= 0 (tests) skips `sample()` entirely: it
     *  relies on a real wall-clock ticker that a virtual-time test dispatcher never advances on its
     *  own, same reasoning as the `delay(0)` short-circuit above. */
    private fun liveSessionSummary(id: Long): Flow<SessionSummary> {
        val pointsFlow = tripDao.observePoints(id)
        val sampledPoints = if (liveSampleMillis > 0) pointsFlow.sample(liveSampleMillis) else pointsFlow
        return combine(
            recordingState,
            tripDao.observeTrip(id),
            sampledPoints,
            smoothedTracks,
        ) { liveSnapshot, trip, points, smoothed ->
            SessionSummary(
                tripName = trip?.name,
                summary =
                    TripSummaryCalculator.compute(
                        rawPoints = points,
                        presented = withContext(Dispatchers.Default) { presenter.present(points, smoothed) },
                        distanceMeters = liveSnapshot.distanceMeters,
                        elapsedMillis = liveSnapshot.elapsedMillis,
                        movingMillis = liveSnapshot.movingTimeMillis,
                    ),
                live = true,
            )
        }
    }

    /** One-shot load for a trip that is not (or no longer) the live recording: its own stored
     *  distance/moving time, and elapsed derived from its timestamps — see [TripEntity.endTs]'s doc. */
    private fun storedSessionSummary(id: Long): Flow<SessionSummary?> =
        smoothedTracks.distinctUntilChanged().map { smoothed ->
            val trip = tripDao.getTrip(id)
            if (trip == null) {
                null
            } else {
                val raw = tripDao.getPoints(id)
                val presented = withContext(Dispatchers.Default) { presenter.present(raw, smoothed) }
                SessionSummary(
                    tripName = trip.name,
                    summary =
                        TripSummaryCalculator.compute(
                            rawPoints = raw,
                            presented = presented,
                            // Distance and moving time stay the trip's own stored numbers: the toggle
                            // presents what is displayed, it never rewrites what the recording measured.
                            distanceMeters = trip.distanceMeters,
                            elapsedMillis = (trip.endTs ?: trip.startTs) - trip.startTs,
                            movingMillis = trip.movingTimeMillis,
                        ),
                    live = false,
                )
            }
        }

    private suspend fun applyTick(tick: LiveTick) {
        val tripsChanged = tick.completed !== completedTrips
        completedTrips = tick.completed
        activeTrip = tick.active
        livePoints = tick.livePoints
        snapshot = tick.liveSnapshot

        if (tripsChanged) {
            val completedIds = tick.completed.mapTo(mutableSetOf()) { it.id }
            completedPoints =
                withContext(Dispatchers.IO) { tripDao.getAllPoints() }
                    .filter { it.tripId in completedIds }
        }

        _state.value = withContext(Dispatchers.Default) { recompute() }
    }

    /** Reruns every engine over [currentTrips]/[currentPoints] — see class doc. */
    private fun recompute(): StatsUiState.Loaded {
        val trips = currentTrips()
        val points = currentPoints()
        return StatsUiState.Loaded(
            granularity = granularity,
            periodSeries = StatsEngine.periodSeries(trips, points, granularity),
            records = StatsEngine.records(trips, points),
            hourlyProfile = StatsEngine.hourlyProfile(trips, points),
            weekdayProfile = StatsEngine.weekdayProfile(trips, points),
            exploration = ExplorationEngine.explorationStats(points),
            speedRecords = liveBoostedSpeedRecords(SpeedEngine.speedRecords(trips, points)),
        )
    }

    fun selectGranularity(newGranularity: Granularity) {
        val current = _state.value
        if (granularity == newGranularity || current !is StatsUiState.Loaded) return
        granularity = newGranularity
        viewModelScope.launch {
            val newSeries =
                withContext(Dispatchers.Default) { StatsEngine.periodSeries(currentTrips(), currentPoints(), newGranularity) }
            _state.value = current.copy(granularity = newGranularity, periodSeries = newSeries)
        }
    }

    /** Completed trips, plus a synthetic trip mirroring the live snapshot while a trip is RECORDING. */
    private fun currentTrips(): List<TripEntity> {
        val overlay = liveOverlay() ?: return completedTrips
        return completedTrips + overlay
    }

    /** [completedPoints] (cached) plus the active trip's own points (live, current session only).
     *  Raw on purpose — see the class doc's "Presentation" section. */
    private fun currentPoints(): List<TrackPointEntity> = completedPoints + livePoints

    private fun liveOverlay(): TripEntity? {
        val active = activeTrip ?: return null
        if (snapshot.status != RecordingStatus.RECORDING) return null
        return active.copy(distanceMeters = snapshot.distanceMeters, movingTimeMillis = snapshot.movingTimeMillis)
    }

    /** Folds [RecordingSnapshot.topSpeedMps] into [base] as a `maxOf` safety net — see class doc's
     *  last paragraph for why the points-based value in [base] can still lag it. Never lowers the
     *  displayed record. */
    private fun liveBoostedSpeedRecords(base: SpeedRecords): SpeedRecords {
        val liveTopSpeedMps = if (snapshot.status == RecordingStatus.RECORDING) snapshot.topSpeedMps else 0.0
        val topSpeedMps = maxOf(base.topSpeedMps, liveTopSpeedMps)
        return if (topSpeedMps == base.topSpeedMps) base else base.copy(topSpeedMps = topSpeedMps, topSpeedDate = LocalDate.now())
    }

    private data class LiveTick(
        val completed: List<TripEntity>,
        val active: TripEntity?,
        val livePoints: List<TrackPointEntity>,
        val liveSnapshot: RecordingSnapshot,
    )

    companion object {
        fun factory(
            container: AppContainer,
            tripId: Long?,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    StatsViewModel(
                        container.tripDao,
                        container.recordingController.state,
                        tripId = tripId,
                        presenter = container.trackPresenter,
                        smoothedTracks = container.settings.smoothedTracksEnabled,
                    ) as T
            }
    }
}

/**
 * The Stats "Session" card's content for one trip: [tripName] (null when never named), its
 * [summary], and whether that trip is the one currently RECORDING ([live]) — the card shows a
 * "Live" badge in that case. See [StatsViewModel.sessionSummary].
 */
data class SessionSummary(
    val tripName: String?,
    val summary: TripSummary,
    val live: Boolean,
)
