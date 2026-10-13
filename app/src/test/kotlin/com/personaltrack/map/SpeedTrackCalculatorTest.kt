package com.personaltrack.map

import com.personaltrack.core.LocalPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the pure pair+speed math behind the global map's SPEED heatmap mode. */
class SpeedTrackCalculatorTest {
    private fun point(
        lat: Double,
        lon: Double,
        segment: Int = 0,
        ts: Long? = null,
        speedMps: Float? = null,
    ) = TrackRenderer.TrackPoint(lat, lon, segment, ts, speedMps)

    @Test
    fun `a single trip with two points yields one segment using the raw Doppler speed`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, ts = 0L, speedMps = 10f),
                        point(lat = 45.001, lon = 5.001, ts = 5_000L, speedMps = 12f),
                    ),
            )

        val segments = SpeedTrackCalculator.speedSegments(tracks)

        assertEquals(1, segments.size)
        assertEquals(12.0, segments.single().speedMps, 0.0001)
    }

    @Test
    fun `falls back to distance over time when the second point has no device speed`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        // ~1113 m apart (0.01 degrees latitude), 100 seconds apart -> ~11.13 m/s.
                        point(lat = 45.0, lon = 5.0, ts = 0L),
                        point(lat = 45.01, lon = 5.0, ts = 100_000L),
                    ),
            )

        val segments = SpeedTrackCalculator.speedSegments(tracks)

        assertEquals(1, segments.size)
        assertTrue("derived speed should be roughly 11 m/s, was ${segments.single().speedMps}", segments.single().speedMps in 10.0..12.0)
    }

    @Test
    fun `derived speed is dropped when the gap is under the minimum plausible-sample duration`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, ts = 0L),
                        // 1 second apart: below SpeedEngine.MIN_SAMPLE_DT_SECONDS (2s) -> GPS jitter, dropped.
                        point(lat = 45.01, lon = 5.0, ts = 1_000L),
                    ),
            )

        assertTrue(SpeedTrackCalculator.speedSegments(tracks).isEmpty())
    }

    @Test
    fun `derived speed above the plausibility cap is dropped as a GPS spike`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        // ~111 km apart, 10 seconds apart -> ~11,100 m/s: absurd, filtered out.
                        point(lat = 45.0, lon = 5.0, ts = 0L),
                        point(lat = 46.0, lon = 5.0, ts = 10_000L),
                    ),
            )

        assertTrue(SpeedTrackCalculator.speedSegments(tracks).isEmpty())
    }

    @Test
    fun `a segment change never produces a fake sprint across the gap`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, segment = 0, ts = 0L),
                        point(lat = 46.0, lon = 6.0, segment = 1, ts = 5_000L),
                    ),
            )

        assertTrue(SpeedTrackCalculator.speedSegments(tracks).isEmpty())
    }

    @Test
    fun `a segment change is bridged at its plausible speed so the trip draws continuous`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, segment = 0, ts = 0L),
                        point(lat = 45.0009, lon = 5.0, segment = 1, ts = 60_000L),
                    ),
            )

        val segments = SpeedTrackCalculator.speedSegments(tracks)

        assertEquals(1, segments.size)
        assertEquals(100.0 / 60.0, segments.single().speedMps, 0.05)
    }

    @Test
    fun `points without a timestamp never yield a segment`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, speedMps = 10f),
                        point(lat = 45.001, lon = 5.001, speedMps = 12f),
                    ),
            )

        assertTrue(SpeedTrackCalculator.speedSegments(tracks).isEmpty())
    }

    @Test
    fun `multiple trips each contribute their own segments`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, ts = 0L, speedMps = 5f),
                        point(lat = 45.001, lon = 5.0, ts = 5_000L, speedMps = 5f),
                    ),
                2L to
                    listOf(
                        point(lat = 10.0, lon = 5.0, ts = 0L, speedMps = 20f),
                        point(lat = 10.001, lon = 5.0, ts = 5_000L, speedMps = 20f),
                    ),
            )

        assertEquals(2, SpeedTrackCalculator.speedSegments(tracks).size)
    }

    @Test
    fun `beyond the pair threshold, the point list is thinned before pairing`() {
        val longRun = (0 until 1_000).map { i -> point(lat = 45.0 + i * 0.0001, lon = 5.0, ts = i * 5_000L, speedMps = 10f) }
        val tracks = mapOf(1L to longRun)

        val segments = SpeedTrackCalculator.speedSegments(tracks, pairThreshold = 10)

        // Thinning keeps far fewer pairs than the raw 999, while still producing some segments.
        assertTrue(segments.isNotEmpty())
        assertTrue("expected thinning to cut well below the raw pair count, got ${segments.size}", segments.size < 999)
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

        val segments = SpeedTrackCalculator.speedSegments(tracks)

        assertEquals(2, segments.size)
        assertEquals(TrackCurves.densify(curved.subList(0, 2)).drop(1).dropLast(1), segments[0].via)
        assertTrue(segments[0].via.isNotEmpty())
        assertTrue(segments[1].via.isEmpty())
    }
}
