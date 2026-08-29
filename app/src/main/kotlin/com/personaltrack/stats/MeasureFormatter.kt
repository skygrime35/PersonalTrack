package com.personaltrack.stats

import com.personaltrack.core.UnitSystem
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val METERS_PER_FOOT = 0.3048
private const val METERS_PER_MILE = 1609.344
private const val METERS_PER_SECOND_PER_MPH = 0.44704

/**
 * Pure, locale- and unit-aware replacement for the former `stats/StatsFormat.kt` and
 * `recording/RecordingFormat.kt` (both removed once every call site migrated here). No
 * Android import: instantiate with a [Locale] read from [com.personaltrack.data.settings.AppLocale]
 * or `LocalConfiguration` — never `Locale.getDefault()` — and a [UnitSystem] from
 * `SettingsRepository.unitSystem`. Unit abbreviations ("km", "mi", "km/h", "mph", "m", "ft") are
 * identical across the app's four languages, so they're literals here rather than string
 * resources; only the decimal separator follows [locale].
 */
class MeasureFormatter(val locale: Locale, val units: UnitSystem) {
    /** e.g. 12_400.0 -> "12.4 km" (METRIC) / "7.7 mi" (IMPERIAL); 850.0 -> "850 m" / "2789 ft". */
    fun distance(meters: Double): String =
        when (units) {
            UnitSystem.METRIC ->
                if (meters < 1000.0) {
                    "${meters.roundToLong()} m"
                } else {
                    String.format(locale, "%.1f km", meters / 1000.0)
                }
            UnitSystem.IMPERIAL ->
                if (meters < METERS_PER_MILE) {
                    "${(meters / METERS_PER_FOOT).roundToLong()} ft"
                } else {
                    String.format(locale, "%.1f mi", meters / METERS_PER_MILE)
                }
        }

    /** Two-decimal distance for tight spaces (notification, tile subtitle): "2.35 km" / "500 m". */
    fun distancePrecise(meters: Double): String =
        when (units) {
            UnitSystem.METRIC ->
                if (meters >= 1000.0) {
                    String.format(locale, "%.2f km", meters / 1000.0)
                } else {
                    "${meters.toInt()} m"
                }
            UnitSystem.IMPERIAL ->
                if (meters >= METERS_PER_MILE) {
                    String.format(locale, "%.2f mi", meters / METERS_PER_MILE)
                } else {
                    "${(meters / METERS_PER_FOOT).toInt()} ft"
                }
        }

    /** Meters/second -> "x.x km/h" / "x.x mph". */
    fun speed(metersPerSecond: Double): String =
        when (units) {
            UnitSystem.METRIC -> String.format(locale, "%.1f km/h", metersPerSecond * 3.6)
            UnitSystem.IMPERIAL -> String.format(locale, "%.1f mph", metersPerSecond / METERS_PER_SECOND_PER_MPH)
        }

    /** Whole-number speed with no unit suffix, for cramped chart/legend labels — see [speedUnit]. */
    fun compactSpeed(metersPerSecond: Double): String =
        when (units) {
            UnitSystem.METRIC -> (metersPerSecond * 3.6).roundToInt().toString()
            UnitSystem.IMPERIAL -> (metersPerSecond / METERS_PER_SECOND_PER_MPH).roundToInt().toString()
        }

    /** "km/h" or "mph" — identical across locales, so shown once rather than repeated per label. */
    fun speedUnit(): String =
        when (units) {
            UnitSystem.METRIC -> "km/h"
            UnitSystem.IMPERIAL -> "mph"
        }

    /** Whole-meter/foot elevation: "400 m" / "1312 ft". */
    fun elevation(meters: Double): String =
        when (units) {
            UnitSystem.METRIC -> "${meters.roundToLong()} m"
            UnitSystem.IMPERIAL -> "${(meters / METERS_PER_FOOT).roundToLong()} ft"
        }

    /** Whole-number elevation with no unit suffix, for cramped chart/legend labels — see [elevationUnit]. */
    fun compactElevation(meters: Double): String =
        when (units) {
            UnitSystem.METRIC -> meters.roundToInt().toString()
            UnitSystem.IMPERIAL -> (meters / METERS_PER_FOOT).roundToInt().toString()
        }

    /** "m" or "ft" — identical across locales, so shown once rather than repeated per label. */
    fun elevationUnit(): String =
        when (units) {
            UnitSystem.METRIC -> "m"
            UnitSystem.IMPERIAL -> "ft"
        }

    /** e.g. 7_500_000L -> "2h 05", 300_000L -> "5 min". Unit-independent (duration, not distance). */
    fun duration(millis: Long): String {
        val totalMinutes = millis / 60_000L
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (hours > 0) {
            String.format(locale, "%dh %02d", hours, minutes)
        } else {
            "$minutes min"
        }
    }

    /** Compact elapsed time for the recording notification/tile: "1:23:07" / "5:09". */
    fun elapsed(millis: Long): String {
        val totalSeconds = (millis / 1000).coerceAtLeast(0)
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(locale, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(locale, "%d:%02d", minutes, seconds)
        }
    }

    companion object {
        /** Non-Compose call sites (previews, tests) that don't need a live locale/unit binding. */
        val DEFAULT = MeasureFormatter(Locale.ROOT, UnitSystem.METRIC)
    }
}
