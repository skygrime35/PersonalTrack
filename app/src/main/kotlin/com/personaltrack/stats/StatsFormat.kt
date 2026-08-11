package com.personaltrack.stats

import java.util.Locale
import kotlin.math.roundToLong

// Small pure formatting helpers shared by the stats UI (records, charts, tooltips).

/** e.g. 12_400.0 -> "12.4 km", 850.0 -> "850 m". */
fun formatDistance(meters: Double): String =
    if (meters < 1000.0) {
        "${meters.roundToLong()} m"
    } else {
        String.format(Locale.ROOT, "%.1f km", meters / 1000.0)
    }

/** e.g. 7_500_000L -> "2h 05", 300_000L -> "5 min". */
fun formatDuration(millis: Long): String {
    val totalMinutes = millis / 60_000L
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) {
        String.format(Locale.ROOT, "%dh %02d", hours, minutes)
    } else {
        "$minutes min"
    }
}

/** Meters/second -> "x.x km/h". */
fun formatSpeed(metersPerSecond: Double): String = String.format(Locale.ROOT, "%.1f km/h", metersPerSecond * 3.6)
