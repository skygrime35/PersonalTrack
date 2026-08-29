package com.personaltrack.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Zone arithmetic behind the waypoint sheets' "Advanced" date/time controls. Everything is pinned to
 * a fixed non-UTC zone on purpose: the bug class this guards against (Material 3's date picker
 * speaking UTC midnight while a waypoint timestamp is an instant) is invisible under UTC.
 */
class WaypointDateTimeMathTest {
    private val paris: ZoneId = ZoneId.of("Europe/Paris")

    private fun millisAt(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zone: ZoneId = paris,
    ): Long = LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun localOf(
        millis: Long,
        zone: ZoneId = paris,
    ): LocalDateTime = Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime()

    @Test
    fun `the picker's initial day is the local calendar day, not the UTC one`() {
        // 00:30 in Paris (summer, UTC+2) is still the previous day in UTC — the picker must open on the 29th.
        val millis = millisAt(2026, 8, 29, 0, 30)

        val picked = WaypointDateTimeMath.utcDateMillis(millis, paris)

        assertEquals(
            LocalDateTime.of(2026, 8, 29, 0, 0),
            Instant.ofEpochMilli(picked).atZone(ZoneOffset.UTC).toLocalDateTime(),
        )
    }

    @Test
    fun `picking the day already shown leaves the timestamp untouched`() {
        val millis = millisAt(2026, 8, 29, 23, 45)

        val roundTripped = WaypointDateTimeMath.withDate(millis, WaypointDateTimeMath.utcDateMillis(millis, paris), paris)

        assertEquals(millis, roundTripped)
    }

    @Test
    fun `changing the date keeps the local time of day`() {
        val millis = millisAt(2026, 8, 29, 14, 5)
        val target = WaypointDateTimeMath.utcDateMillis(millisAt(2026, 3, 1, 12, 0), paris)

        val moved = WaypointDateTimeMath.withDate(millis, target, paris)

        assertEquals(LocalDateTime.of(2026, 3, 1, 14, 5), localOf(moved))
    }

    @Test
    fun `changing the time keeps the local day and zeroes the seconds`() {
        val millis = millisAt(2026, 8, 29, 14, 5) + 42_000L

        val moved = WaypointDateTimeMath.withTime(millis, hour = 6, minute = 7, zone = paris)

        assertEquals(LocalDateTime.of(2026, 8, 29, 6, 7), localOf(moved))
    }

    @Test
    fun `hour and minute are read in the local zone`() {
        val millis = millisAt(2026, 8, 29, 14, 5)

        assertEquals(14, WaypointDateTimeMath.hourOf(millis, paris))
        assertEquals(5, WaypointDateTimeMath.minuteOf(millis, paris))
        // Same instant, 12:05 UTC — the zone is what makes the picker open on the user's own clock.
        assertEquals(12, WaypointDateTimeMath.hourOf(millis, ZoneOffset.UTC))
    }

    @Test
    fun `a time inside a DST spring-forward gap is pushed past the gap instead of failing`() {
        // Europe/Paris jumps 02_00 to 03_00 on 2026-03-29: 02:30 never happens that day.
        val millis = millisAt(2026, 3, 29, 12, 0)

        val moved = WaypointDateTimeMath.withTime(millis, hour = 2, minute = 30, zone = paris)

        assertEquals(LocalDateTime.of(2026, 3, 29, 3, 30), localOf(moved))
    }
}
