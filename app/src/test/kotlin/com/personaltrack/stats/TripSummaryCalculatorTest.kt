package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.elevation.ElevationSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ascent/descent moved to [com.personaltrack.stats.elevation.AscentDescent], whose GPS threshold is
 * 8 m rather than the 3 m this used to apply: raw GNSS altitude carries several metres of vertical
 * noise per fix, and a 3 m dead-band lets that noise accumulate into hundreds of imaginary metres
 * over a long track. The expectations below moved with it.
 */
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
        val points = listOf(pointAt(100.0, 0L), pointAt(110.0, 1_000L), pointAt(120.0, 2_000L), pointAt(130.0, 3_000L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 40.0, elapsedMillis = 3_000L, movingMillis = 3_000L)

        assertEquals(30.0, summary.ascentMeters, 0.0001)
        assertEquals(0.0, summary.descentMeters, 0.0)
        assertEquals(100.0, summary.altMinMeters!!, 0.0001)
        assertEquals(130.0, summary.altMaxMeters!!, 0.0001)
    }

    @Test
    fun `steps under the threshold still count once they add up past it`() {
        val points = listOf(pointAt(100.0, 0L), pointAt(105.0, 1_000L), pointAt(110.0, 2_000L), pointAt(115.0, 3_000L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 40.0, elapsedMillis = 3_000L, movingMillis = 3_000L)

        // The anchor only moves when the drift clears AscentDescent's GPS threshold: 100 -> 110
        // is credited, then 110 -> 115 is still pending when the trip ends.
        assertEquals(10.0, summary.ascentMeters, 0.0001)
        assertEquals(0.0, summary.descentMeters, 0.0)
    }

    @Test
    fun `noise within the GPS hysteresis threshold is ignored`() {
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
        val points = listOf(pointAt(100.0, 0L), pointAt(110.0, 1_000L), pointAt(100.0, 2_000L))

        val summary = TripSummaryCalculator.compute(points, distanceMeters = 20.0, elapsedMillis = 2_000L, movingMillis = 2_000L)

        assertEquals(10.0, summary.ascentMeters, 0.0001)
        assertEquals(10.0, summary.descentMeters, 0.0001)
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

    @Test
    fun `the source-aware overload applies the DEM threshold where the legacy one applies the GPS one`() {
        // 4 m steps: below AscentDescent's 8 m GNSS dead-band, above its 2 m DEM/barometric one.
        val points = listOf(pointAt(100.0, 0L), pointAt(104.0, 1_000L), pointAt(108.0, 2_000L))
        val demTrack = PresentedTrack(points, List(points.size) { ElevationSource.DEM })

        val asGps = TripSummaryCalculator.compute(points, distanceMeters = 30.0, elapsedMillis = 2_000L, movingMillis = 2_000L)
        val asDem = TripSummaryCalculator.compute(points, demTrack, distanceMeters = 30.0, elapsedMillis = 2_000L, movingMillis = 2_000L)

        assertEquals(0.0, asGps.ascentMeters, 0.0)
        assertEquals(8.0, asDem.ascentMeters, 0.0001)
    }

    @Test
    fun `speed and count come from the raw fixes, altitude figures from the presented ones`() {
        // Same trip, same timestamps: the presented track is pulled onto a path half as long, which
        // is exactly the kind of change that must never reach a speed or a distance.
        val raw = (0 until 3).map { TrackPointEntity(tripId = 1L, ts = it * 10_000L, lat = 45.0 + it * 0.001, lon = 5.0, altitude = 100.0) }
        val presented = raw.mapIndexed { index, point -> point.copy(lat = 45.0 + index * 0.0005, altitude = 51.0 + index) }
        val track = PresentedTrack(presented, List(presented.size) { ElevationSource.DEM })

        val summary =
            TripSummaryCalculator.compute(raw, track, distanceMeters = 222.0, elapsedMillis = 20_000L, movingMillis = 20_000L)

        assertEquals(SpeedEngine.topSpeedMps(raw), summary.topSpeedMps, 0.0001)
        assertTrue("the presented geometry must not set the record", summary.topSpeedMps > SpeedEngine.topSpeedMps(presented))
        assertEquals(222.0, summary.distanceMeters, 0.0)
        assertEquals(3, summary.pointCount)
        assertEquals(51.0, summary.altMinMeters!!, 0.0001)
        assertEquals(53.0, summary.altMaxMeters!!, 0.0001)
    }

    @Test
    fun `the source-aware overload refuses a presented track of a different length`() {
        val points = listOf(pointAt(100.0, 0L), pointAt(100.0, 1_000L))

        assertThrows(IllegalArgumentException::class.java) {
            TripSummaryCalculator.compute(
                points,
                PresentedTrack.raw(points.take(1)),
                distanceMeters = 0.0,
                elapsedMillis = 0L,
                movingMillis = 0L,
            )
        }
    }
}
