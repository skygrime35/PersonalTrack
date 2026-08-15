package com.personaltrack.data.gpx

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TripState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GpxImporterTest {
    private lateinit var db: PersonalTrackDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `imports a timed track as a completed trip with recomputed metrics`() =
        runTest {
            val gpxTrip =
                GpxTrip(
                    name = "Imported",
                    points =
                        listOf(
                            // ~19 m over 1 s (~19 m/s): comfortably under the plausibility cap, so this
                            // pair's distance is actually counted — see Geo.plausibleDistanceMeters.
                            GpxPoint(ts = 1_000L, lat = 45.0, lon = 5.0, ele = null, segment = 0),
                            GpxPoint(ts = 2_000L, lat = 45.0001, lon = 5.0001, ele = null, segment = 0),
                        ),
                )
            val importer = GpxImporter(db.tripDao())

            val ids = importer.import(GpxParseResult(trips = listOf(gpxTrip), waypoints = emptyList()))

            assertEquals(1, ids.size)
            val trip = db.tripDao().getTrip(ids.single())!!
            assertEquals(TripState.COMPLETED, trip.state)
            assertEquals(1_000L, trip.startTs)
            assertEquals(2_000L, trip.endTs)
            assertTrue(trip.distanceMeters > 0.0)
            assertEquals(1_000L, trip.movingTimeMillis)
        }

    @Test
    fun `imports a timeless track with synthetic 1s-spaced timestamps`() =
        runTest {
            val gpxTrip =
                GpxTrip(
                    name = null,
                    points =
                        listOf(
                            GpxPoint(ts = null, lat = 45.0, lon = 5.0, ele = null, segment = 0),
                            GpxPoint(ts = null, lat = 45.001, lon = 5.001, ele = null, segment = 0),
                            GpxPoint(ts = null, lat = 45.002, lon = 5.002, ele = null, segment = 0),
                        ),
                )
            val importer = GpxImporter(db.tripDao())

            val ids = importer.import(GpxParseResult(trips = listOf(gpxTrip), waypoints = emptyList()), importTimeMillis = 50_000L)

            val tripId = ids.single()
            val points = db.tripDao().getPoints(tripId)
            assertEquals(listOf(50_000L, 51_000L, 52_000L), points.map { it.ts })
        }
}
