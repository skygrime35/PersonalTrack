package com.personaltrack.data.gpx

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.xml.parsers.DocumentBuilderFactory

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

    @Test
    fun `speed course and accuracy round-trip through the extensions`() {
        val trip = TripEntity(id = 1, name = "Extended", startTs = 0L, endTs = 2_000L)
        val points =
            listOf(
                TrackPointEntity(
                    tripId = 1,
                    ts = 0L,
                    lat = 45.0,
                    lon = 5.0,
                    altitude = 100.0,
                    accuracyMeters = 4.5f,
                    speedMps = 1.25f,
                    bearingDeg = 270.0f,
                    segment = 0,
                ),
                TrackPointEntity(tripId = 1, ts = 1_000L, lat = 45.001, lon = 5.001, speedMps = 0.0001f, segment = 0),
                TrackPointEntity(tripId = 1, ts = 2_000L, lat = 45.002, lon = 5.002, segment = 0),
            )

        val out = ByteArrayOutputStream()
        GpxWriter.writeTrip(trip, points, emptyList(), out)
        val xml = out.toString(Charsets.UTF_8.name())

        assertTrue(xml.contains("xmlns:gpxtpx=\"http://www.garmin.com/xmlschemas/TrackPointExtension/v2\""))
        assertTrue(xml.contains("xmlns:pt=\"https://personaltrack.local/gpx/1\""))
        assertTrue(xml.contains("<gpxtpx:speed>0.0001</gpxtpx:speed>"))
        assertFalse(xml.contains("E-"))

        val outcome = GpxParser.parse(ByteArrayInputStream(out.toByteArray()))
        check(outcome is GpxParseOutcome.Success) { "expected Success, got $outcome" }
        val parsed = outcome.result.trips.single().points
        assertEquals(1.25f, parsed[0].speedMps!!, 0.0001f)
        assertEquals(270.0f, parsed[0].course!!, 0.0001f)
        assertEquals(4.5f, parsed[0].accuracyMeters!!, 0.0001f)
        assertEquals(0.0001f, parsed[1].speedMps!!, 0.0000001f)
        assertNull(parsed[1].course)
        assertNull(parsed[1].accuracyMeters)
        assertNull(parsed[2].speedMps)
        assertNull(parsed[2].course)
        assertNull(parsed[2].accuracyMeters)
    }

    @Test
    fun `points without extensions write no extensions element`() {
        val trip = TripEntity(id = 1, name = "Plain", startTs = 0L)
        val points = listOf(TrackPointEntity(tripId = 1, ts = 0L, lat = 45.0, lon = 5.0, altitude = 10.0, segment = 0))

        val out = ByteArrayOutputStream()
        GpxWriter.writeTrip(trip, points, emptyList(), out)
        val xml = out.toString(Charsets.UTF_8.name())

        assertFalse(xml.contains("<extensions>"))
        assertFalse(xml.contains("gpxtpx:speed"))
        val outcome = GpxParser.parse(ByteArrayInputStream(out.toByteArray()))
        check(outcome is GpxParseOutcome.Success) { "expected Success, got $outcome" }
        assertNull(outcome.result.trips.single().points.single().speedMps)
    }

    @Test
    fun `extended output is well-formed namespace-aware XML`() {
        val trip = TripEntity(id = 1, name = "Well-formed & <checked>", startTs = 0L)
        val points =
            listOf(
                TrackPointEntity(
                    tripId = 1,
                    ts = 0L,
                    lat = 45.0,
                    lon = 5.0,
                    speedMps = 2f,
                    bearingDeg = 0f,
                    accuracyMeters = 3f,
                    segment = 0,
                ),
                TrackPointEntity(tripId = 1, ts = 1_000L, lat = 45.0, lon = 5.0, accuracyMeters = 7f, segment = 0),
            )

        val out = ByteArrayOutputStream()
        GpxWriter.writeTrip(trip, points, emptyList(), out)

        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(out.toByteArray()))
        val speeds = document.getElementsByTagNameNS("http://www.garmin.com/xmlschemas/TrackPointExtension/v2", "speed")
        assertEquals(1, speeds.length)
        val accuracies = document.getElementsByTagNameNS("https://personaltrack.local/gpx/1", "accuracy")
        assertEquals(2, accuracies.length)
        assertEquals("3", accuracies.item(0).textContent)
    }

    @Test
    fun `all six extension fields round-trip`() {
        val trip = TripEntity(id = 1, name = "Full", startTs = 0L, endTs = 0L)
        val points =
            listOf(
                TrackPointEntity(
                    tripId = 1,
                    ts = 0L,
                    lat = 45.0,
                    lon = 5.0,
                    altitude = 100.0,
                    speedMps = 1.5f,
                    bearingDeg = 90f,
                    accuracyMeters = 4f,
                    verticalAccuracyMeters = 2.25f,
                    speedAccuracyMps = 0.0001f,
                    provider = "fused",
                    segment = 0,
                ),
            )

        val out = ByteArrayOutputStream()
        GpxWriter.writeTrip(trip, points, emptyList(), out)
        val xml = out.toString(Charsets.UTF_8.name())

        assertTrue(xml.contains("<pt:verticalAccuracy>2.25</pt:verticalAccuracy>"))
        assertTrue(xml.contains("<pt:speedAccuracy>0.0001</pt:speedAccuracy>"))
        assertTrue(xml.contains("<pt:provider>fused</pt:provider>"))
        assertFalse(xml.contains("E-"))

        val outcome = GpxParser.parse(ByteArrayInputStream(out.toByteArray()))
        check(outcome is GpxParseOutcome.Success) { "expected Success, got $outcome" }
        val parsed = outcome.result.trips.single().points.single()
        assertEquals(1.5f, parsed.speedMps!!, 0.0001f)
        assertEquals(90f, parsed.course!!, 0.0001f)
        assertEquals(4f, parsed.accuracyMeters!!, 0.0001f)
        assertEquals(2.25f, parsed.verticalAccuracyMeters!!, 0.0001f)
        assertEquals(0.0001f, parsed.speedAccuracyMps!!, 0.0000001f)
        assertEquals("fused", parsed.provider)
    }

    @Test
    fun `a subset of the new extensions round-trips and writes only the recorded tags`() {
        val trip = TripEntity(id = 1, name = "Subset", startTs = 0L)
        val points =
            listOf(
                TrackPointEntity(tripId = 1, ts = 0L, lat = 45.0, lon = 5.0, verticalAccuracyMeters = 3f, segment = 0),
                TrackPointEntity(tripId = 1, ts = 1_000L, lat = 45.0, lon = 5.0, provider = "gps", segment = 0),
            )

        val out = ByteArrayOutputStream()
        GpxWriter.writeTrip(trip, points, emptyList(), out)
        val xml = out.toString(Charsets.UTF_8.name())

        assertFalse(xml.contains("pt:speedAccuracy"))
        assertFalse(xml.contains("pt:accuracy"))
        assertFalse(xml.contains("gpxtpx:speed"))
        assertTrue(xml.contains("<pt:verticalAccuracy>3</pt:verticalAccuracy>"))
        assertTrue(xml.contains("<pt:provider>gps</pt:provider>"))

        val outcome = GpxParser.parse(ByteArrayInputStream(out.toByteArray()))
        check(outcome is GpxParseOutcome.Success) { "expected Success, got $outcome" }
        val parsed = outcome.result.trips.single().points
        assertEquals(3f, parsed[0].verticalAccuracyMeters!!, 0.0001f)
        assertNull(parsed[0].provider)
        assertNull(parsed[1].verticalAccuracyMeters)
        assertEquals("gps", parsed[1].provider)
    }

    @Test
    fun `provider text with markup characters is escaped and stays well-formed`() {
        val provider = "a&b <c> \"d\" 'e'"
        val trip = TripEntity(id = 1, name = "Escaped", startTs = 0L)
        val points = listOf(TrackPointEntity(tripId = 1, ts = 0L, lat = 45.0, lon = 5.0, provider = provider, segment = 0))

        val out = ByteArrayOutputStream()
        GpxWriter.writeTrip(trip, points, emptyList(), out)

        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(out.toByteArray()))
        val providers = document.getElementsByTagNameNS("https://personaltrack.local/gpx/1", "provider")
        assertEquals(1, providers.length)
        assertEquals(provider, providers.item(0).textContent)

        val outcome = GpxParser.parse(ByteArrayInputStream(out.toByteArray()))
        check(outcome is GpxParseOutcome.Success) { "expected Success, got $outcome" }
        assertEquals(provider, outcome.result.trips.single().points.single().provider)
    }
}
