package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripSummaryCalculatorTest {
    private fun pointAt(
        altitude: Double?,
        ts: Long,
    ): TrackPointEntity = TrackPointEntity(tripId = 1L, ts = ts, lat = 45.0, lon = 5.0, altitude = altitude)

    @Test
    fun `flat altitude yields zero ascent and descent, and altMin equals altMax`() {
        val points = listOf(pointAt(100.0, 0L), pointAt(100.0, 1_000L), pointAt(100.0, 2_000L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 30.0, elapsedMillis = 2_000L, movingMillis = 2_000L)

        assertEquals(0.0, summary.ascentMeters, 0.0)
        assertEquals(0.0, summary.descentMeters, 0.0)
        assertEquals(100.0, summary.altMinMeters!!, 0.0001)
        assertEquals(100.0, summary.altMaxMeters!!, 0.0001)
    }

    @Test
    fun `a steady climb accumulates ascent with no descent`() {
        val points = listOf(pointAt(100.0, 0L), pointAt(105.0, 60_000L), pointAt(110.0, 120_000L), pointAt(115.0, 180_000L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 40.0, elapsedMillis = 180_000L, movingMillis = 180_000L)

        assertEquals(15.0, summary.ascentMeters, 0.0001)
        assertEquals(0.0, summary.descentMeters, 0.0)
        assertEquals(100.0, summary.altMinMeters!!, 0.0001)
        assertEquals(115.0, summary.altMaxMeters!!, 0.0001)
    }

    @Test
    fun `noise within the 3 m hysteresis threshold is ignored`() {
        val points =
            listOf(
                pointAt(100.0, 0L),
                pointAt(101.0, 1_000L),
                pointAt(100.0, 2_000L),
                pointAt(101.0, 3_000L),
                pointAt(100.0, 4_000L),
            )

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 10.0, elapsedMillis = 4_000L, movingMillis = 4_000L)

        assertEquals(0.0, summary.ascentMeters, 0.0)
        assertEquals(0.0, summary.descentMeters, 0.0)
    }

    @Test
    fun `a climb followed by a descent past the threshold accumulates both`() {
        val points = listOf(pointAt(100.0, 0L), pointAt(110.0, 60_000L), pointAt(102.0, 120_000L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 20.0, elapsedMillis = 120_000L, movingMillis = 120_000L)

        assertEquals(10.0, summary.ascentMeters, 0.0001)
        assertEquals(8.0, summary.descentMeters, 0.0001)
    }

    @Test
    fun `points with no altitude at all yield null altMin and altMax and zero ascent and descent`() {
        val points = listOf(pointAt(null, 0L), pointAt(null, 1_000L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 5.0, elapsedMillis = 1_000L, movingMillis = 1_000L)

        assertNull(summary.altMinMeters)
        assertNull(summary.altMaxMeters)
        assertEquals(0.0, summary.ascentMeters, 0.0)
        assertEquals(0.0, summary.descentMeters, 0.0)
    }

    @Test
    fun `distance, elapsed, moving time, average speed and point count pass through`() {
        val points = listOf(pointAt(100.0, 0L), pointAt(100.0, 1_000L), pointAt(100.0, 2_000L))

        val summary =
            TripSummaryCalculator.compute(points, distanceMeters = 200.0, elapsedMillis = 120_000L, movingMillis = 100_000L)

        assertEquals(200.0, summary.distanceMeters, 0.0001)
        assertEquals(120_000L, summary.elapsedMillis)
        assertEquals(100_000L, summary.movingMillis)
        assertEquals(2.0, summary.avgSpeedMps, 0.0001)
        assertEquals(3, summary.pointCount)
    }

    @Test
    fun `average speed is zero when moving time is zero`() {
        val points = listOf(pointAt(100.0, 0L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 0.0, elapsedMillis = 5_000L, movingMillis = 0L)

        assertEquals(0.0, summary.avgSpeedMps, 0.0)
    }

    private fun noisyWalk(
        truth: (Int) -> Double,
        sigma: Double,
        seconds: Int = 3_600,
    ): List<TrackPointEntity> {
        val rnd = java.util.Random(7)
        val phi = Math.exp(-1.0 / 10.0)
        var noise = rnd.nextGaussian() * sigma
        return List(seconds) { i ->
            noise = phi * noise + Math.sqrt(1 - phi * phi) * sigma * rnd.nextGaussian()
            pointAt(truth(i) + noise, i * 1_000L)
        }
    }

    @Test
    fun `dense correlated altitude noise on a flat hour does not inflate ascent`() {
        val points = noisyWalk(truth = { 100.0 }, sigma = 5.0)

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 5_000.0, elapsedMillis = 3_600_000L, movingMillis = 3_600_000L)

        // Before smoothing the 3 m hysteresis read about +1900 m here.
        assertTrue("ascent was ${summary.ascentMeters}", summary.ascentMeters < 100.0)
        assertTrue("descent was ${summary.descentMeters}", summary.descentMeters < 100.0)
    }

    @Test
    fun `a real hilly hour keeps its ascent within 20 percent under dense noise`() {
        val truth: (Int) -> Double = { i -> 100.0 + 25.0 * Math.sin(2 * Math.PI * i * 1.4 / 1_500.0) }
        val trueAscent = (1 until 3_600).sumOf { maxOf(0.0, truth(it) - truth(it - 1)) }
        val points = noisyWalk(truth, sigma = 5.0)

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 5_000.0, elapsedMillis = 3_600_000L, movingMillis = 3_600_000L)

        assertEquals(trueAscent, summary.ascentMeters, trueAscent * 0.2)
    }
}
