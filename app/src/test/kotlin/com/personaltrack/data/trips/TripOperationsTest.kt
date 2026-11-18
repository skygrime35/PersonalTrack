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
                // ~68 m per 10 s pair (~6.8 m/s): comfortably under TripMetrics' plausibility cap, so
                // recomputed distances stay nonzero — see Geo.plausibleDistanceMeters.
                TrackPointEntity(tripId = tripId, ts = 0L, lat = 45.0, lon = 5.0),
                TrackPointEntity(tripId = tripId, ts = 10_000L, lat = 45.0005, lon = 5.0005),
                TrackPointEntity(tripId = tripId, ts = 20_000L, lat = 45.001, lon = 5.001),
                TrackPointEntity(tripId = tripId, ts = 30_000L, lat = 45.0015, lon = 5.0015),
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
    fun `merge combines points with offset segments`() =
        runTest {
            val tripA = db.tripDao().insertTrip(TripEntity(name = "A", startTs = 0L))
            db.tripDao().insertPoints(
                listOf(
                    // ~68 m per 10 s (~6.8 m/s): comfortably under TripMetrics' plausibility cap — see
                    // Geo.plausibleDistanceMeters — so the same-segment pair's distance stays nonzero.
                    TrackPointEntity(tripId = tripA, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                    TrackPointEntity(tripId = tripA, ts = 10_000L, lat = 45.0005, lon = 5.0005, segment = 0),
                    TrackPointEntity(tripId = tripA, ts = 20_000L, lat = 45.001, lon = 5.001, segment = 1),
                ),
            )
            val tripB = db.tripDao().insertTrip(TripEntity(name = "B", startTs = 100_000L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripB, ts = 100_000L, lat = 46.0, lon = 6.0, segment = 0),
                    TrackPointEntity(tripId = tripB, ts = 110_000L, lat = 46.0005, lon = 6.0005, segment = 0),
                ),
            )

            val targetId = operations.mergeTrips(listOf(tripA, tripB))

            requireNotNull(targetId)
            assertEquals(tripA, targetId)
            val points = db.tripDao().getPoints(targetId)
            assertEquals(5, points.size)

            val blockA = points.filter { it.ts < 100_000L }
            val blockB = points.filter { it.ts >= 100_000L }
            // The join is an interruption (the segment steps by two): its chord never counts as a hole crossed while moving.
            assertEquals(blockA.maxOf { it.segment } + 2, blockB.minOf { it.segment })

            val trip = db.tripDao().getTrip(targetId)!!
            assertTrue(trip.distanceMeters > 0.0)
            assertEquals(0L, trip.startTs)
            assertEquals(110_000L, trip.endTs)
        }

    @Test
    fun `merge reparents waypoints and deletes source trips`() =
        runTest {
            val tripA = db.tripDao().insertTrip(TripEntity(name = "A", startTs = 0L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripA, ts = 0L, lat = 45.0, lon = 5.0),
                    TrackPointEntity(tripId = tripA, ts = 10_000L, lat = 45.01, lon = 5.01),
                ),
            )
            val tripB = db.tripDao().insertTrip(TripEntity(name = "B", startTs = 100_000L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripB, ts = 100_000L, lat = 46.0, lon = 6.0),
                    TrackPointEntity(tripId = tripB, ts = 110_000L, lat = 46.01, lon = 6.01),
                ),
            )
            val waypointId =
                db.waypointDao().insert(
                    WaypointEntity(tripId = tripB, ts = 105_000L, lat = 46.0, lon = 6.0, name = "Spot"),
                )

            val targetId = operations.mergeTrips(listOf(tripA, tripB))

            requireNotNull(targetId)
            assertNull(db.tripDao().getTrip(tripB))
            assertEquals(targetId, db.waypointDao().get(waypointId)?.tripId)
            assertEquals(1, db.waypointDao().getForTrip(targetId).size)
        }

    @Test
    fun `merge keeps oldest trip name`() =
        runTest {
            val older = db.tripDao().insertTrip(TripEntity(name = "Older", startTs = 0L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = older, ts = 0L, lat = 45.0, lon = 5.0),
                    TrackPointEntity(tripId = older, ts = 10_000L, lat = 45.01, lon = 5.01),
                ),
            )
            val newer = db.tripDao().insertTrip(TripEntity(name = "Newer", startTs = 100_000L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = newer, ts = 100_000L, lat = 46.0, lon = 6.0),
                    TrackPointEntity(tripId = newer, ts = 110_000L, lat = 46.01, lon = 6.01),
                ),
            )

            // Pass the newer trip first to prove the merge orders by startTs, not by list order.
            val targetId = operations.mergeTrips(listOf(newer, older))

            assertEquals(older, targetId)
            assertEquals("Older", db.tripDao().getTrip(targetId!!)!!.name)
        }

    @Test
    fun `merge of fewer than 2 existing trips returns null`() =
        runTest {
            val tripId = seedTrip()

            assertNull(operations.mergeTrips(listOf(tripId)))
            assertNull(operations.mergeTrips(listOf(tripId, 999_999L)))
            assertNull(operations.mergeTrips(emptyList()))
            assertEquals(4, db.tripDao().getPoints(tripId).size)
        }

    @Test
    fun `merge of three trips chains offsets`() =
        runTest {
            val tripA = db.tripDao().insertTrip(TripEntity(name = "A", startTs = 0L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripA, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                    TrackPointEntity(tripId = tripA, ts = 10_000L, lat = 45.01, lon = 5.01, segment = 1),
                ),
            )
            val tripB = db.tripDao().insertTrip(TripEntity(name = "B", startTs = 100_000L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripB, ts = 100_000L, lat = 46.0, lon = 6.0, segment = 0),
                    TrackPointEntity(tripId = tripB, ts = 110_000L, lat = 46.01, lon = 6.01, segment = 1),
                ),
            )
            val tripC = db.tripDao().insertTrip(TripEntity(name = "C", startTs = 200_000L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripC, ts = 200_000L, lat = 47.0, lon = 7.0, segment = 0),
                    TrackPointEntity(tripId = tripC, ts = 210_000L, lat = 47.01, lon = 7.01, segment = 1),
                ),
            )

            val targetId = operations.mergeTrips(listOf(tripA, tripB, tripC))

            requireNotNull(targetId)
            assertEquals(tripA, targetId)
            val points = db.tripDao().getPoints(targetId)
            assertEquals(6, points.size)

            val blockA = points.filter { it.ts < 100_000L }
            val blockB = points.filter { it.ts in 100_000L until 200_000L }
            val blockC = points.filter { it.ts >= 200_000L }
            assertTrue(blockA.maxOf { it.segment } < blockB.minOf { it.segment })
            assertTrue(blockB.maxOf { it.segment } < blockC.minOf { it.segment })
        }

    @Test
    fun `resolveForMerge orders resolved trips chronologically and silently drops missing ids`() =
        runTest {
            val older = db.tripDao().insertTrip(TripEntity(name = "Older", startTs = 0L))
            val newer = db.tripDao().insertTrip(TripEntity(name = "Newer", startTs = 100_000L))

            // Passed newest-first and with an id that no longer resolves to any trip.
            val resolved = operations.resolveForMerge(listOf(newer, 999_999L, older))

            assertEquals(listOf(older, newer), resolved.map { it.id })
        }

    @Test
    fun `resolveForMerge returns an empty list when nothing resolves`() =
        runTest {
            assertEquals(emptyList<TripEntity>(), operations.resolveForMerge(listOf(999_997L, 999_998L)))
        }

    @Test
    fun `getTripsByIds returns only the trips that still exist`() =
        runTest {
            val tripId = seedTrip()

            val resolved = db.tripDao().getTripsByIds(setOf(tripId, 999_999L))

            assertEquals(listOf(tripId), resolved.map { it.id })
        }

    @Test
    fun `getLastPoint returns null when nothing was ever recorded`() =
        runTest {
            assertNull(db.tripDao().getLastPoint())
        }

    @Test
    fun `getLastPoint returns the most recent fix across every trip`() =
        runTest {
            val tripA = db.tripDao().insertTrip(TripEntity(name = "A", startTs = 0L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripA, ts = 0L, lat = 45.0, lon = 5.0),
                    TrackPointEntity(tripId = tripA, ts = 1_000L, lat = 45.01, lon = 5.01),
                ),
            )
            val tripB = db.tripDao().insertTrip(TripEntity(name = "B", startTs = 2_000L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripB, ts = 2_000L, lat = 46.0, lon = 6.0),
                    TrackPointEntity(tripId = tripB, ts = 5_000L, lat = 47.0, lon = 7.0),
                ),
            )

            val last = db.tripDao().getLastPoint()

            assertEquals(47.0, last?.lat)
            assertEquals(7.0, last?.lon)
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
