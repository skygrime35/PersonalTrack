package com.personaltrack.recording

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Exercises [RecordingControllerImpl.resumeInternal] directly — the suspend twin [RecordingControllerImpl.resume]
 * wraps on its own fire-and-forget scope — against a real in-memory Room database, same pattern as
 * [com.personaltrack.data.trips.TripOperationsTest]. Each test constructs its own controller against a still-empty
 * database, so the eager orphan-trip recovery launched from its `init` block (see [RecordingControllerImpl]'s class
 * doc) has nothing to find and do; the trips these tests care about are inserted afterwards, in the test body.
 * [android.content.Context.startForegroundService] is a no-op stub under Robolectric — nothing actually starts —
 * which is fine here: the point of these tests is the trip-row transition and the published snapshot, not the
 * service lifecycle.
 */
@RunWith(RobolectricTestRunner::class)
class RecordingControllerImplTest {
    private lateinit var db: PersonalTrackDatabase
    private lateinit var controller: RecordingControllerImpl

    @Before
    fun setUp() {
        // RecordingState and PendingWrites are both process-wide singletons (see their own docs):
        // reset them so a previous test's published snapshot / in-flight-insert reference never leaks
        // into this one, regardless of run order.
        RecordingState.snapshot.value = RecordingSnapshot()
        PendingWrites.lastInsert = null
        val context = ApplicationProvider.getApplicationContext<Application>()
        db =
            Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        controller = RecordingControllerImpl(context, db.tripDao(), orphanRecoveryGraceMillis = 0L)
        // Joins the constructor's own fire-and-forget orphan-recovery coroutine (see its KDoc) before
        // any test body inserts a trip of its own: otherwise that unconditional, unstructured launch
        // can land arbitrarily late on the IO dispatcher, read a trip a test only just inserted to
        // simulate "another trip active", and wrongly finalize it as if it were orphaned.
        runBlocking { controller.orphanRecoveryJob.join() }
    }

    @After
    fun tearDown() {
        db.close()
        RecordingState.snapshot.value = RecordingSnapshot()
        PendingWrites.lastInsert = null
    }

    @Test
    fun `stopInternal waits out a point insert still in flight before finalizing the trip`() =
        runTest {
            val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
            RecordingState.snapshot.value =
                RecordingSnapshot(status = RecordingStatus.RECORDING, tripId = tripId, startedAtTs = 0L)

            // Stands in for RecordingService.handleFix's own insert coroutine still in flight when Stop
            // is pressed: a point that lands in the DB slightly AFTER stopInternal starts, referenced
            // through PendingWrites exactly like the real service does (see its own doc for the race).
            // A real dispatcher (Dispatchers.Default) with a real delay -- not runTest's virtual-time
            // dispatcher -- so this is a genuine race, not an artifact of the test scheduler's own
            // coroutine-interleaving order.
            PendingWrites.lastInsert =
                launch(Dispatchers.Default) {
                    delay(50)
                    db.tripDao().insertPoint(TrackPointEntity(tripId = tripId, ts = 5_000L, lat = 45.0, lon = 5.0, segment = 0))
                }

            controller.stopInternal()

            val trip = db.tripDao().getTrip(tripId)!!
            assertEquals(TripState.COMPLETED, trip.state)
            // Proves finalizeTrip's own tripDao.getPoints() read happened AFTER the in-flight insert
            // landed: without PendingWrites.lastInsert?.join() in stopInternal, this point is not yet in
            // the DB when finalizeTrip reads, and endTs falls back to trip.startTs (0L) instead.
            assertEquals(5_000L, trip.endTs)
        }

    @Test
    fun `resumeInternal reopens a completed trip as RECORDING with a fresh session snapshot`() =
        runTest {
            val tripId =
                db.tripDao().insertTrip(
                    TripEntity(
                        startTs = 0L,
                        endTs = 10_000L,
                        distanceMeters = 250.0,
                        state = TripState.COMPLETED,
                    ),
                )

            controller.resumeInternal(tripId)

            val trip = db.tripDao().getTrip(tripId)!!
            assertEquals(TripState.RECORDING, trip.state)
            assertNull(trip.endTs)

            val snapshot = RecordingState.snapshot.value
            assertEquals(RecordingStatus.RECORDING, snapshot.status)
            assertEquals(tripId, snapshot.tripId)
            // distanceMeters carries over from the trip's own stored total; startedAtTs is pinned to
            // this resume moment, not the trip's original startTs (RecordingService.beginRecording
            // relies on this to display only the new session's duration, not the trip's full history).
            assertEquals(250.0, snapshot.distanceMeters, 0.0)
            assertTrue((snapshot.startedAtTs ?: 0L) > 0L)
        }

    @Test
    fun `resumeInternal seeds movingTimeMillis`() =
        runTest {
            val tripId =
                db.tripDao().insertTrip(
                    TripEntity(
                        startTs = 0L,
                        endTs = 10_000L,
                        distanceMeters = 250.0,
                        movingTimeMillis = 9_000L,
                        state = TripState.COMPLETED,
                    ),
                )

            controller.resumeInternal(tripId)

            // Same pre-seed pattern as distanceMeters above: carried over from the trip's own stored
            // total, immediately superseded once RecordingService.beginRecording republishes the
            // snapshot from the processor re-seeded off the trip's persisted points.
            assertEquals(9_000L, RecordingState.snapshot.value.movingTimeMillis)
        }

    @Test
    fun `resumeInternal publishes resumed=true`() =
        runTest {
            val tripId =
                db.tripDao().insertTrip(
                    TripEntity(startTs = 0L, endTs = 10_000L, distanceMeters = 100.0, state = TripState.COMPLETED),
                )

            controller.resumeInternal(tripId)

            // Consumed one-shot by RecordingService.beginRecording (forces a segment break on the next
            // accepted fix — see TrackPointProcessor.pendingSegmentBreak's doc) — not asserted here,
            // that's the service's job; this only checks resumeInternal actually arms the signal.
            assertTrue(RecordingState.snapshot.value.resumed)
        }

    @Test
    fun `resumeInternal leaves topSpeedMps at its default, corrected once the service adopts the trip`() =
        runTest {
            val tripId =
                db.tripDao().insertTrip(
                    TripEntity(startTs = 0L, endTs = 10_000L, distanceMeters = 100.0, state = TripState.COMPLETED),
                )

            controller.resumeInternal(tripId)

            // Unlike distanceMeters/movingTimeMillis, TripEntity carries no stored top-speed to
            // pre-seed from: RecordingService.beginRecording re-seeds it from the trip's persisted
            // points once it adopts the trip, not resumeInternal's job.
            assertEquals(0.0, RecordingState.snapshot.value.topSpeedMps, 0.0)
        }

    @Test
    fun `resumeInternal refuses when another trip is active`() =
        runTest {
            db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
            val completedId =
                db.tripDao().insertTrip(TripEntity(startTs = 0L, endTs = 10_000L, state = TripState.COMPLETED))

            controller.resumeInternal(completedId)

            val trip = db.tripDao().getTrip(completedId)!!
            assertEquals(TripState.COMPLETED, trip.state)
            assertEquals(10_000L, trip.endTs)
        }

    @Test
    fun `resumeInternal on a trip that is not the most recent still adopts it, scoping later points to it`() =
        runTest {
            // Older completed trip: the one this test resumes, deliberately NOT the most recent one —
            // proves resumeInternal was always generic over an arbitrary tripId, never restricted to
            // "the last trip" the way ResumeTripDialog's default entry point frames it in the UI.
            val olderTripId =
                db.tripDao().insertTrip(
                    TripEntity(startTs = 0L, endTs = 5_000L, distanceMeters = 100.0, state = TripState.COMPLETED),
                )
            db.tripDao().insertPoint(TrackPointEntity(tripId = olderTripId, ts = 1_000L, lat = 1.0, lon = 1.0, segment = 0))

            val mostRecentTripId =
                db.tripDao().insertTrip(
                    TripEntity(startTs = 10_000L, endTs = 15_000L, distanceMeters = 500.0, state = TripState.COMPLETED),
                )
            db.tripDao().insertPoint(TrackPointEntity(tripId = mostRecentTripId, ts = 11_000L, lat = 2.0, lon = 2.0, segment = 0))

            controller.resumeInternal(olderTripId)

            val trip = db.tripDao().getTrip(olderTripId)!!
            assertEquals(TripState.RECORDING, trip.state)
            assertEquals(olderTripId, RecordingState.snapshot.value.tripId)

            // A point appended after resume (standing in for RecordingService.handleFix's own insert,
            // which always targets whatever trip is RECORDING) lands on the resumed trip.
            db.tripDao().insertPoint(TrackPointEntity(tripId = olderTripId, ts = 20_000L, lat = 3.0, lon = 3.0, segment = 1))

            val olderPoints = db.tripDao().getPoints(olderTripId)
            assertEquals(2, olderPoints.size)
            assertEquals(20_000L, olderPoints.last().ts)

            // The untouched, still-most-recent trip is unaffected: still COMPLETED, still just its own
            // original single point.
            val mostRecentTrip = db.tripDao().getTrip(mostRecentTripId)!!
            assertEquals(TripState.COMPLETED, mostRecentTrip.state)
            assertEquals(1, db.tripDao().getPoints(mostRecentTripId).size)
        }
}
