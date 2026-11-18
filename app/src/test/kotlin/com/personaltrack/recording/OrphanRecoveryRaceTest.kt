package com.personaltrack.recording

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A `START_STICKY` restart after a process death against [RecordingControllerImpl]'s orphan recovery
 * (see [ActiveTripLock]). The restarted [RecordingService] is not run (fused location under
 * Robolectric); its side is played by the exact calls it makes, in its order: [ActiveTripLock.serviceAlive]
 * in `onCreate`, [ActiveTripLock.adoptActiveTrip] then [ActiveTripLock.runIfStillRecording] in
 * `beginRecording`, [TripDao.insertPointIfRecording] per stored fix. Each controller here is built over
 * a database already holding the orphan, i.e. a fresh process, with a 0 grace (the grace only biases
 * which side comes first; these tests force each order explicitly).
 */
@RunWith(RobolectricTestRunner::class)
class OrphanRecoveryRaceTest {
    private lateinit var db: PersonalTrackDatabase
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val dao get() = db.tripDao()

    @Before
    fun setUp() {
        resetProcessState()
        db = Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
        resetProcessState()
    }

    private fun resetProcessState() {
        RecordingState.snapshot.value = RecordingSnapshot()
        PendingWrites.lastInsert = null
        ActiveTripLock.serviceAlive = false
    }

    /** The trip a dead process left RECORDING, with two stored points. */
    private suspend fun orphan(): Long {
        val tripId = dao.insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
        dao.insertPoint(point(tripId, 1_000L, 45.0))
        dao.insertPoint(point(tripId, 2_000L, 45.001))
        return tripId
    }

    private fun point(
        tripId: Long,
        ts: Long,
        lat: Double,
    ) = TrackPointEntity(tripId = tripId, ts = ts, lat = lat, lon = 5.0, segment = 0)

    private fun controller(tripDao: TripDao = dao) = RecordingControllerImpl(context, tripDao, orphanRecoveryGraceMillis = 0L)

    @Test
    fun `service first - the recovery skips the trip and the restart keeps recording into it`() =
        runBlocking {
            val tripId = orphan()
            ActiveTripLock.serviceAlive = true
            val adopted = ActiveTripLock.adoptActiveTrip(dao)

            controller().orphanRecoveryJob.join()

            assertEquals(tripId, adopted?.id)
            assertTrue(ActiveTripLock.runIfStillRecording(dao, tripId) {})
            assertTrue(dao.insertPointIfRecording(point(tripId, 3_000L, 45.002)))
            assertEquals(TripState.RECORDING, dao.getTrip(tripId)!!.state)
            assertEquals(3, dao.getPoints(tripId).size)
        }

    @Test
    fun `recovery first - the trip is finalized and the restarted service finds nothing to adopt`() =
        runBlocking {
            val tripId = orphan()
            controller().orphanRecoveryJob.join()
            ActiveTripLock.serviceAlive = true

            assertNull(ActiveTripLock.adoptActiveTrip(dao))
            assertFalse(dao.insertPointIfRecording(point(tripId, 3_000L, 45.002)))
            val trip = dao.getTrip(tripId)!!
            assertEquals(TripState.COMPLETED, trip.state)
            assertEquals(2_000L, trip.endTs)
            assertEquals(2, dao.getPoints(tripId).size)
        }

    @Test
    fun `service created while the recovery is mid-finalization waits for it and adopts nothing`() =
        runBlocking {
            val tripId = orphan()
            // Holds the recovery inside the lock, after its serviceAlive check, at its read of the trip.
            val recoveryReading = CompletableDeferred<Unit>()
            val releaseRecovery = CompletableDeferred<Unit>()
            val gated =
                object : TripDao by dao {
                    override suspend fun getActiveTrip(): TripEntity? {
                        recoveryReading.complete(Unit)
                        releaseRecovery.await()
                        return dao.getActiveTrip()
                    }
                }
            val recovery = controller(gated).orphanRecoveryJob
            withTimeout(5_000L) { recoveryReading.await() }

            ActiveTripLock.serviceAlive = true
            val adoption = async(Dispatchers.Default) { ActiveTripLock.adoptActiveTrip(dao) }
            repeat(10) { yield() }
            // Before the fix the service's read was unguarded: it saw the trip RECORDING here and kept
            // inserting into it after the recovery marked it COMPLETED.
            assertFalse(adoption.isCompleted)

            releaseRecovery.complete(Unit)
            recovery.join()
            assertNull(adoption.await())
            assertEquals(TripState.COMPLETED, dao.getTrip(tripId)!!.state)
            assertFalse(dao.insertPointIfRecording(point(tripId, 3_000L, 45.002)))
        }

    @Test
    fun `cold start with a genuine orphan and no service still finalizes it`() =
        runBlocking {
            val tripId = orphan()

            controller().orphanRecoveryJob.join()

            val trip = dao.getTrip(tripId)!!
            assertEquals(TripState.COMPLETED, trip.state)
            assertEquals(2_000L, trip.endTs)
            assertTrue(trip.distanceMeters > 0.0)
        }

    @Test
    fun `user stop during the restart ends the trip, refuses later points and leaves no ghost snapshot`() =
        runBlocking {
            val tripId = orphan()
            ActiveTripLock.serviceAlive = true
            val controller = controller()
            controller.orphanRecoveryJob.join()
            assertEquals(tripId, ActiveTripLock.adoptActiveTrip(dao)?.id)

            // The user stops while the restarted service is still seeding, before it publishes.
            controller.stopInternal()
            var published = false
            val stillRecording = ActiveTripLock.runIfStillRecording(dao, tripId) { published = true }

            assertFalse(stillRecording)
            assertFalse(published)
            assertEquals(RecordingSnapshot(), RecordingState.snapshot.value)
            assertFalse(dao.insertPointIfRecording(point(tripId, 3_000L, 45.002)))
            val trip = dao.getTrip(tripId)!!
            assertEquals(TripState.COMPLETED, trip.state)
            assertEquals(2_000L, trip.endTs)
        }

    @Test
    fun `a start inside the grace finalizes the orphan at once and the delayed recovery leaves the new trip alone`() =
        runBlocking {
            val orphanId = orphan()
            val controller = RecordingControllerImpl(context, dao, orphanRecoveryGraceMillis = 60_000L)

            controller.startInternal()
            val newTrip = dao.getActiveTrip()!!
            // Its run-once guard is spent: the delayed launch must not treat the new trip as an orphan.
            controller.recoverOrphanTripIfAny()
            controller.orphanRecoveryJob.cancel()

            assertEquals(TripState.COMPLETED, dao.getTrip(orphanId)!!.state)
            assertTrue(newTrip.id != orphanId)
            assertEquals(TripState.RECORDING, dao.getTrip(newTrip.id)!!.state)
            assertEquals(newTrip.id, RecordingState.snapshot.value.tripId)
        }

    @Test
    fun `auto-pause purge deletes the jitter while the trip is recording`() =
        runBlocking {
            val tripId = orphan()

            assertTrue(dao.purgePointsAfterIfRecording(tripId, 1_000L))

            assertEquals(listOf(1_000L), dao.getPoints(tripId).map { it.ts })
        }

    @Test
    fun `auto-pause purge after the trip completed is refused and leaves points and totals intact`() =
        runBlocking {
            val tripId = orphan()
            val controller = controller()
            controller.orphanRecoveryJob.join()
            val finished = dao.getTrip(tripId)!!
            assertEquals(TripState.COMPLETED, finished.state)

            assertFalse(dao.purgePointsAfterIfRecording(tripId, 1_000L))

            assertEquals(listOf(1_000L, 2_000L), dao.getPoints(tripId).map { it.ts })
            assertEquals(finished, dao.getTrip(tripId))
        }
}
