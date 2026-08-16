package com.personaltrack.recording

import android.content.Context
import android.content.Intent
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Singleton [RecordingController] living in [com.personaltrack.data.AppContainer]. Owns the trip
 * row lifecycle (insert on start, finalize on stop) and starts/stops [RecordingService], which does
 * the actual location work and feeds [RecordingState] back. `start`/`stop` stay non-suspend per the
 * shared contract, so each wraps a suspend `*Internal` twin on [scope] — tests call the twins
 * directly to avoid depending on fire-and-forget coroutine timing.
 */
class RecordingControllerImpl(
    private val context: Context,
    private val tripDao: TripDao,
) : RecordingController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val state: StateFlow<RecordingSnapshot> = RecordingState.snapshot

    /** The `init` block's own orphan-recovery launch is exactly the fire-and-forget timing the class
     *  doc above tells tests to avoid — but this one runs unconditionally from the constructor, so
     *  there is no twin to call directly instead. Exposed so a test can [Job.join] it in `setUp()`,
     *  before inserting any trip of its own, rather than racing an arbitrary IO-dispatcher delay. */
    internal val orphanRecoveryJob: Job

    init {
        orphanRecoveryJob = scope.launch { recoverOrphanTripIfAny() }
    }

    override fun start() {
        scope.launch { startInternal() }
    }

    override fun resume(tripId: Long) {
        scope.launch { resumeInternal(tripId) }
    }

    override fun stop() {
        scope.launch { stopInternal() }
    }

    /**
     * A trip left RECORDING with no service to write into it (crash or reboot, no boot receiver
     * declared on purpose) is finalized from whatever points made it to disk. See recording/README
     * notes in the wave report for the accepted race with a STICKY service restart.
     */
    internal suspend fun recoverOrphanTripIfAny() {
        val active = tripDao.getActiveTrip() ?: return
        // Cold start: this runs once from the constructor, before any RecordingService has run in this
        // process, so PendingWrites.lastInsert is at its fresh default (null) -- nothing in flight to
        // wait for. Joined anyway for symmetry with stopInternal below and because it is a correct
        // no-op either way (see PendingWrites' own doc).
        PendingWrites.lastInsert?.join()
        finalizeTrip(active)
    }

    internal suspend fun startInternal() {
        if (tripDao.getActiveTrip() != null) return
        val now = System.currentTimeMillis()
        val tripId = tripDao.insertTrip(TripEntity(startTs = now, state = TripState.RECORDING))
        RecordingState.snapshot.value =
            RecordingSnapshot(
                status = RecordingStatus.RECORDING,
                tripId = tripId,
                startedAtTs = now,
            )
        context.startForegroundService(Intent(context, RecordingService::class.java))
    }

    /**
     * Reopens a COMPLETED trip: flips it back to RECORDING (clearing endTs so it reads as ongoing
     * again), publishes a fresh RECORDING snapshot pinned to *this* resume moment (not the trip's
     * original start), then starts [RecordingService], which adopts whatever trip is RECORDING —
     * same mechanism a plain [startInternal] relies on. [RecordingService.beginRecording] preserves
     * this snapshot's `startedAtTs` instead of overwriting it with the trip's original `startTs`, so
     * the displayed duration counts only the new session, not the trip's full history.
     */
    internal suspend fun resumeInternal(tripId: Long) {
        if (tripDao.getActiveTrip() != null) return
        val trip = tripDao.getTrip(tripId) ?: return
        tripDao.updateTrip(trip.copy(state = TripState.RECORDING, endTs = null))
        RecordingState.snapshot.value =
            RecordingSnapshot(
                status = RecordingStatus.RECORDING,
                tripId = trip.id,
                startedAtTs = System.currentTimeMillis(),
                distanceMeters = trip.distanceMeters,
                movingTimeMillis = trip.movingTimeMillis,
                // Unlike distanceMeters/movingTimeMillis above, TripEntity carries no stored top-speed
                // field to pre-seed from (it's derived from points, not persisted on the trip row):
                // left at its 0.0 default, corrected moments later once RecordingService.beginRecording
                // adopts the trip and re-seeds TrackPointProcessor from its persisted points.
                topSpeedMps = 0.0,
                // Consumed by RecordingService.beginRecording: forces a segment break on the next
                // accepted fix, since the provider often replays one near-identical to the old
                // session's last point, which would otherwise mask the resume gap (see
                // TrackPointProcessor.pendingSegmentBreak's doc).
                resumed = true,
            )
        context.startForegroundService(Intent(context, RecordingService::class.java))
    }

    internal suspend fun stopInternal() {
        val tripId = RecordingState.snapshot.value.tripId ?: tripDao.getActiveTrip()?.id
        val active = tripId?.let { tripDao.getTrip(it) }
        if (active != null) {
            // Wait out whatever point insert RecordingService still has in flight before reading points
            // back for finalizeTrip: without this, a fix mid-insert when Stop is pressed can land in
            // the DB after the trip is already finalized, silently missing from distanceMeters/endTs
            // (and, downstream, from StatsViewModel's completed-trip cache). See PendingWrites' own doc.
            PendingWrites.lastInsert?.join()
            finalizeTrip(active)
        }
        RecordingState.snapshot.value = RecordingSnapshot()
        context.stopService(Intent(context, RecordingService::class.java))
    }

    private suspend fun finalizeTrip(trip: TripEntity) {
        val points = tripDao.getPoints(trip.id)
        val result = TripFinalizer.finalize(trip.startTs, points)
        tripDao.updateTrip(
            trip.copy(
                endTs = result.endTs,
                distanceMeters = result.distanceMeters,
                movingTimeMillis = result.movingTimeMillis,
                state = TripState.COMPLETED,
            ),
        )
    }
}
