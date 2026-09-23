package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class StationaryPurgeAnchorTest {
    private val metersPerLonDegree = 78_710.0

    private fun point(
        eastMeters: Double,
        second: Int,
        speed: Float?,
        segment: Int = 0,
        random: Random? = null,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = second * 1_000L,
        lat = 45.0 + (random?.nextGaussian() ?: 0.0) * 3.0 / 111_195.0,
        lon = 5.0 + (eastMeters + (random?.nextGaussian() ?: 0.0) * 3.0) / metersPerLonDegree,
        accuracyMeters = 5f,
        speedMps = speed,
        speedAccuracyMps = speed?.let { 0.3f },
        segment = segment,
    )

    @Test
    fun `an anchor before the current segment keeps the whole segment`() {
        val points = listOf(point(0.0, 0, 0.1f), point(50.0, 100, 1.0f, segment = 1), point(51.0, 101, 0.1f, segment = 1))
        assertEquals(101_000L, StationaryPurgeAnchor.computeSafeAfterTs(points, 10_000L))
    }

    @Test
    fun `with nothing moving after the anchor, the anchor is the boundary`() {
        val random = Random(1L)
        val points = (0..150).map { point(0.0, it, 0.05f, random = random) }
        assertEquals(20_000L, StationaryPurgeAnchor.computeSafeAfterTs(points, 20_000L))
    }

    @Test
    fun `the walk between the anchor and the stop is kept, only the stationary run after it goes`() {
        val random = Random(2L)
        // Anchor at 10 s; the walker keeps walking until 30 s, then stands still until 160 s.
        val walk = (0..30).map { point(1.3 * it, it, 1.3f, random = random) }
        val still = (31..160).map { point(1.3 * 30, it, 0.05f, random = random) }
        val boundary = StationaryPurgeAnchor.computeSafeAfterTs(walk + still, 10_000L)
        assertEquals(30_000.0, boundary.toDouble(), 3_000.0)
    }

    @Test
    fun `a movement burst without Doppler is kept`() {
        val random = Random(3L)
        val still = (0..60).map { point(0.0, it, 0.05f, random = random) }
        val burst = (61..90).map { point(1.3 * (it - 60), it, null, random = random) }
        val stillAgain = (91..200).map { point(1.3 * 30, it, null, random = random) }
        // Without Doppler there is no zero-velocity update to pin the stop after it, so more of that
        // jitter may be kept: what matters is that none of the burst is deleted.
        val boundary = StationaryPurgeAnchor.computeSafeAfterTs(still + burst + stillAgain, 0L)
        assertTrue("boundary $boundary", boundary >= 90_000L)
    }
}
