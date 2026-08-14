package com.personaltrack.map

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Pure altitude-to-color ramp shared by the ALTITUDE heatmap mode's MapLibre paint expression and
 * its on-screen legend, so the two never drift apart — one source of truth for "which color means
 * which altitude" (blue = low, red = high). Mirrors [SpeedColorScale]'s shape.
 *
 * Android's reported altitude is ellipsoidal (WGS84), not orthometric/mean-sea-level — it can be
 * off from "true" elevation by roughly 40-50 m across Europe depending on the local geoid
 * undulation, with no network correction available on-device (guardrail: no calls beyond map/DEM
 * tiles). [bounds] is deliberately relative — it colors a track by its own altitude spread, not
 * against an absolute reference — so this drift never affects the coloring, only the raw meter
 * values shown alongside it, which stay approximate.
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

    /** The ramp never spans less than this: a near-flat track still gets a symmetric, readable spread. */
    const val MIN_SPAN_METERS = 10.0

    /**
     * "Clean" rounding granularities: the min/max are rounded outward to a multiple of one of
     * these, picked by the span's own magnitude (mirrors [SpeedColorScale.CLEAN_STEPS_KMH]) — a
     * short flattish trail gets fine 10 m bands, a mountain trek gets coarse 500 m bands, so the
     * ramp (baked once into a MapLibre layer, not re-evaluated per frame) stays legible either way.
     */
    private val CLEAN_STEPS_METERS = listOf(10.0 to 100.0, 50.0 to 500.0, 100.0 to 2_000.0, 500.0 to Double.MAX_VALUE)

    /** Ramp/legend bounds in meters. Signed: altitudes below sea level (or below the ellipsoid) are valid. */
    data class Bounds(val minM: Double, val maxM: Double)

    /**
     * Robust bounds over [altitudes]: the 5th/95th percentiles (so isolated GPS altitude spikes
     * never flatten or blow out the whole ramp), rounded outward — floor for the min, ceil for the
     * max — to a step chosen by [CLEAN_STEPS_METERS]. When the raw span is under [MIN_SPAN_METERS]
     * (a flat walk, or a single-point track), it is first widened symmetrically around the median
     * so a plausible span is always available to round and color. Returns null only when
     * [altitudes] is empty — there is nothing to build a ramp from.
     */
    fun bounds(altitudes: List<Double>): Bounds? {
        if (altitudes.isEmpty()) return null
        val sorted = altitudes.sorted()
        var lo = percentile(sorted, 0.05)
        var hi = percentile(sorted, 0.95)
        if (hi - lo < MIN_SPAN_METERS) {
            val median = percentile(sorted, 0.5)
            lo = median - MIN_SPAN_METERS / 2.0
            hi = median + MIN_SPAN_METERS / 2.0
        }
        val step = cleanStep(hi - lo)
        return Bounds(floor(lo / step) * step, ceil(hi / step) * step)
    }

    private fun cleanStep(spanMeters: Double): Double = CLEAN_STEPS_METERS.first { (_, ceiling) -> spanMeters <= ceiling }.first

    private fun percentile(
        sorted: List<Double>,
        fraction: Double,
    ): Double {
        val index = (ceil(fraction * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)
        return sorted[index]
    }
}
