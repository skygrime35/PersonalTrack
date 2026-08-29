package com.personaltrack.ui.stats

import com.personaltrack.stats.ExplorationStats
import com.personaltrack.stats.Granularity
import com.personaltrack.stats.MonthlyExploration
import com.personaltrack.stats.PeriodBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.YearMonth
import java.util.Locale

class StatsUiStateTest {
    @Test
    fun `peakIndex returns the largest bucket`() {
        assertEquals(2, peakIndex(doubleArrayOf(1.0, 3.0, 5.0, 4.0)))
    }

    @Test
    fun `peakIndex is null when every value is zero`() {
        assertNull(peakIndex(DoubleArray(24)))
    }

    @Test
    fun `formatHour renders a 12-hour clock label for a 12-hour locale`() {
        assertEquals("12 AM", formatHour(0, Locale.ENGLISH))
        assertEquals("6 PM", formatHour(18, Locale.ENGLISH))
        assertEquals("12 PM", formatHour(12, Locale.ENGLISH))
    }

    @Test
    fun `formatHour renders a 24-hour clock label for a 24-hour locale`() {
        assertEquals("00:00", formatHour(0, Locale.FRENCH))
        assertEquals("18:00", formatHour(18, Locale.FRENCH))
    }

    @Test
    fun `weekdayLetter follows Monday-first order`() {
        assertEquals("M", weekdayLetter(0, Locale.ENGLISH))
        assertEquals("S", weekdayLetter(5, Locale.ENGLISH))
        assertEquals("S", weekdayLetter(6, Locale.ENGLISH))
    }

    @Test
    fun `weekdayFullName follows Monday-first order`() {
        assertEquals("Monday", weekdayFullName(0, Locale.ENGLISH))
        assertEquals("Sunday", weekdayFullName(6, Locale.ENGLISH))
    }

    @Test
    fun `weekdayFullName localizes to French`() {
        assertEquals("lundi", weekdayFullName(0, Locale.FRENCH))
    }

    @Test
    fun `formatPercent rounds down and floors near-zero at under-1 percent`() {
        assertEquals("0%", formatPercent(0.0))
        assertEquals("<1%", formatPercent(0.004))
        assertEquals("12%", formatPercent(0.124))
    }

    @Test
    fun `currentMonthNoveltyRatio falls back to the most recent month when none matches`() {
        val stats =
            ExplorationStats(
                uniqueCellCount = 10,
                monthly =
                    listOf(
                        MonthlyExploration(
                            YearMonth.of(2020, 1),
                            cellsVisited = 4,
                            newCells = 4,
                            noveltyRatio = 1.0,
                            cumulativeCellCount = 4,
                        ),
                        MonthlyExploration(
                            YearMonth.of(2020, 2),
                            cellsVisited = 8,
                            newCells = 2,
                            noveltyRatio = 0.25,
                            cumulativeCellCount = 6,
                        ),
                    ),
            )
        assertEquals(0.25, currentMonthNoveltyRatio(stats)!!, 0.0001)
    }

    @Test
    fun `currentMonthNoveltyRatio is null with no exploration data`() {
        assertNull(currentMonthNoveltyRatio(ExplorationStats(0, emptyList())))
    }

    @Test
    fun `shortBucketLabel formats each granularity`() {
        val weekBucket = PeriodBucket("2026-W32", 0, 0, 0.0, 0, 0)
        val monthBucket = PeriodBucket("2026-08", 0, 0, 0.0, 0, 0)
        val yearBucket = PeriodBucket("2026", 0, 0, 0.0, 0, 0)

        assertEquals("W32", shortBucketLabel(weekBucket, Granularity.WEEK, Locale.ENGLISH, "W"))
        assertEquals("Aug", shortBucketLabel(monthBucket, Granularity.MONTH, Locale.ENGLISH, "W"))
        assertEquals("2026", shortBucketLabel(yearBucket, Granularity.YEAR, Locale.ENGLISH, "W"))
    }

    @Test
    fun `shortBucketLabel localizes the month name and the week prefix`() {
        val weekBucket = PeriodBucket("2026-W32", 0, 0, 0.0, 0, 0)
        val monthBucket = PeriodBucket("2026-08", 0, 0, 0.0, 0, 0)

        assertEquals("S32", shortBucketLabel(weekBucket, Granularity.WEEK, Locale.FRENCH, "S"))
        assertEquals("août", shortBucketLabel(monthBucket, Granularity.MONTH, Locale.FRENCH, "S"))
    }
}
