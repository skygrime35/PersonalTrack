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

/**
 * What the global map actually draws (must-have #8): a time-bounded [Period] (the former
 * standalone chip row), only the trip currently recording ([ActiveOnly] — the recording still
 * shows live, nothing else does), or an explicit set of completed trips ([Selection]). The trip
 * currently recording, if any, is never subject to this filter — it's "now" by definition and is
 * always merged in by [GlobalMapViewModel] regardless of which case is selected here.
 */
sealed interface TripDisplayFilter {
    data class Period(val period: PeriodFilter) : TripDisplayFilter

    data object ActiveOnly : TripDisplayFilter

    data class Selection(val tripIds: Set<Long>) : TripDisplayFilter
}

/**
 * Pure selection state backing `ChooseTripsDialog` (see GlobalMapScreen): the trip list starts in
 * single-tap mode, where tapping any row applies that trip alone (`TripDisplayFilter.Selection`
 * of one id) and closes the dialog immediately — no Apply button needed. A long-press on a row
 * switches to multi-select mode ([multiSelect] = true), where a tap instead toggles that row's
 * checkbox and an explicit Apply button is needed to commit [selectedIds].
 */
data class TripSelectionState(
    val multiSelect: Boolean,
    val selectedIds: Set<Long>,
) {
    /** Multi-select mode only: flips [id]'s checked state. Throws outside multi-select — see [enterMulti]. */
    fun toggle(id: Long): TripSelectionState {
        check(multiSelect) { "toggle() only applies once multi-select mode is entered — see enterMulti()" }
        return copy(selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id)
    }

    /** Switches into multi-select mode (idempotent) with [id] checked alongside whatever is already selected. */
    fun enterMulti(id: Long): TripSelectionState = copy(multiSelect = true, selectedIds = selectedIds + id)

    companion object {
        /**
         * Starting state for the dialog: mirrors what [TripDisplayFilter.Selection] the map is
         * currently showing. More than one id already selected means the user built that set via
         * multi-select before, so the list reopens directly in multi-select mode with those trips
         * checked; zero or one id (no selection yet, or a single trip picked by a plain tap) starts
         * in single-tap mode instead.
         */
        fun initial(currentlySelected: Set<Long>): TripSelectionState =
            TripSelectionState(multiSelect = currentlySelected.size > 1, selectedIds = currentlySelected)
    }
}
