package com.personaltrack.recording

import android.content.Context
import android.content.Intent
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    init {
        scope.launch { recoverOrphanTripIfAny() }
    }

    override fun start() {
        scope.launch { startInternal() }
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

    internal suspend fun stopInternal() {
        val tripId = RecordingState.snapshot.value.tripId ?: tripDao.getActiveTrip()?.id
        val active = tripId?.let { tripDao.getTrip(it) }
        if (active != null) {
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
