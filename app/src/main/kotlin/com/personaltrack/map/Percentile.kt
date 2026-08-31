package com.personaltrack.map

import kotlin.math.ceil

/**
 * Nearest-rank percentile over a pre-sorted [sorted] list: shared by [AltitudeColorScale.bounds]
 * (5th/95th, symmetric) and [SpeedColorScale.bounds] (95th only), so the two color ramps use the
 * same definition of "percentile" for their robust bounds.
 */
internal fun percentile(
    sorted: List<Double>,
    fraction: Double,
): Double {
    val index = (ceil(fraction * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)
    return sorted[index]
}
