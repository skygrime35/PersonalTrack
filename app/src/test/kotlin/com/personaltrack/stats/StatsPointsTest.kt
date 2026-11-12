package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

/** [StatsPoints.slim] keeps everything the Stats engines read: every figure is the same over slim points. */
class StatsPointsTest {
    @Test
    fun `every Stats engine gives the same figures over slim points`() {
        val trips = listOf(trip(2026, 3, 2, hour = 8), trip(2026, 3, 9, hour = 17), trip(2026, 4, 1, hour = 23, minute = 30))
        val random = Random(7)
        val full =
            trips.flatMap { trip ->
                List(3_000) { i ->
                    TrackPointEntity(
                        id = trip.id * 10_000 + i,
                        tripId = trip.id,
                        ts = trip.startTs + i * 1_000L,
                        lat = 45.0 + trip.id * 0.01 + i * 0.00008 + random.nextDouble(-2e-5, 2e-5),
                        lon = 5.0 + 0.002 * sin(i / 90.0),
                        altitude = 300.0 + i * 0.1,
                        accuracyMeters = 3f + random.nextFloat() * 10,
                        speedMps = if (i % 17 == 0) null else 8f + random.nextFloat() * 6,
                        segment = i / 1_000,
                        verticalAccuracyMeters = 4f,
                        speedAccuracyMps = 0.5f,
                        bearingDeg = 10f,
                        provider = "fused",
                    )
                }
            }
        val slim = full.map(StatsPoints::slim)

        for (granularity in Granularity.entries) {
            assertEquals(StatsEngine.periodSeries(trips, full, granularity, UTC), StatsEngine.periodSeries(trips, slim, granularity, UTC))
        }
        assertEquals(StatsEngine.records(trips, full, UTC), StatsEngine.records(trips, slim, UTC))
        assertArrayEquals(StatsEngine.hourlyProfile(trips, full, UTC), StatsEngine.hourlyProfile(trips, slim, UTC), 0.0)
        assertArrayEquals(StatsEngine.weekdayProfile(trips, full, UTC), StatsEngine.weekdayProfile(trips, slim, UTC), 0.0)
        assertEquals(ExplorationEngine.explorationStats(full, UTC), ExplorationEngine.explorationStats(slim, UTC))
        assertEquals(SpeedEngine.speedRecords(trips, full, UTC), SpeedEngine.speedRecords(trips, slim, UTC))
    }
}
