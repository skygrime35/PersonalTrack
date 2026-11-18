package com.personaltrack.data.trips

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.stats.LiveTrack
import com.personaltrack.stats.LiveTrackPresenter
import com.personaltrack.stats.TrackPresenter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext

/**
 * The trip being recorded, presented once for every live screen (Record, the global map, the Stats
 * session card): the trip that is RECORDING in Room, its points as [TripDao.observePoints] re-emits
 * them on every insert, and the "Smoothed tracks" setting, fed through one [LiveTrackPresenter].
 *
 * Cold: every collection runs its own Room subscriptions, so it must be shared.
 * [com.personaltrack.data.AppContainer.liveTrack] does that with `WhileSubscribed`, which is what
 * stops all of this — Room re-queries included — when no screen is looking. The presentation itself
 * is the feed's, not the collection's: [live] keeps its frozen smoothed prefix across collections, so
 * a screen coming back after the feed stopped costs the re-smoothing of what was recorded meanwhile
 * (plus a minute of overlap), not of the whole trip. Memory it keeps while stopped: the trip's stored
 * rows plus its presented copies, about twice what the last [LiveTrack] holds (a few MB for 8 h at
 * 1 s), released by the first presentation that sees the trip ended.
 *
 * Throttled at [sampleMillis] ([throttleLatest]): a burst of fixes costs one update, not one per fix,
 * but the first input of a collection goes through at once. When that update has a long tail to
 * smooth (the first presentation of a long trip, a cold start), [LiveTrackPresenter.preview] emits
 * the straight track first. The presentation runs on [Dispatchers.Default].
 */
class LiveTrackFeed(
    private val tripDao: TripDao,
    private val smoothedTracks: Flow<Boolean>,
    presenter: TrackPresenter,
    /** 0 disables throttling (tests driving a dispatcher whose virtual clock never advances). */
    private val sampleMillis: Long = DEFAULT_SAMPLE_MILLIS,
    /** Monotonic milliseconds, for [LiveTrackPresenter]'s re-smoothing throttle. */
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    /** Kept for the feed's lifetime; injectable so tests can count the smoothing work. Guarded by its
     *  own monitor: a cancelled collection's last update may still be running when the next starts. */
    private val live: LiveTrackPresenter = LiveTrackPresenter(presenter::mslCorrected),
) {
    fun observe(): Flow<LiveTrack> =
        flow {
            val inputs = combine(activeTripPoints(), smoothedTracks) { active, smoothed -> Input(active.first, active.second, smoothed) }
            val throttled = if (sampleMillis > 0) inputs.throttleLatest(sampleMillis) else inputs
            throttled.collect { input ->
                present { live.preview(input.tripId, input.points, input.smoothed, clock()) }?.let { emit(it) }
                emit(present { live.update(input.tripId, input.points, input.smoothed, clock()) })
            }
        }

    private suspend fun <T> present(block: () -> T): T = withContext(Dispatchers.Default) { synchronized(live) { block() } }

    /** The RECORDING trip's id and points; resubscribes to the points only when that id changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun activeTripPoints(): Flow<Pair<Long?, List<TrackPointEntity>>> =
        tripDao.observeActiveTrip()
            .map { it?.id }
            .distinctUntilChanged()
            .flatMapLatest { id ->
                if (id == null) flowOf(null to emptyList()) else tripDao.observePoints(id).map { points -> id to points }
            }

    /** The first value at once, then at most one per [periodMillis], always the latest: unlike `sample`,
     *  which holds even the first value back for up to a whole period. */
    private fun <T> Flow<T>.throttleLatest(periodMillis: Long): Flow<T> =
        conflate().transform { value ->
            emit(value)
            delay(periodMillis)
        }

    private data class Input(
        val tripId: Long?,
        val points: List<TrackPointEntity>,
        val smoothed: Boolean,
    )

    companion object {
        /** Same cadence the live screens sampled the trip at before this feed existed. */
        const val DEFAULT_SAMPLE_MILLIS = 1_000L

        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
