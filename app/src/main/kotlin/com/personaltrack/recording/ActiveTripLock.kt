package com.personaltrack.recording

import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Who may act on the RECORDING trip within this process. A trip left RECORDING is an orphan exactly
 * when no live [RecordingService] in this process writes into it: that liveness is process memory
 * ([serviceAlive]), which dies with the process that owned the trip, so it needs no stored owner or
 * heartbeat. [RecordingControllerImpl]'s orphan recovery checks it and finalizes under [withLock];
 * the service reads the trip it adopts under the same lock ([adoptActiveTrip]). A `START_STICKY`
 * restart therefore either resumes the trip (the service came up first: the recovery skips it) or
 * ends it (the recovery finalized it first: the service finds no RECORDING trip and stops), never
 * both. Every fix the service then stores goes through [TripDao.insertPointIfRecording], and its
 * adoption is only published while the trip is still RECORDING ([runIfStillRecording]), so a user's
 * stop during the restart cannot leave a COMPLETED trip receiving points or a ghost RECORDING
 * snapshot.
 */
internal object ActiveTripLock {
    private val mutex = Mutex()

    /** True from [RecordingService.onCreate] to its `onDestroy`. Android runs `Application.onCreate`
     *  (hence the recovery's launch) before any component of the process, but the recovery itself runs
     *  on IO afterwards, so only this flag, read under the lock, orders the two. */
    @Volatile
    var serviceAlive = false

    suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock { block() }

    /** The service's read of the trip it is about to adopt: under the lock, so it can never see a trip
     *  the orphan recovery is halfway through finalizing. */
    suspend fun adoptActiveTrip(tripDao: TripDao): TripEntity? = withLock { tripDao.getActiveTrip() }

    /** Runs [block] under the lock only while trip [tripId] is still RECORDING; false otherwise. The
     *  controller's stop finalizes and resets the snapshot under the same lock, so whatever [block]
     *  publishes is either superseded by that stop or never published. */
    suspend fun runIfStillRecording(
        tripDao: TripDao,
        tripId: Long,
        block: () -> Unit,
    ): Boolean =
        withLock {
            val recording = tripDao.getTrip(tripId)?.state == TripState.RECORDING
            if (recording) block()
            recording
        }
}
