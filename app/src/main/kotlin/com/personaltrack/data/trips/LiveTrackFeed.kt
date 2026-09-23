package com.personaltrack.data.trips

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.stats.LiveTrack
import com.personaltrack.stats.LiveTrackPresenter
import com.personaltrack.stats.TrackPresenter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.withContext

/**
 * The trip being recorded, presented once for every live screen (Record, the global map, the Stats
 * session card): the trip that is RECORDING in Room, its points as [TripDao.observePoints] re-emits
 * them on every insert, and the "Smoothed tracks" setting, fed through one [LiveTrackPresenter].
 *
 * Cold: every collection runs its own [LiveTrackPresenter] and its own Room subscriptions, so it must
 * be shared. [com.personaltrack.data.AppContainer.liveTrack] does that with `WhileSubscribed`, which
 * is what stops all of this — Room re-queries included — when no screen is looking. Sampled at
 * [sampleMillis] like the per-screen flows it replaces: a burst of fixes costs one update, not one
 * per fix. The presentation itself runs on [Dispatchers.Default].
 */
class LiveTrackFeed(
    private val tripDao: TripDao,
    private val smoothedTracks: Flow<Boolean>,
    private val presenter: TrackPresenter,
    /** 0 disables sampling (tests driving a dispatcher whose virtual clock never advances). */
    private val sampleMillis: Long = DEFAULT_SAMPLE_MILLIS,
    /** Monotonic milliseconds, for [LiveTrackPresenter]'s re-smoothing throttle. */
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun observe(): Flow<LiveTrack> =
        flow {
            val live = LiveTrackPresenter(presenter::mslCorrected)
            val inputs = combine(activeTripPoints(), smoothedTracks) { active, smoothed -> Input(active.first, active.second, smoothed) }
            val sampled = if (sampleMillis > 0) inputs.sample(sampleMillis) else inputs
            emitAll(
                sampled.map { input ->
                    withContext(Dispatchers.Default) { live.update(input.tripId, input.points, input.smoothed, clock()) }
                },
            )
        }

    /** The RECORDING trip's id and points; resubscribes to the points only when that id changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun activeTripPoints(): Flow<Pair<Long?, List<TrackPointEntity>>> =
        tripDao.observeActiveTrip()
            .map { it?.id }
            .distinctUntilChanged()
            .flatMapLatest { id ->
                if (id == null) flowOf(null to emptyList()) else tripDao.observePoints(id).map { points -> id to points }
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
