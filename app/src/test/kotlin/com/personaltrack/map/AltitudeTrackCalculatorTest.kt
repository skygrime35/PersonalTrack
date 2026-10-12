package com.personaltrack.map

import com.personaltrack.core.LocalPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the pure pair+altitude math behind the global map's ALTITUDE heatmap mode. */
class AltitudeTrackCalculatorTest {
    private fun point(
        lat: Double,
        lon: Double,
        segment: Int = 0,
        altitude: Double? = null,
    ) = TrackRenderer.TrackPoint(lat = lat, lon = lon, segment = segment, altitude = altitude)

    @Test
    fun `a pair with both altitudes known yields their average`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, altitude = 100.0),
                        point(lat = 45.001, lon = 5.001, altitude = 120.0),
                    ),
            )

        val segments = AltitudeTrackCalculator.altitudeSegments(tracks)

        assertEquals(1, segments.size)
        assertEquals(110.0, segments.single().altitudeM, 0.0001)
    }

    @Test
    fun `a pair with only one known altitude uses it directly`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, altitude = null),
                        point(lat = 45.001, lon = 5.001, altitude = 200.0),
                    ),
            )

        val segments = AltitudeTrackCalculator.altitudeSegments(tracks)

        assertEquals(1, segments.size)
        assertEquals(200.0, segments.single().altitudeM, 0.0001)
    }

    @Test
    fun `a pair with neither altitude known is skipped`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, altitude = null),
                        point(lat = 45.001, lon = 5.001, altitude = null),
                    ),
            )

        assertTrue(AltitudeTrackCalculator.altitudeSegments(tracks).isEmpty())
    }

    @Test
    fun `a segment change is bridged so the trip draws continuous`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, segment = 0, altitude = 100.0),
                        point(lat = 45.001, lon = 5.0, segment = 1, altitude = 500.0),
                    ),
            )

        val segments = AltitudeTrackCalculator.altitudeSegments(tracks)

        assertEquals(1, segments.size)
        assertEquals(300.0, segments.single().altitudeM, 0.0001)
    }

    @Test
    fun `works without any timestamp on the points`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        TrackRenderer.TrackPoint(lat = 45.0, lon = 5.0, altitude = 100.0),
                        TrackRenderer.TrackPoint(lat = 45.001, lon = 5.001, altitude = 140.0),
                    ),
            )

        val segments = AltitudeTrackCalculator.altitudeSegments(tracks)

        assertEquals(1, segments.size)
        assertEquals(120.0, segments.single().altitudeM, 0.0001)
    }

    @Test
    fun `multiple trips each contribute their own segments`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, altitude = 100.0),
                        point(lat = 45.001, lon = 5.0, altitude = 110.0),
                    ),
                2L to
                    listOf(
                        point(lat = 10.0, lon = 5.0, altitude = 1_000.0),
                        point(lat = 10.001, lon = 5.0, altitude = 1_010.0),
                    ),
            )

        assertEquals(2, AltitudeTrackCalculator.altitudeSegments(tracks).size)
    }

    @Test
    fun `beyond the pair threshold, the point list is thinned before pairing`() {
        val longRun = (0 until 1_000).map { i -> point(lat = 45.0 + i * 0.0001, lon = 5.0, altitude = 100.0 + i) }
        val tracks = mapOf(1L to longRun)

        val segments = AltitudeTrackCalculator.altitudeSegments(tracks, pairThreshold = 10)

        assertTrue(segments.isNotEmpty())
        assertTrue("expected thinning to cut well below the raw pair count, got ${segments.size}", segments.size < 999)
    }

    @Test
    fun `thinning below the default cap matches SPEED's own threshold`() {
        assertEquals(SpeedTrackCalculator.PAIR_THRESHOLD, 15_000)
    }

    @Test
    fun `a pair that bends carries the curve the plain line draws, a straight pair none`() {
        val plane = LocalPlane(45.0, 5.0)
        // A quarter of a 100 m circle, then straight on: headings follow the path.
        val curved =
            listOf(
                TrackRenderer.TrackPoint(plane.latFromNorth(100.0), plane.lonFromEast(0.0), 0, 0L, 15f, 100.0, 90f),
                TrackRenderer.TrackPoint(plane.latFromNorth(0.0), plane.lonFromEast(100.0), 0, 10_000L, 15f, 100.0, 180f),
                TrackRenderer.TrackPoint(plane.latFromNorth(-150.0), plane.lonFromEast(100.0), 0, 20_000L, 15f, 100.0, 180f),
            )
        val tracks = mapOf(1L to curved)

        val segments = AltitudeTrackCalculator.altitudeSegments(tracks)

        assertEquals(2, segments.size)
        assertEquals(TrackCurves.densify(curved.subList(0, 2)).drop(1).dropLast(1), segments[0].via)
        assertTrue(segments[0].via.isNotEmpty())
        assertTrue(segments[1].via.isEmpty())
    }
}
