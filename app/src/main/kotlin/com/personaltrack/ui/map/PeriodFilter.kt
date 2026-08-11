package com.personaltrack.ui.map

import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate

/** Period filter chips on the global map (must-have #8): applies identically to both TRACES and HALO modes. */
sealed interface PeriodFilter {
    data object AllTime : PeriodFilter

    data object ThisYear : PeriodFilter

    data object ThisMonth : PeriodFilter

    data object ThisWeek : PeriodFilter

    data class Custom(val fromTs: Long, val toTs: Long) : PeriodFilter

    /**
     * `[from, to]` millis bound for this filter, or `null` for [AllTime] (no bound — query every
     * point). [clock] is injectable so "now" is deterministic in tests.
     */
    fun range(clock: Clock = Clock.systemDefaultZone()): LongRange? =
        when (this) {
            AllTime -> null
            ThisYear -> boundedRange(LocalDate.now(clock).withDayOfYear(1), clock)
            ThisMonth -> boundedRange(LocalDate.now(clock).withDayOfMonth(1), clock)
            ThisWeek -> boundedRange(LocalDate.now(clock).with(DayOfWeek.MONDAY), clock)
            is Custom -> fromTs..toTs
        }

    private fun boundedRange(
        start: LocalDate,
        clock: Clock,
    ): LongRange {
        val fromTs = start.atStartOfDay(clock.zone).toInstant().toEpochMilli()
        val toTs = Instant.now(clock).toEpochMilli()
        return fromTs..toTs
    }
}
