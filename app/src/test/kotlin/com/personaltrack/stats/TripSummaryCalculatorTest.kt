package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        val points = listOf(pointAt(100.0, 0L), pointAt(105.0, 1_000L), pointAt(110.0, 2_000L), pointAt(115.0, 3_000L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 40.0, elapsedMillis = 3_000L, movingMillis = 3_000L)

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
        val points = listOf(pointAt(100.0, 0L), pointAt(110.0, 1_000L), pointAt(102.0, 2_000L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 20.0, elapsedMillis = 2_000L, movingMillis = 2_000L)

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
}
