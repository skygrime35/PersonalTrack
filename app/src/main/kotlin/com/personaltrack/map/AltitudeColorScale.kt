package com.personaltrack.map

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Pure altitude-to-color ramp shared by [TerrainGeoJson]'s emitted `altScale` foreign member and
 * the terrain3d WebView legend, so the two never drift apart — one source of truth for "which
 * color means which altitude" (blue = low, red = high). Mirrors [SpeedColorScale]'s shape.
 */
object AltitudeColorScale {
    /** A color stop at a given fraction (0.0 lowest .. 1.0 highest) of the current [Bounds]. */
    data class Stop(val fraction: Double, val colorHex: String)

    /** Blue (low) -> green -> yellow -> orange -> red (high); reused by the map ramp and the legend gradient. */
    val STOPS =
        listOf(
            Stop(0.0, "#3B82F6"),
            Stop(0.25, "#22C55E"),
            Stop(0.5, "#EAB308"),
            Stop(0.75, "#F97316"),
            Stop(1.0, "#DC2626"),
        )

    /** Below this span (meters), coloration is disabled entirely — a near-flat track has nothing meaningful to ramp. */
    const val MIN_SPAN_METERS = 10.0

    /** Ramp/legend bounds in meters. */
    data class Bounds(val minM: Double, val maxM: Double)

    /**
     * Robust bounds over [altitudes]: the 5th/95th percentiles (so isolated GPS altitude spikes
     * never flatten or blow out the whole ramp), rounded outward to the nearest 10 m. Returns
     * null when there is not enough data (< 2 values) or the resulting span is too small to be
     * worth coloring — callers must fall back to the legacy, uncolored output in that case.
     */
    fun bounds(altitudes: List<Double>): Bounds? {
        if (altitudes.size < 2) return null
        val sorted = altitudes.sorted()
        val lo = percentile(sorted, 0.05)
        val hi = percentile(sorted, 0.95)
        if (hi - lo < MIN_SPAN_METERS) return null
        return Bounds(floor(lo / 10.0) * 10.0, ceil(hi / 10.0) * 10.0)
    }

    private fun percentile(
        sorted: List<Double>,
        fraction: Double,
    ): Double {
        val index = (ceil(fraction * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)
        return sorted[index]
    }
}
