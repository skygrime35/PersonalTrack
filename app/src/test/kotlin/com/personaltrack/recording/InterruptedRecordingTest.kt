package com.personaltrack.recording

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InterruptedRecordingTest {
    private lateinit var db: PersonalTrackDatabase
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val notices = mutableListOf<Pair<Long, Long>>()

    @Before
    fun setUp() {
        RecordingState.snapshot.value = RecordingSnapshot()
        PendingWrites.lastInsert = null
        ActiveTripLock.serviceAlive = false
        db = Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        ActiveTripLock.serviceAlive = false
        db.close()
    }

    private fun controller() =
        RecordingControllerImpl(context, db.tripDao(), orphanRecoveryGraceMillis = 0L) { tripId, ts -> notices += tripId to ts }

    private suspend fun recordingTrip(): Long {
        val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
        db.tripDao().insertPoint(TrackPointEntity(tripId = tripId, ts = 1_000L, lat = 45.0, lon = 5.0, segment = 0))
        db.tripDao().insertPoint(TrackPointEntity(tripId = tripId, ts = 2_000L, lat = 45.001, lon = 5.0, segment = 0))
        return tripId
    }

    @Test
    fun `orphan recovery reports the trip and its last point time`() =
        runBlocking {
            val tripId = recordingTrip()
            controller().orphanRecoveryJob.join()
            assertEquals(listOf(tripId to 2_000L), notices)
            assertEquals(TripState.COMPLETED, db.tripDao().getTrip(tripId)!!.state)
        }

    @Test
    fun `no orphan means no notice`() =
        runBlocking {
            controller().orphanRecoveryJob.join()
            assertEquals(emptyList<Pair<Long, Long>>(), notices)
        }

    @Test
    fun `a clean stop never reports an interruption`() =
        runBlocking {
            val controller = controller()
            controller.orphanRecoveryJob.join()
            val tripId = recordingTrip()
            RecordingState.snapshot.value = RecordingSnapshot(status = RecordingStatus.RECORDING, tripId = tripId)
            controller.stopInternal()
            assertEquals(TripState.COMPLETED, db.tripDao().getTrip(tripId)!!.state)
            assertEquals(emptyList<Pair<Long, Long>>(), notices)
        }

    @Test
    fun `a failing callback does not break the recovery`() =
        runBlocking {
            val tripId = recordingTrip()
            val failing = RecordingControllerImpl(context, db.tripDao(), 0L) { _, _ -> error("datastore down") }
            failing.orphanRecoveryJob.join()
            assertEquals(TripState.COMPLETED, db.tripDao().getTrip(tripId)!!.state)
            assertNull(RecordingState.snapshot.value.tripId)
        }
}
