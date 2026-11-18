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
import kotlinx.coroutines.delay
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
    /** Wait before the eager orphan recovery: lets a `START_STICKY` restart's service come up first and
     *  keep its trip (see [ORPHAN_RECOVERY_GRACE_MILLIS]). Tests pass 0. */
    orphanRecoveryGraceMillis: Long = ORPHAN_RECOVERY_GRACE_MILLIS,
    /** Called with the trip id and its last stored point's time once orphan recovery finalized a trip that was
     *  recording (never on a clean stop): the app records the "interrupted recording" notice there. */
    private val onOrphanFinalized: suspend (tripId: Long, lastPointTs: Long) -> Unit = { _, _ -> },
) : RecordingController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val state: StateFlow<RecordingSnapshot> = RecordingState.snapshot

    /** The `init` block's own orphan-recovery launch is exactly the fire-and-forget timing the class
     *  doc above tells tests to avoid — but this one runs unconditionally from the constructor, so
     *  there is no twin to call directly instead. Exposed so a test can [Job.join] it in `setUp()`,
     *  before inserting any trip of its own, rather than racing an arbitrary IO-dispatcher delay. */
    internal val orphanRecoveryJob: Job

    /** The orphan recovery runs once per process, the first of the delayed launch below, [startInternal]
     *  and [resumeInternal]: a RECORDING trip can only be orphaned by an earlier process, and a later run
     *  could finalize a trip this process just started before its service came up. Guarded by
     *  [ActiveTripLock]. */
    private var recoveryPending = true

    init {
        orphanRecoveryJob =
            scope.launch {
                delay(orphanRecoveryGraceMillis)
                recoverOrphanTripIfAny()
            }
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
     * declared on purpose) is finalized from whatever points made it to disk. Skipped when a
     * [RecordingService] is alive in this process: that is a `START_STICKY` restart, which adopts and
     * continues the trip (see [ActiveTripLock] for why the two can never both act on it).
     */
    internal suspend fun recoverOrphanTripIfAny() = ActiveTripLock.withLock { recoverOrphanLocked() }

    private suspend fun recoverOrphanLocked() {
        if (!recoveryPending) return
        recoveryPending = false
        if (ActiveTripLock.serviceAlive) return
        val active = tripDao.getActiveTrip() ?: return
        completeTrip(active.id)
        val finalized = tripDao.getTrip(active.id) ?: return
        runCatching { onOrphanFinalized(active.id, finalized.endTs ?: finalized.startTs) }
    }

    internal suspend fun startInternal() {
        val started =
            ActiveTripLock.withLock {
                // A start inside the recovery's grace period at a cold start finalizes the orphan now
                // instead of being refused by it.
                recoverOrphanLocked()
                if (tripDao.getActiveTrip() != null) return@withLock false
                val now = System.currentTimeMillis()
                val tripId = tripDao.insertTrip(TripEntity(startTs = now, state = TripState.RECORDING))
                RecordingState.snapshot.value =
                    RecordingSnapshot(
                        status = RecordingStatus.RECORDING,
                        tripId = tripId,
                        startedAtTs = now,
                    )
                true
            }
        if (started) context.startForegroundService(Intent(context, RecordingService::class.java))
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
        val resumed = ActiveTripLock.withLock { reopenLocked(tripId) }
        if (resumed) context.startForegroundService(Intent(context, RecordingService::class.java))
    }

    private suspend fun reopenLocked(tripId: Long): Boolean {
        recoverOrphanLocked()
        if (tripDao.getActiveTrip() != null) return false
        val trip = tripDao.getTrip(tripId) ?: return false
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
                // stored fix, since a resume within the time-gap threshold would otherwise continue
                // the old session's segment (see TrackPointProcessor.seed's forceSegmentBreakOnNextFix).
                resumed = true,
            )
        return true
    }

    internal suspend fun stopInternal() {
        // Under the lock so a service adopting the trip during a restart either publishes its snapshot
        // before this reset or sees the trip COMPLETED and stops (ActiveTripLock.runIfStillRecording).
        ActiveTripLock.withLock {
            val tripId = RecordingState.snapshot.value.tripId ?: tripDao.getActiveTrip()?.id
            if (tripId != null) {
                // Wait out whatever point insert RecordingService still has in flight before reading points
                // back: without this, a fix mid-insert when Stop is pressed would be refused once the trip
                // is COMPLETED and silently missing from distanceMeters/endTs. See PendingWrites' own doc.
                PendingWrites.lastInsert?.join()
                completeTrip(tripId)
            }
            RecordingState.snapshot.value = RecordingSnapshot()
        }
        context.stopService(Intent(context, RecordingService::class.java))
    }

    /** No-op unless [tripId] is still RECORDING (see [TripDao.completeRecordingTrip]). */
    private suspend fun completeTrip(tripId: Long) {
        tripDao.completeRecordingTrip(tripId) { trip, points ->
            val result = TripFinalizer.finalize(trip.startTs, points)
            trip.copy(endTs = result.endTs, distanceMeters = result.distanceMeters, movingTimeMillis = result.movingTimeMillis)
        }
    }

    companion object {
        /** Longer than the gap between `Application.onCreate` and the restarted service's `onCreate` in the
         *  same process (milliseconds; the service is created right after the application binds), with a
         *  wide margin for a device under the memory pressure that killed the process. Its only cost: a
         *  genuine orphan stays RECORDING that long after a cold start, unless the user starts or resumes
         *  first, which recovers it at once. If the service still comes up later, the recovery wins and
         *  the service stops: the session ends, safely. */
        const val ORPHAN_RECOVERY_GRACE_MILLIS = 10_000L
    }
}
