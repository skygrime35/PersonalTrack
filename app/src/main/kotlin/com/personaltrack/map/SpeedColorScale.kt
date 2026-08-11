package com.personaltrack.map

import kotlin.math.ceil

/**
 * Pure speed-to-color ramp shared by [SpeedTrackRenderer]'s MapLibre paint expression and
 * [com.personaltrack.ui.map.GlobalMapScreen]'s on-screen legend, so the two never drift apart —
 * one source of truth for "which color means which speed" (must-have: SPEED heatmap mode).
 */
object SpeedColorScale {
    /** A color stop at a given fraction (0.0 slowest .. 1.0 fastest) of the current [Bounds]. */
    data class Stop(val fraction: Double, val colorHex: String)

    /** Green (slow) -> yellow -> orange -> red (fast); reused verbatim by the map ramp and the legend gradient. */
    val STOPS =
        listOf(
            Stop(0.0, "#22C55E"),
            Stop(0.33, "#EAB308"),
            Stop(0.66, "#F97316"),
            Stop(1.0, "#DC2626"),
        )

    /** The ramp/legend never spans less than this, so a handful of near-zero speeds don't produce an unreadably tight scale. */
    const val MIN_SPAN_KMH = 10.0

    /** "Clean" legend granularities: the upper bound is rounded up to a multiple of one of these, picked by magnitude. */
    private val CLEAN_STEPS_KMH = listOf(5.0 to 25.0, 10.0 to 50.0, 20.0 to 100.0, 50.0 to Double.MAX_VALUE)

    /** Ramp/legend bounds in m/s. Always starts at 0 — only the upper bound is adaptive. */
    data class Bounds(val minMps: Double, val maxMps: Double)

    /**
     * Adaptive upper bound: the 95th percentile of [speedsMps] (so a single GPS spike never
     * flattens the whole ramp), rounded up to a clean km/h multiple (5/10/20/50, chosen by
     * magnitude so the legend never shows an odd number like "37 km/h"), with a [MIN_SPAN_KMH]
     * floor. Falls back to [MIN_SPAN_KMH] when [speedsMps] is empty.
     */
    fun bounds(speedsMps: List<Double>): Bounds {
        if (speedsMps.isEmpty()) return Bounds(0.0, kmhToMps(MIN_SPAN_KMH))
        val p95Kmh = mpsToKmh(percentile95(speedsMps))
        val roundedKmh = maxOf(roundUpToCleanMultiple(p95Kmh), MIN_SPAN_KMH)
        return Bounds(0.0, kmhToMps(roundedKmh))
    }

    private fun percentile95(values: List<Double>): Double {
        val sorted = values.sorted()
        val index = (ceil(0.95 * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    private fun roundUpToCleanMultiple(valueKmh: Double): Double {
        if (valueKmh <= 0.0) return 0.0
        val step = CLEAN_STEPS_KMH.first { (_, ceiling) -> valueKmh <= ceiling }.first
        return ceil(valueKmh / step) * step
    }

    private fun mpsToKmh(mps: Double): Double = mps * 3.6

    private fun kmhToMps(kmh: Double): Double = kmh / 3.6
}
