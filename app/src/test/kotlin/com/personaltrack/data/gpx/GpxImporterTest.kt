package com.personaltrack.data.gpx

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TripState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test
    fun `imports speed course and accuracy from extensions and tolerates their absence`() =
        runTest {
            val withExtensions =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1"
                    xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v2"
                    xmlns:pt="https://personaltrack.local/gpx/1">
                  <trk><name>Ext</name><trkseg>
                    <trkpt lat="45.0" lon="5.0"><ele>10</ele><time>2026-01-01T00:00:00Z</time>
                      <extensions><gpxtpx:TrackPointExtension><gpxtpx:speed>2.5</gpxtpx:speed><gpxtpx:course>90</gpxtpx:course>
                      </gpxtpx:TrackPointExtension><pt:accuracy>6</pt:accuracy></extensions></trkpt>
                    <trkpt lat="45.0001" lon="5.0001"><time>2026-01-01T00:00:01Z</time></trkpt>
                  </trkseg></trk>
                </gpx>
                """.trimIndent()
            val outcome = GpxParser.parse(withExtensions.byteInputStream())
            check(outcome is GpxParseOutcome.Success) { "expected Success, got $outcome" }

            val ids = GpxImporter(db.tripDao()).import(outcome.result)

            val points = db.tripDao().getPoints(ids.single())
            assertEquals(2.5f, points[0].speedMps!!, 0.0001f)
            assertEquals(90f, points[0].bearingDeg!!, 0.0001f)
            assertEquals(6f, points[0].accuracyMeters!!, 0.0001f)
            assertNull(points[1].speedMps)
            assertNull(points[1].bearingDeg)
            assertNull(points[1].accuracyMeters)
        }
}
