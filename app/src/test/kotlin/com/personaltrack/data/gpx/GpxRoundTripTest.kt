package com.personaltrack.data.gpx

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
class GpxRoundTripTest {
    @Test
    fun `write then parse preserves segments and exact timestamps`() {
        ApplicationProvider.getApplicationContext<Context>() // ensures Robolectric Android runtime is up

        val trip = TripEntity(id = 1, name = "Morning walk", startTs = 1_000L, endTs = 9_000L)
        val points =
            listOf(
                TrackPointEntity(tripId = 1, ts = 1_000L, lat = 45.0, lon = 5.0, altitude = 120.5, segment = 0),
                TrackPointEntity(tripId = 1, ts = 2_000L, lat = 45.001, lon = 5.001, altitude = 121.0, segment = 0),
                // gap -> new segment
                TrackPointEntity(tripId = 1, ts = 9_000L, lat = 45.002, lon = 5.002, altitude = 119.0, segment = 1),
            )
        val waypoints =
            listOf(
                WaypointEntity(tripId = 1, ts = 1_500L, lat = 45.0005, lon = 5.0005, name = "Bench", note = "nice view"),
            )

        val out = ByteArrayOutputStream()
        GpxWriter.writeTrip(trip, points, waypoints, out)

        val outcome = GpxParser.parse(ByteArrayInputStream(out.toByteArray()))
        check(outcome is GpxParseOutcome.Success) { "expected Success, got $outcome" }
        val result = outcome.result

        assertEquals(1, result.trips.size)
        val parsedTrip = result.trips.single()
        assertEquals("Morning walk", parsedTrip.name)
        assertEquals(3, parsedTrip.points.size)

        // segments preserved: two points in segment 0, one in segment 1
        assertEquals(listOf(0, 0, 1), parsedTrip.points.map { it.segment })

        // timestamps exact
        assertEquals(listOf(1_000L, 2_000L, 9_000L), parsedTrip.points.map { it.ts })

        // altitude round-trips
        assertEquals(120.5, parsedTrip.points[0].ele!!, 0.001)

        assertEquals(1, result.waypoints.size)
        val parsedWaypoint = result.waypoints.single()
        assertEquals("Bench", parsedWaypoint.name)
        assertEquals("nice view", parsedWaypoint.note)
        assertEquals(1_500L, parsedWaypoint.ts)
        assertTrue(kotlin.math.abs(parsedWaypoint.lat - 45.0005) < 0.0001)
    }

    @Test
    fun `writeAll emits one trk per trip`() {
        val tripA = TripEntity(id = 1, name = "A", startTs = 0L)
        val tripB = TripEntity(id = 2, name = "B", startTs = 100_000L)
        val pointsA = listOf(TrackPointEntity(tripId = 1, ts = 0L, lat = 1.0, lon = 1.0, segment = 0))
        val pointsB = listOf(TrackPointEntity(tripId = 2, ts = 100_000L, lat = 2.0, lon = 2.0, segment = 0))

        val out = ByteArrayOutputStream()
        GpxWriter.writeAll(listOf(tripA to pointsA, tripB to pointsB), emptyList(), out)

        val outcome = GpxParser.parse(ByteArrayInputStream(out.toByteArray()))
        check(outcome is GpxParseOutcome.Success) { "expected Success, got $outcome" }
        val result = outcome.result
        assertEquals(2, result.trips.size)
        assertEquals(listOf("A", "B"), result.trips.map { it.name })
    }
}
