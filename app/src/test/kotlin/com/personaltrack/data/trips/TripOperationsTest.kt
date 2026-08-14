package com.personaltrack.data.trips

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.db.WaypointMediaEntity
import com.personaltrack.data.db.WaypointMediaType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class TripOperationsTest {
    private lateinit var db: PersonalTrackDatabase
    private lateinit var operations: TripOperations

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        operations = TripOperations(db.tripDao(), db.waypointDao(), context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedTrip(): Long {
        val tripId = db.tripDao().insertTrip(TripEntity(name = "Ride", startTs = 0L))
        db.tripDao().insertPoints(
            listOf(
                TrackPointEntity(tripId = tripId, ts = 0L, lat = 45.0, lon = 5.0),
                TrackPointEntity(tripId = tripId, ts = 10_000L, lat = 45.01, lon = 5.01),
                TrackPointEntity(tripId = tripId, ts = 20_000L, lat = 45.02, lon = 5.02),
                TrackPointEntity(tripId = tripId, ts = 30_000L, lat = 45.03, lon = 5.03),
            ),
        )
        return tripId
    }

    @Test
    fun `split creates a second trip and recomputes metrics on both sides`() =
        runTest {
            val tripId = seedTrip()

            val newTripId = operations.split(tripId, atTs = 20_000L)

            requireNotNull(newTripId)
            assertEquals(2, db.tripDao().getPoints(tripId).size)
            assertEquals(2, db.tripDao().getPoints(newTripId).size)

            val original = db.tripDao().getTrip(tripId)!!
            val created = db.tripDao().getTrip(newTripId)!!
            assertEquals("Ride (2)", created.name)
            assertEquals(20_000L, created.startTs)
            assertEquals(0L, original.startTs)
            assertEquals(10_000L, original.endTs)
            assertTrue(original.distanceMeters > 0.0)
            assertTrue(created.distanceMeters > 0.0)
        }

    @Test
    fun `split refuses when the cut point leaves one side empty`() =
        runTest {
            val tripId = seedTrip()

            val result = operations.split(tripId, atTs = 0L)

            assertNull(result)
            assertEquals(4, db.tripDao().getPoints(tripId).size)
        }

    @Test
    fun `cropStart drops earlier points and recomputes metrics`() =
        runTest {
            val tripId = seedTrip()

            val cropped = operations.cropStart(tripId, beforeTs = 20_000L)

            assertTrue(cropped)
            val remaining = db.tripDao().getPoints(tripId)
            assertEquals(listOf(20_000L, 30_000L), remaining.map { it.ts })
            val trip = db.tripDao().getTrip(tripId)!!
            assertEquals(20_000L, trip.startTs)
            assertEquals(30_000L, trip.endTs)
        }

    @Test
    fun `cropEnd drops later points and recomputes metrics`() =
        runTest {
            val tripId = seedTrip()

            val cropped = operations.cropEnd(tripId, afterTs = 10_000L)

            assertTrue(cropped)
            val remaining = db.tripDao().getPoints(tripId)
            assertEquals(listOf(0L, 10_000L), remaining.map { it.ts })
        }

    @Test
    fun `cropStart refuses when fewer than 2 points would remain`() =
        runTest {
            val tripId = seedTrip()

            val cropped = operations.cropStart(tripId, beforeTs = 30_000L)

            assertFalse(cropped)
            assertEquals(4, db.tripDao().getPoints(tripId).size)
        }

    @Test
    fun `deleteTrip removes points and waypoints`() =
        runTest {
            val tripId = seedTrip()
            db.waypointDao().insert(
                com.personaltrack.data.db.WaypointEntity(tripId = tripId, ts = 5_000L, lat = 45.0, lon = 5.0, name = "Spot"),
            )

            operations.deleteTrip(tripId)

            assertNull(db.tripDao().getTrip(tripId))
            assertEquals(0, db.tripDao().getPoints(tripId).size)
            assertEquals(0, db.waypointDao().getForTrip(tripId).size)
        }

    @Test
    fun `deleteTrip removes media files and waypoint_media rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val tripId = seedTrip()
            val waypointId =
                db.waypointDao().insert(
                    WaypointEntity(tripId = tripId, ts = 5_000L, lat = 45.0, lon = 5.0, name = "Spot"),
                )
            val videosDir = File(context.filesDir, "videos").apply { mkdirs() }
            val videoFile = File(videosDir, "clip.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            db.waypointDao().insertMedia(
                listOf(
                    WaypointMediaEntity(waypointId = waypointId, type = WaypointMediaType.VIDEO, path = "videos/clip.mp4"),
                ),
            )

            operations.deleteTrip(tripId)

            assertFalse(videoFile.exists())
            assertEquals(0, db.waypointDao().getMediaForWaypoint(waypointId).size)
        }
}
