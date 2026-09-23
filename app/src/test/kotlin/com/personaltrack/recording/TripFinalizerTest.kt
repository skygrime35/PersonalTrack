package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.smoothing.SmoothedTotals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class TripFinalizerTest {
    private val metersPerLonDegree = 78_710.0
    private val metersPerLatDegree = 111_195.0

    private fun point(
        eastMeters: Double,
        ts: Long,
        northMeters: Double = 0.0,
        segment: Int = 0,
        speed: Float? = null,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = ts,
        lat = 45.0 + northMeters / metersPerLatDegree,
        lon = 5.0 + eastMeters / metersPerLonDegree,
        accuracyMeters = 6f,
        speedMps = speed,
        speedAccuracyMps = speed?.let { 0.3f },
        bearingDeg = speed?.takeIf { it >= 1f }?.let { 90f },
        segment = segment,
    )

    @Test
    fun `no points falls back to startTs and zero distance`() {
        val result = TripFinalizer.finalize(startTs = 1_000L, points = emptyList())
        assertEquals(1_000L, result.endTs)
        assertEquals(0.0, result.distanceMeters, 0.0)
        assertEquals(0L, result.movingTimeMillis)
    }

    @Test
    fun `endTs is the timestamp of the last stored point`() {
        val result = TripFinalizer.finalize(startTs = 1_000L, points = listOf(point(0.0, 1_000L), point(10.0, 8_000L)))
        assertEquals(8_000L, result.endTs)
    }

    @Test
    fun `the totals are the smoothed ones`() {
        val random = Random(1L)
        val points =
            (0 until 400).map {
                point(
                    1.3 * it + 4.0 * random.nextGaussian(),
                    it * 1_000L,
                    4.0 * random.nextGaussian(),
                    speed = 1.3f,
                )
            }
        val result = TripFinalizer.finalize(0L, points)
        val totals = SmoothedTotals.of(points)
        assertEquals(totals.distanceMeters, result.distanceMeters, 0.0)
        assertEquals(totals.movingTimeMillis, result.movingTimeMillis)
    }

    @Test
    fun `a straight steady run measures its own length`() {
        val points = (0..10).map { point(9.1 * it, it * 7_000L) }
        val expected = Geo.haversineMeters(points.first().lat, points.first().lon, points.last().lat, points.last().lon)
        // Not exact: the smoother's (very loose) zero-speed prior on the first velocity shrinks it a hair.
        assertEquals(expected, TripFinalizer.finalize(0L, points).distanceMeters, 0.05)
    }

    @Test
    fun `dense noisy fixes measure the path, not their noise`() {
        val random = Random(2L)
        val points =
            (0 until 900).map {
                point(
                    1.3 * it + 4.0 * random.nextGaussian(),
                    it * 1_000L,
                    4.0 * random.nextGaussian(),
                    speed = 1.3f,
                )
            }
        val rawSum = points.zipWithNext().sumOf { (a, b) -> Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon) }
        val truth = 1.3 * 899
        val distance = TripFinalizer.finalize(0L, points).distanceMeters
        assertTrue("raw $rawSum is the noise, not the path", rawSum > 2.0 * truth)
        assertTrue("distance $distance vs truth $truth", abs(distance - truth) / truth < 0.03)
    }

    @Test
    fun `a hole of at most 60 s counts its straight line, a longer one counts nothing`() {
        val before = (0..4).map { point(10.0 * it, it * 7_000L) }
        val shortHole = (0..4).map { point(100.0 + 10.0 * it, 60_000L + 28_000L + it * 7_000L, segment = 1) }
        val longHole = (0..4).map { point(10_000.0 + 10.0 * it, 400_000L + it * 7_000L, segment = 2) }
        val result = TripFinalizer.finalize(0L, before + shortHole + longHole)
        // 3 x 40 m inside the segments + the 60 m straight line of the 60 s hole; the 400 s hole counts nothing.
        assertEquals(180.0, result.distanceMeters, 0.5)
    }

    @Test
    fun `a corrupted far-away point injects no absurd distance`() {
        val points =
            listOf(point(0.0, 0L), point(10.0, 7_000L)) +
                TrackPointEntity(tripId = 1L, ts = 14_000L, lat = 45.0, lon = 16.0, accuracyMeters = 6f) +
                listOf(point(30.0, 21_000L), point(40.0, 28_000L))
        assertTrue(TripFinalizer.finalize(0L, points).distanceMeters < Geo.TELEPORT_DISTANCE_METERS_WITHOUT_DT)
    }

    @Test
    fun `moving time leaves out a stop the Doppler reports still`() {
        val random = Random(3L)
        val walk =
            (0 until 120).map {
                point(
                    1.3 * it + 4.0 * random.nextGaussian(),
                    it * 1_000L,
                    4.0 * random.nextGaussian(),
                    speed = 1.3f,
                )
            }
        val stop =
            (120 until 210).map {
                point(
                    1.3 * 119 + 4.0 * random.nextGaussian(),
                    it * 1_000L,
                    4.0 * random.nextGaussian(),
                    speed = (0.1 * random.nextDouble()).toFloat(),
                )
            }
        val moving = TripFinalizer.finalize(0L, walk + stop).movingTimeMillis
        assertTrue("moving $moving ms", moving in 115_000L..125_000L)
    }

    @Test
    fun `without Doppler speed, moving time is the gap rule`() {
        val points = listOf(point(0.0, 0L), point(0.0, 60_000L), point(1.0, 130_000L))
        // 60 s counts (inclusive bound), 70 s does not, stationary or not.
        assertEquals(60_000L, TripFinalizer.finalize(0L, points).movingTimeMillis)
    }
}
