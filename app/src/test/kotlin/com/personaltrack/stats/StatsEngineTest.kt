package com.personaltrack.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsEngineTest {
    // --- periodSeries ---

    @Test
    fun `periodSeries returns empty list for no trips`() {
        assertTrue(StatsEngine.periodSeries(emptyList(), granularity = Granularity.DAY, zone = UTC).isEmpty())
    }

    @Test
    fun `periodSeries DAY fills gaps between first and last trip`() {
        val trips = listOf(trip(2026, 1, 1, distanceMeters = 5_000.0), trip(2026, 1, 4, distanceMeters = 3_000.0))
        val series = StatsEngine.periodSeries(trips, granularity = Granularity.DAY, zone = UTC)

        assertEquals(4, series.size) // Jan 1, 2, 3, 4
        assertEquals("2026-01-01", series[0].label)
        assertEquals(5_000.0, series[0].distanceMeters, 0.0)
        assertEquals(1, series[0].tripCount)
        // gap days
        assertEquals("2026-01-02", series[1].label)
        assertEquals(0.0, series[1].distanceMeters, 0.0)
        assertEquals(0, series[1].tripCount)
        assertEquals("2026-01-03", series[2].label)
        assertEquals(0, series[2].tripCount)
        assertEquals("2026-01-04", series[3].label)
        assertEquals(3_000.0, series[3].distanceMeters, 0.0)
        // buckets are contiguous: end of one == start of next
        assertEquals(series[0].endTs, series[1].startTs)
    }

    @Test
    fun `periodSeries WEEK buckets start on Monday (ISO week)`() {
        // 2026-08-11 is a Tuesday -> week should start 2026-08-10 (Monday)
        val trips = listOf(trip(2026, 8, 11, distanceMeters = 2_000.0))
        val series = StatsEngine.periodSeries(trips, granularity = Granularity.WEEK, zone = UTC)

        assertEquals(1, series.size)
        assertEquals(ts(2026, 8, 10), series[0].startTs)
        assertEquals("2026-W33", series[0].label)
    }

    @Test
    fun `periodSeries MONTH and YEAR fill gaps across boundaries`() {
        val trips = listOf(trip(2025, 11, 15), trip(2026, 1, 5))
        val monthly = StatsEngine.periodSeries(trips, granularity = Granularity.MONTH, zone = UTC)
        assertEquals(listOf("2025-11", "2025-12", "2026-01"), monthly.map { it.label })

        val yearly = StatsEngine.periodSeries(trips, granularity = Granularity.YEAR, zone = UTC)
        assertEquals(listOf("2025", "2026"), yearly.map { it.label })
    }

    @Test
    fun `periodSeries single trip yields single bucket`() {
        val series = StatsEngine.periodSeries(listOf(trip(2026, 3, 3)), granularity = Granularity.MONTH, zone = UTC)
        assertEquals(1, series.size)
        assertEquals(1, series[0].tripCount)
    }

    // --- records ---

    @Test
    fun `records on empty trips returns EMPTY without throwing`() {
        val records = StatsEngine.records(emptyList(), zone = UTC)
        assertEquals(Records.EMPTY, records)
        assertEquals(0, records.totalTrips)
        assertNull(records.longestTripByDistance)
        assertNull(records.biggestDayByDistance)
    }

    @Test
    fun `records picks longest trip by distance and by duration independently`() {
        val far = trip(2026, 1, 1, distanceMeters = 20_000.0, movingTimeMillis = 60_000L)
        val long = trip(2026, 1, 2, distanceMeters = 500.0, movingTimeMillis = 5_000_000L)
        val records = StatsEngine.records(listOf(far, long), zone = UTC)

        assertEquals(far.id, records.longestTripByDistance?.id)
        assertEquals(long.id, records.longestTripByDuration?.id)
        assertEquals(20_500.0, records.totalDistanceMeters, 0.0)
    }

    @Test
    fun `records biggestDayByDistance sums same-day trips`() {
        val morning = trip(2026, 5, 1, hour = 8, distanceMeters = 1_000.0)
        val evening = trip(2026, 5, 1, hour = 18, distanceMeters = 4_000.0)
        val otherDay = trip(2026, 5, 2, distanceMeters = 3_000.0)
        val records = StatsEngine.records(listOf(morning, evening, otherDay), zone = UTC)

        assertEquals(java.time.LocalDate.of(2026, 5, 1), records.biggestDayByDistance?.date)
        assertEquals(5_000.0, records.biggestDayByDistance?.distanceMeters ?: -1.0, 0.0)
    }

    @Test
    fun `records longestActiveDayStreak counts consecutive days and crosses a month boundary`() {
        val trips =
            listOf(
                trip(2026, 1, 30),
                trip(2026, 1, 31),
                trip(2026, 2, 1),
                trip(2026, 2, 2),
                // gap
                trip(2026, 2, 10),
            )
        val records = StatsEngine.records(trips, zone = UTC)
        assertEquals(4, records.longestActiveDayStreak)
    }

    @Test
    fun `records longestActiveDayStreak is 1 for a single trip`() {
        assertEquals(1, StatsEngine.records(listOf(trip(2026, 1, 1)), zone = UTC).longestActiveDayStreak)
    }

    // --- hourlyProfile ---

    @Test
    fun `hourlyProfile falls back to trip start hour when no points given`() {
        val t = trip(2026, 1, 1, hour = 14, distanceMeters = 3_000.0)
        val profile = StatsEngine.hourlyProfile(listOf(t), emptyList(), UTC)

        assertEquals(3_000.0, profile[14], 0.0)
        assertEquals(24, profile.size)
        assertEquals(3_000.0, profile.sum(), 0.0)
    }

    @Test
    fun `hourlyProfile splits distance across the real hours points were recorded`() {
        val t = trip(2026, 1, 1, hour = 23, minute = 50, distanceMeters = 999_999.0)
        // second point is still hour 23, third point (00:05 next day) is hour 0
        val points =
            listOf(
                point(t.id, 2026, 1, 1, 23, 50, lat = 45.0, lon = 5.0),
                point(t.id, 2026, 1, 1, 23, 55, lat = 45.01, lon = 5.0),
                point(t.id, 2026, 1, 2, 0, 5, lat = 45.02, lon = 5.0),
            )
        val profile = StatsEngine.hourlyProfile(listOf(t), points, UTC)

        assertTrue("distance should land in hour 23 (segment starting there)", profile[23] > 0.0)
        assertTrue("distance should land in hour 0 (segment starting there)", profile[0] > 0.0)
        // Real point-to-point distance is ~2.2 km (2 x 0.01 deg of latitude);
        // trip.distanceMeters (999_999) must not be used when points are given.
        assertTrue(profile.sum() < 10_000.0)
    }

    @Test
    fun `hourlyProfile excludes a teleported intra-segment pair`() {
        val t = trip(2026, 1, 1, hour = 10, distanceMeters = 0.0)
        val points =
            listOf(
                point(t.id, 2026, 1, 1, 10, 0, lat = 45.0, lon = 5.0),
                // ~1000 km away 10 minutes later, same segment: implied speed is absurdly above the
                // plausibility cap — e.g. a corrupted fix. Must contribute zero, not the raw haversine.
                point(t.id, 2026, 1, 1, 10, 10, lat = 45.0, lon = 16.0),
            )
        val profile = StatsEngine.hourlyProfile(listOf(t), points, UTC)
        assertEquals(0.0, profile.sum(), 0.0)
    }

    @Test
    fun `hourlyProfile skips distance across a segment break`() {
        val t = trip(2026, 1, 1, hour = 10, distanceMeters = 0.0)
        val points =
            listOf(
                point(t.id, 2026, 1, 1, 10, 0, lat = 45.0, lon = 5.0, segment = 0),
                // auto-pause, resumes far away in a new segment: must not count as travelled distance
                point(t.id, 2026, 1, 1, 12, 0, lat = 50.0, lon = 10.0, segment = 1),
            )
        val profile = StatsEngine.hourlyProfile(listOf(t), points, UTC)
        assertEquals(0.0, profile.sum(), 0.0)
    }

    @Test
    fun `hourlyProfile on no trips returns all-zero array`() {
        val profile = StatsEngine.hourlyProfile(emptyList(), emptyList(), UTC)
        assertEquals(24, profile.size)
        assertEquals(0.0, profile.sum(), 0.0)
    }

    // --- weekdayProfile ---

    @Test
    fun `weekdayProfile indexes Monday at 0 and Sunday at 6`() {
        // 2026-08-10 is a Monday, 2026-08-16 is a Sunday
        val monday = trip(2026, 8, 10, distanceMeters = 1_000.0)
        val sunday = trip(2026, 8, 16, distanceMeters = 2_000.0)
        val profile = StatsEngine.weekdayProfile(listOf(monday, sunday), zone = UTC)

        assertEquals(7, profile.size)
        assertEquals(1_000.0, profile[0], 0.0)
        assertEquals(2_000.0, profile[6], 0.0)
        assertEquals(0.0, profile[1], 0.0)
    }

    @Test
    fun `weekdayProfile on no trips returns all-zero array`() {
        val profile = StatsEngine.weekdayProfile(emptyList(), zone = UTC)
        assertEquals(7, profile.size)
        assertEquals(0.0, profile.sum(), 0.0)
    }

    // --- multi-day trip: point-pair attribution (real bug: a trip resumed across days used to dump
    // its entire distance on the day it started, see [multiDayTrip]'s own doc) ---

    @Test
    fun `periodSeries WEEK keeps a multi-day trip's split in the same bucket when it doesn't cross a week`() {
        val (trip, points) = multiDayTrip()
        val series = StatsEngine.periodSeries(listOf(trip), points, granularity = Granularity.WEEK, zone = UTC)

        // J (Sat 2026-01-31) and J+1 (Sun 2026-02-01) are the same ISO week -> a single bucket, but
        // the two days' distances must both be present (1000.75 + 2001.51), not the trip's raw
        // distanceMeters double-counted or the whole thing missing.
        assertEquals(1, series.size)
        assertEquals(3_002.2630194032, series[0].distanceMeters, 0.01)
        assertEquals(1, series[0].tripCount)
    }

    @Test
    fun `periodSeries MONTH splits a multi-day trip's distance across the days it actually covered`() {
        val (trip, points) = multiDayTrip()
        val series = StatsEngine.periodSeries(listOf(trip), points, granularity = Granularity.MONTH, zone = UTC)

        assertEquals(listOf("2026-01", "2026-02"), series.map { it.label })
        // 1000.75 m on J (Jan) ...
        assertEquals(1_000.7543398010666, series[0].distanceMeters, 0.01)
        // ... 2001.51 m on J+1 (Feb) - not the trip's whole ~3003 m stacked on January alone.
        assertEquals(2_001.5086796021333, series[1].distanceMeters, 0.01)
        // Trip count stays whole, attributed once to the trip's own startTs bucket (January).
        assertEquals(1, series[0].tripCount)
        assertEquals(0, series[1].tripCount)
    }

    @Test
    fun `records biggestDayByDistance picks the day that actually moved more, not the trip's start day`() {
        val (trip, points) = multiDayTrip()
        val records = StatsEngine.records(listOf(trip), points, zone = UTC)

        // J+1 (2026-02-01) moved ~2001.51 m and must win - NOT J (2026-01-31, the trip's startTs day)
        // with the old, wrong "whole trip on start day" attribution (~3002 m).
        assertEquals(java.time.LocalDate.of(2026, 2, 1), records.biggestDayByDistance?.date)
        assertEquals(2_001.5086796021333, records.biggestDayByDistance?.distanceMeters ?: -1.0, 0.01)
    }

    @Test
    fun `records longestActiveDayStreak counts both days a multi-day trip actually moved on`() {
        val (trip, points) = multiDayTrip()
        val records = StatsEngine.records(listOf(trip), points, zone = UTC)

        assertEquals(2, records.longestActiveDayStreak)
    }

    @Test
    fun `weekdayProfile splits a multi-day trip across the weekdays it actually covered`() {
        val (trip, points) = multiDayTrip()
        val profile = StatsEngine.weekdayProfile(listOf(trip), points, zone = UTC)

        // 2026-01-31 is a Saturday (index 5), 2026-02-01 is a Sunday (index 6).
        assertEquals(1_000.7543398010666, profile[5], 0.01)
        assertEquals(2_001.5086796021333, profile[6], 0.01)
        assertEquals(0.0, profile[0], 0.0)
    }
}
