package com.personaltrack.data.gpx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
class GpxParserTolerantTest {
    @Test
    fun `parses trkpt without ele or time`() {
        val gpx =
            """
            <?xml version="1.0"?>
            <gpx version="1.1"><trk><name>No metadata</name><trkseg>
            <trkpt lat="45.0" lon="5.0"></trkpt>
            <trkpt lat="45.001" lon="5.001"></trkpt>
            </trkseg></trk></gpx>
            """.trimIndent()

        val outcome = GpxParser.parse(ByteArrayInputStream(gpx.toByteArray()))
        check(outcome is GpxParseOutcome.Success) { "expected Success, got $outcome" }
        val trip = outcome.result.trips.single()
        assertEquals(2, trip.points.size)
        trip.points.forEach { point ->
            assertNull(point.ts)
            assertNull(point.ele)
        }
    }

    @Test
    fun `non-GPX xml file yields a clear failure`() {
        val notGpx = "<?xml version=\"1.0\"?><rss><channel/></rss>"

        val outcome = GpxParser.parse(ByteArrayInputStream(notGpx.toByteArray()))
        check(outcome is GpxParseOutcome.Failure) { "expected Failure, got $outcome" }
        assertEquals(GpxParseError.NOT_GPX, outcome.error)
    }

    @Test
    fun `garbage input yields a clear failure not an exception`() {
        val garbage = "this is not xml at all { } <>"

        val outcome = GpxParser.parse(ByteArrayInputStream(garbage.toByteArray()))
        check(outcome is GpxParseOutcome.Failure) { "expected Failure, got $outcome" }
        assertTrue(outcome.error == GpxParseError.NOT_XML || outcome.error == GpxParseError.NOT_GPX)
    }

    @Test
    fun `empty gpx with no tracks or waypoints yields a clear failure`() {
        val emptyGpx = "<?xml version=\"1.0\"?><gpx version=\"1.1\"></gpx>"

        val outcome = GpxParser.parse(ByteArrayInputStream(emptyGpx.toByteArray()))
        check(outcome is GpxParseOutcome.Failure) { "expected Failure, got $outcome" }
        assertEquals(GpxParseError.NO_DATA, outcome.error)
    }
}
