package com.personaltrack.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class PeriodFilterTest {
    private val zone = ZoneId.of("UTC")

    // 2026-08-11 (Tuesday) 15:30 UTC, matching "today" in this session.
    private val fixedNow = LocalDateTime.of(2026, 8, 11, 15, 30).atZone(zone).toInstant()
    private val clock = Clock.fixed(fixedNow, zone)

    @Test
    fun `AllTime has no bound`() {
        assertNull(PeriodFilter.AllTime.range(clock))
    }

    @Test
    fun `ThisWeek starts on Monday of the current week`() {
        val range = PeriodFilter.ThisWeek.range(clock)!!
        val expectedStart = LocalDateTime.of(2026, 8, 10, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedStart, range.first)
        assertEquals(fixedNow.toEpochMilli(), range.last)
    }

    @Test
    fun `ThisMonth starts on the 1st of the current month`() {
        val range = PeriodFilter.ThisMonth.range(clock)!!
        val expectedStart = LocalDateTime.of(2026, 8, 1, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedStart, range.first)
    }

    @Test
    fun `ThisYear starts on January 1st of the current year`() {
        val range = PeriodFilter.ThisYear.range(clock)!!
        val expectedStart = LocalDateTime.of(2026, 1, 1, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedStart, range.first)
    }

    @Test
    fun `Custom returns its own bounds untouched`() {
        val range = PeriodFilter.Custom(100L, 200L).range(clock)!!
        assertEquals(100L, range.first)
        assertEquals(200L, range.last)
    }

    @Test
    fun `range is deterministic across different instants of the same clock`() {
        val other = Clock.fixed(Instant.ofEpochMilli(fixedNow.toEpochMilli() + 5_000), zone)
        val a = PeriodFilter.ThisWeek.range(clock)!!
        val b = PeriodFilter.ThisWeek.range(other)!!
        assertEquals(a.first, b.first)
    }
}
