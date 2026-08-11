package com.personaltrack.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class StatsFormatTest {
    @Test
    fun `formatDistance below 1km rounds to meters`() {
        assertEquals("850 m", formatDistance(850.0))
        assertEquals("0 m", formatDistance(0.0))
        assertEquals("999 m", formatDistance(999.0))
    }

    @Test
    fun `formatDistance at or above 1km uses one decimal`() {
        assertEquals("1.0 km", formatDistance(1_000.0))
        assertEquals("12.4 km", formatDistance(12_400.0))
        assertEquals("12.4 km", formatDistance(12_449.0))
    }

    @Test
    fun `formatDuration under an hour shows minutes only`() {
        assertEquals("0 min", formatDuration(0L))
        assertEquals("5 min", formatDuration(300_000L))
        assertEquals("59 min", formatDuration(59 * 60_000L))
    }

    @Test
    fun `formatDuration an hour or more shows hh mm`() {
        assertEquals("1h 00", formatDuration(60 * 60_000L))
        assertEquals("2h 05", formatDuration(2 * 60 * 60_000L + 5 * 60_000L))
    }

    @Test
    fun `formatSpeed converts meters per second to km per hour`() {
        assertEquals("0.0 km/h", formatSpeed(0.0))
        assertEquals("3.6 km/h", formatSpeed(1.0))
        assertEquals("18.0 km/h", formatSpeed(5.0))
    }
}
