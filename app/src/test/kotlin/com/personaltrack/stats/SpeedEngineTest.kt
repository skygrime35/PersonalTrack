package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedEngineTest {
    // --- avgMovingSpeedMps ---

    @Test
    fun `avgMovingSpeedMps divides distance by moving time`() {
        val t = trip(2026, 1, 1, distanceMeters = 1_000.0, movingTimeMillis = 100_000L)
        assertEquals(10.0, SpeedEngine.avgMovingSpeedMps(t), 0.0001)
    }

    @Test
    fun `avgMovingSpeedMps is zero when movingTime is zero`() {
        val t = trip(2026, 1, 1, distanceMeters = 1_000.0, movingTimeMillis = 0L)
        assertEquals(0.0, SpeedEngine.avgMovingSpeedMps(t), 0.0)
    }

    // --- globalAvgMovingSpeedMps ---

    @Test
    fun `globalAvgMovingSpeedMps is distance-weighted across trips`() {
        val slow = trip(2026, 1, 1, distanceMeters = 1_000.0, movingTimeMillis = 1_000_000L)
        val fast = trip(2026, 1, 2, distanceMeters = 9_000.0, movingTimeMillis = 1_000_000L)
        val avg = SpeedEngine.globalAvgMovingSpeedMps(listOf(slow, fast))
        // (1000 + 9000) m / 2000 s = 5 m/s
        assertEquals(5.0, avg, 0.0001)
    }

    @Test
    fun `globalAvgMovingSpeedMps is zero when total moving time is zero`() {
        val t = trip(2026, 1, 1, distanceMeters = 1_000.0, movingTimeMillis = 0L)
        assertEquals(0.0, SpeedEngine.globalAvgMovingSpeedMps(listOf(t)), 0.0)
    }

    @Test
    fun `globalAvgMovingSpeedMps is zero for no trips`() {
        assertEquals(0.0, SpeedEngine.globalAvgMovingSpeedMps(emptyList()), 0.0)
    }

    // --- bucketAvgSpeedMps ---

    @Test
    fun `bucketAvgSpeedMps derives speed from a bucket's cumulated distance and moving time`() {
        val bucket = PeriodBucket("2026-01", 0L, 0L, distanceMeters = 3_600.0, movingTimeMillis = 3_600_000L, tripCount = 2)
        assertEquals(1.0, SpeedEngine.bucketAvgSpeedMps(bucket), 0.0001)
    }

    @Test
    fun `bucketAvgSpeedMps is zero for an empty bucket`() {
        val bucket = PeriodBucket("2026-01", 0L, 0L, distanceMeters = 0.0, movingTimeMillis = 0L, tripCount = 0)
        assertEquals(0.0, SpeedEngine.bucketAvgSpeedMps(bucket), 0.0)
    }

    // --- topSpeedMps ---

    private fun pointAt(
        tripId: Long,
        millis: Long,
        lat: Double,
        lon: Double,
        segment: Int = 0,
        speedMps: Float? = null,
    ): TrackPointEntity = TrackPointEntity(tripId = tripId, ts = millis, lat = lat, lon = lon, segment = segment, speedMps = speedMps)

    @Test
    fun `topSpeedMps uses reported speedMps when present`() {
        val base = ts(2026, 1, 1)
        val points =
            listOf(
                pointAt(1, base, 45.0, 5.0, speedMps = 3f),
                pointAt(1, base + 5_000, 45.0, 5.0, speedMps = 12.5f),
            )
        assertEquals(12.5, SpeedEngine.topSpeedMps(points), 0.0001)
    }

    @Test
    fun `topSpeedMps derives speed from consecutive same-segment points when speedMps is absent`() {
        val base = ts(2026, 1, 1)
        // ~11 m (0.0001 deg latitude) apart over 5 s => ~2.2 m/s, well within the plausibility cap
        val points =
            listOf(
                pointAt(1, base, 45.0, 5.0),
                pointAt(1, base + 5_000, 45.0001, 5.0),
            )
        val top = SpeedEngine.topSpeedMps(points)
        assertTrue("expected a positive derived speed, was $top", top > 0.0)
        assertTrue("derived speed should be plausible (<70 m/s), was $top", top < 70.0)
    }

    @Test
    fun `topSpeedMps ignores pairs with less than 2 seconds gap`() {
        val base = ts(2026, 1, 1)
        val points =
            listOf(
                // 0.01 deg apart in 1 second: would be an absurd ~1100 m/s if not filtered
                pointAt(1, base, 45.0, 5.0),
                pointAt(1, base + 1_000, 45.01, 5.0),
            )
        assertEquals(0.0, SpeedEngine.topSpeedMps(points), 0.0)
    }

    @Test
    fun `topSpeedMps rejects derived speeds above the plausibility cap`() {
        val base = ts(2026, 1, 1)
        val points =
            listOf(
                // 1 deg apart (~111 km) in 10 s => ~11 km/s, way above the 70 m/s cap
                pointAt(1, base, 45.0, 5.0),
                pointAt(1, base + 10_000, 46.0, 5.0),
            )
        assertEquals(0.0, SpeedEngine.topSpeedMps(points), 0.0)
    }

    @Test
    fun `topSpeedMps rejects an implausible raw speedMps value`() {
        val points = listOf(pointAt(1, ts(2026, 1, 1), 45.0, 5.0, speedMps = 200f))
        assertEquals(0.0, SpeedEngine.topSpeedMps(points), 0.0)
    }

    @Test
    fun `topSpeedMps ignores pairs across a segment break`() {
        val base = ts(2026, 1, 1)
        val points =
            listOf(
                pointAt(1, base, 45.0, 5.0, segment = 0),
                pointAt(1, base + 10_000, 50.0, 10.0, segment = 1),
            )
        assertEquals(0.0, SpeedEngine.topSpeedMps(points), 0.0)
    }

    @Test
    fun `topSpeedMps is zero for no points`() {
        assertEquals(0.0, SpeedEngine.topSpeedMps(emptyList()), 0.0)
    }

    @Test
    fun `topSpeedMps ignores a single Doppler glitch in a steady drive`() {
        val base = ts(2026, 1, 1)
        val points =
            (0 until 30).map { i ->
                pointAt(1, base + i * 1_000L, 45.0, 5.0, speedMps = if (i == 15) 60f else 10f)
            }
        assertEquals(10.0, SpeedEngine.topSpeedMps(points), 0.0001)
    }

    @Test
    fun `topSpeedMps keeps a real sustained peak`() {
        val base = ts(2026, 1, 1)
        val speeds = List(30) { i -> if (i in 14..16) 25f else 10f }
        val points = speeds.mapIndexed { i, v -> pointAt(1, base + i * 1_000L, 45.0, 5.0, speedMps = v) }
        assertEquals(25.0, SpeedEngine.topSpeedMps(points), 0.0001)
    }

    @Test
    fun `topSpeedMps keeps a two-sample peak and drops a lone spike beside it`() {
        val base = ts(2026, 1, 1)
        val speeds = listOf(10f, 10f, 20f, 20f, 10f, 10f, 60f, 10f, 10f)
        val points = speeds.mapIndexed { i, v -> pointAt(1, base + i * 1_000L, 45.0, 5.0, speedMps = v) }
        assertEquals(20.0, SpeedEngine.topSpeedMps(points), 0.0001)
    }

    @Test
    fun `speedRecords top speed ignores a glitch and dates the trip with the real peak`() {
        val glitchy = trip(2026, 1, 1)
        val real = trip(2026, 2, 15)
        val base = ts(2026, 1, 1)
        val glitchPoints = (0 until 10).map { i -> pointAt(glitchy.id, base + i * 1_000L, 45.0, 5.0, speedMps = if (i == 5) 60f else 8f) }
        val realPoints = (0 until 10).map { i -> pointAt(real.id, ts(2026, 2, 15) + i * 1_000L, 45.0, 5.0, speedMps = 15f) }
        val records = SpeedEngine.speedRecords(listOf(glitchy, real), glitchPoints + realPoints, UTC)
        assertEquals(15.0, records.topSpeedMps, 0.0001)
        assertEquals(java.time.LocalDate.of(2026, 2, 15), records.topSpeedDate)
    }

    // --- fastestTrip (trip-only path, no points — see StatsViewModel's light recompute tier) ---

    @Test
    fun `fastestTrip matches speedRecords fastestTrip for the same trips`() {
        val short = trip(2026, 1, 1, distanceMeters = 100.0, movingTimeMillis = 10_000L)
        val long = trip(2026, 1, 2, distanceMeters = 2_000.0, movingTimeMillis = 1_000_000L)
        val trips = listOf(short, long)
        assertEquals(SpeedEngine.speedRecords(trips, emptyList(), UTC).fastestTrip?.id, SpeedEngine.fastestTrip(trips)?.id)
        assertEquals(long.id, SpeedEngine.fastestTrip(trips)?.id)
    }

    @Test
    fun `fastestTrip is null for no trips or when none qualify`() {
        assertNull(SpeedEngine.fastestTrip(emptyList()))
        val short = trip(2026, 1, 1, distanceMeters = 50.0, movingTimeMillis = 10_000L)
        assertNull(SpeedEngine.fastestTrip(listOf(short)))
    }

    // --- speedRecords ---

    @Test
    fun `speedRecords on empty trips returns EMPTY without throwing`() {
        assertEquals(SpeedRecords.EMPTY, SpeedEngine.speedRecords(emptyList(), emptyList(), UTC))
    }

    @Test
    fun `speedRecords fastestTrip ignores trips under 200 meters`() {
        val short = trip(2026, 1, 1, distanceMeters = 100.0, movingTimeMillis = 10_000L) // 10 m/s but too short
        val long = trip(2026, 1, 2, distanceMeters = 2_000.0, movingTimeMillis = 1_000_000L) // 2 m/s but qualifies
        val records = SpeedEngine.speedRecords(listOf(short, long), emptyList(), UTC)

        assertEquals(long.id, records.fastestTrip?.id)
        assertEquals(2.0, records.fastestTripAvgSpeedMps, 0.0001)
    }

    @Test
    fun `speedRecords fastestTrip is null when every trip is under 200 meters`() {
        val short = trip(2026, 1, 1, distanceMeters = 50.0, movingTimeMillis = 10_000L)
        val records = SpeedEngine.speedRecords(listOf(short), emptyList(), UTC)
        assertNull(records.fastestTrip)
        assertEquals(0.0, records.fastestTripAvgSpeedMps, 0.0)
    }

    @Test
    fun `speedRecords fastestTrip skips trips with zero moving time`() {
        val zeroTime = trip(2026, 1, 1, distanceMeters = 5_000.0, movingTimeMillis = 0L)
        val records = SpeedEngine.speedRecords(listOf(zeroTime), emptyList(), UTC)
        assertNull(records.fastestTrip)
    }

    @Test
    fun `speedRecords topSpeedDate matches the trip the top speed was observed on`() {
        val t1 = trip(2026, 1, 1, distanceMeters = 1_000.0, movingTimeMillis = 100_000L)
        val t2 = trip(2026, 2, 15, distanceMeters = 1_000.0, movingTimeMillis = 100_000L)
        val points =
            listOf(
                pointAt(t1.id, ts(2026, 1, 1), 45.0, 5.0, speedMps = 5f),
                pointAt(t2.id, ts(2026, 2, 15), 45.0, 5.0, speedMps = 20f),
            )
        val records = SpeedEngine.speedRecords(listOf(t1, t2), points, UTC)

        assertEquals(20.0, records.topSpeedMps, 0.0001)
        assertEquals(java.time.LocalDate.of(2026, 2, 15), records.topSpeedDate)
    }

    @Test
    fun `speedRecords globalAvgMovingSpeedMps matches globalAvgMovingSpeedMps helper`() {
        val trips = listOf(trip(2026, 1, 1, distanceMeters = 1_000.0, movingTimeMillis = 500_000L))
        val records = SpeedEngine.speedRecords(trips, emptyList(), UTC)
        assertEquals(SpeedEngine.globalAvgMovingSpeedMps(trips), records.globalAvgMovingSpeedMps, 0.0001)
    }
}
