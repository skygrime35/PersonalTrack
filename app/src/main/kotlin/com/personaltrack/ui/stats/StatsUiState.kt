package com.personaltrack.ui.stats

import com.personaltrack.R
import com.personaltrack.core.HudMetric
import com.personaltrack.stats.ExplorationStats
import com.personaltrack.stats.Granularity
import com.personaltrack.stats.PeriodBucket
import com.personaltrack.stats.Records
import com.personaltrack.stats.SpeedRecords
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.YearMonth
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

sealed interface StatsUiState {
    data object Loading : StatsUiState

    data class Loaded(
        val granularity: Granularity,
        val periodSeries: List<PeriodBucket>,
        val records: Records,
        val hourlyProfile: DoubleArray,
        val weekdayProfile: DoubleArray,
        val exploration: ExplorationStats,
        val speedRecords: SpeedRecords,
    ) : StatsUiState
}

/** Granularities offered by the period selector — DAY is too noisy for a trend chart, so it's excluded. */
val STATS_GRANULARITIES = listOf(Granularity.WEEK, Granularity.MONTH, Granularity.YEAR)

fun granularityLabel(granularity: Granularity): String =
    when (granularity) {
        Granularity.DAY -> "Day"
        Granularity.WEEK -> "Week"
        Granularity.MONTH -> "Month"
        Granularity.YEAR -> "Year"
    }

/**
 * Long, human-readable label for one [HudMetric] — shared by the Stats "Session" card's metric
 * grid and the Customize screen's metric checkboxes, so both surfaces name a metric the same way.
 */
fun hudMetricLabelRes(metric: HudMetric): Int =
    when (metric) {
        HudMetric.DURATION -> R.string.stats_session_metric_duration
        HudMetric.DISTANCE -> R.string.stats_session_metric_distance
        HudMetric.MOVING_TIME -> R.string.stats_session_metric_moving_time
        HudMetric.AVG_SPEED -> R.string.stats_session_metric_avg_speed
        HudMetric.TOP_SPEED -> R.string.stats_session_metric_top_speed
        HudMetric.ALT_MIN -> R.string.stats_session_metric_alt_min
        HudMetric.ALT_MAX -> R.string.stats_session_metric_alt_max
        HudMetric.ASCENT -> R.string.stats_session_metric_ascent
        HudMetric.DESCENT -> R.string.stats_session_metric_descent
        HudMetric.POINTS -> R.string.stats_session_metric_points
    }

/**
 * A short label for one bucket, suited to a narrow bar-chart column ("W32", "août", "2026").
 * [weekPrefix] is the localized single-letter/short prefix for a week bucket (`R.string.stats_week_prefix`).
 */
fun shortBucketLabel(
    bucket: PeriodBucket,
    granularity: Granularity,
    locale: Locale,
    weekPrefix: String,
): String =
    when (granularity) {
        Granularity.DAY -> bucket.label.takeLast(5)
        Granularity.WEEK -> weekPrefix + bucket.label.substringAfter("-W")
        Granularity.MONTH -> YearMonth.parse(bucket.label).month.getDisplayName(TextStyle.SHORT, locale)
        Granularity.YEAR -> bucket.label
    }

/** Index of the largest value in [profile], or null when every hour/day is at zero (no data yet). */
fun peakIndex(profile: DoubleArray): Int? {
    var bestIndex: Int? = null
    var bestValue = 0.0
    for (i in profile.indices) {
        if (profile[i] > bestValue) {
            bestValue = profile[i]
            bestIndex = i
        }
    }
    return bestIndex
}

/** True when [locale]'s short time pattern uses an am/pm marker ('a'), i.e. a 12-hour clock. */
private fun uses12HourClock(locale: Locale): Boolean =
    DateTimeFormatterBuilder.getLocalizedDateTimePattern(null, FormatStyle.SHORT, IsoChronology.INSTANCE, locale).contains('a')

/** e.g. 18 -> "6 PM" (12-hour locales) / "18:00" (24-hour locales). */
fun formatHour(
    hour: Int,
    locale: Locale,
): String {
    val pattern = if (uses12HourClock(locale)) "h a" else "HH:mm"
    return LocalTime.of(hour, 0).format(DateTimeFormatter.ofPattern(pattern, locale))
}

/** Single-letter axis label for weekday index 0 (Monday) .. 6 (Sunday), localized via [TextStyle.NARROW]. */
fun weekdayLetter(
    index: Int,
    locale: Locale,
): String = DayOfWeek.of(index + 1).getDisplayName(TextStyle.NARROW, locale)

/** Full weekday name for index 0 (Monday) .. 6 (Sunday), used in the peak-day annotation. */
fun weekdayFullName(
    index: Int,
    locale: Locale,
): String = DayOfWeek.of(index + 1).getDisplayName(TextStyle.FULL, locale)

/** Novelty ratio for the current calendar month, falling back to the most recent month with data. */
fun currentMonthNoveltyRatio(exploration: ExplorationStats): Double? {
    if (exploration.monthly.isEmpty()) return null
    val currentMonth = YearMonth.now()
    val match = exploration.monthly.find { it.month == currentMonth }
    return (match ?: exploration.monthly.last()).noveltyRatio
}

/** e.g. 0.124 -> "12%"; sub-1% ground still counts, so it reads "<1%" rather than "0%". Locale-invariant (digits + '%'). */
fun formatPercent(ratio: Double): String {
    val pct = ratio * 100
    return when {
        pct <= 0.0 -> "0%"
        pct < 1.0 -> "<1%"
        else -> "${pct.toInt()}%"
    }
}
