package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.gpx.GpxWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class OwnerTripGpxTest {
    private fun parse(xml: String) = OwnerTripGpx.parse(xml.byteInputStream())

    private val header =
        """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="PersonalTrack" xmlns="http://www.topografix.com/GPX/1/1"
 xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v2" xmlns:pt="https://personaltrack.local/gpx/1">"""

    @Test
    fun `reads every exported field and numbers the segments in file order`() {
        val trip =
            parse(
                """$header
  <trk><name>2026-01-01 10:00</name>
    <trkseg>
      <trkpt lat="10.5" lon="-1.25"><ele>40.5</ele><time>2026-01-01T09:00:00.500Z</time>
        <extensions>
          <gpxtpx:TrackPointExtension><gpxtpx:speed>1.25</gpxtpx:speed><gpxtpx:course>90</gpxtpx:course></gpxtpx:TrackPointExtension>
          <pt:accuracy>3.5</pt:accuracy><pt:verticalAccuracy>2</pt:verticalAccuracy>
          <pt:speedAccuracy>0.5</pt:speedAccuracy><pt:provider>fused</pt:provider>
        </extensions>
      </trkpt>
    </trkseg>
    <trkseg>
      <trkpt lat="10.6" lon="-1.3"><time>2026-01-01T09:00:03Z</time>
        <extensions><pt:accuracy>16.5</pt:accuracy><pt:speedAccuracy>1.5</pt:speedAccuracy></extensions>
      </trkpt>
    </trkseg>
  </trk>
</gpx>""",
            )
        assertEquals("2026-01-01 10:00", trip.name)
        assertEquals(2, trip.segments)
        assertEquals(0, trip.skippedPoints)
        val a = trip.points[0]
        assertEquals(Instant.parse("2026-01-01T09:00:00.500Z").toEpochMilli(), a.ts)
        assertEquals(10.5, a.lat, 0.0)
        assertEquals(-1.25, a.lon, 0.0)
        assertEquals(40.5, a.altitude!!, 0.0)
        assertEquals(1.25f, a.speedMps)
        assertEquals(90f, a.bearingDeg)
        assertEquals(3.5f, a.accuracyMeters)
        assertEquals(2f, a.verticalAccuracyMeters)
        assertEquals(0.5f, a.speedAccuracyMps)
        assertEquals("fused", a.provider)
        assertEquals(0, a.segment)
        val b = trip.points[1]
        assertEquals(1, b.segment)
        assertNull(b.speedMps)
        assertNull(b.bearingDeg)
        assertNull(b.altitude)
        assertEquals(1.5f, b.speedAccuracyMps)
    }

    @Test
    fun `skips a point without time and ignores waypoints`() {
        val trip =
            parse(
                """$header
  <wpt lat="1" lon="2"><name>pin</name><time>2026-01-01T08:00:00Z</time></wpt>
  <trk><trkseg>
    <trkpt lat="1" lon="2"></trkpt>
    <trkpt lat="1" lon="2"><time>2026-01-01T09:00:00Z</time></trkpt>
  </trkseg></trk>
</gpx>""",
            )
        assertEquals(1, trip.points.size)
        assertEquals(1, trip.skippedPoints)
        assertNull(trip.name)
    }

    @Test
    fun `reads back what the app's own writer exports`() {
        val points =
            listOf(
                TrackPointEntity(
                    tripId = 7L, ts = 1_000_000L, lat = 48.1, lon = -1.6, altitude = 41.0, accuracyMeters = 3.9f,
                    speedMps = 0.0001f, segment = 0, verticalAccuracyMeters = 1.5f, speedAccuracyMps = 0.25f,
                    bearingDeg = 183.5f, provider = "fused",
                ),
                TrackPointEntity(tripId = 7L, ts = 1_003_000L, lat = 48.2, lon = -1.7, segment = 4),
            )
        val trip = TripEntity(id = 7L, name = "round trip", startTs = 1_000_000L)
        val xml = StringBuilder().also { GpxWriter.writeAll(listOf(trip to points), emptyList(), it) }.toString()
        val back = parse(xml).points
        assertEquals(points.map { it.copy(tripId = 1L, segment = 0) }[0], back[0].copy(segment = 0))
        assertEquals(1, back[1].segment)
        assertEquals(points[1].ts, back[1].ts)
    }
}
