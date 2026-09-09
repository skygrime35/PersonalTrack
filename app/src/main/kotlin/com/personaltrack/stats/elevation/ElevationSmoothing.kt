package com.personaltrack.stats.elevation

/**
 * The final noise pass of [ElevationPipeline], kept apart so the pipeline itself stays a readable
 * sequence of decisions.
 *
 * Smoothing is the gpxpy `calculate_uphill_downhill` primitive — a 3-point weighted moving average
 * (0.3 / 0.4 / 0.3) applied before any differencing — with one addition: each contribution is
 * scaled by how well the fix knew its own altitude, so a neighbour reporting a 40 m vertical
 * accuracy under canopy barely moves the result while a clean 5 m fix does. With equal (or
 * missing) accuracies the weights collapse back to exactly 0.3 / 0.4 / 0.3.
 *
 * It is applied *only* where the value came from GPS. A DEM sample is already a smooth function of
 * position and a barometric altitude is already exponentially smoothed; averaging either one again
 * would flatten real terrain, and mixing a GPS neighbour into a DEM point would reintroduce the
 * noise the DEM was chosen to avoid.
 */
object ElevationSmoothing {
    /** gpxpy's centre weight. */
    const val CENTER_WEIGHT = 0.4

    /** gpxpy's weight for each neighbour. */
    const val NEIGHBOUR_WEIGHT = 0.3

    /**
     * Vertical accuracy a fix is assumed to have when it does not report one. `Location`'s field
     * exists from API 26 but not every provider populates it; 15 m matches typical smartphone GNSS
     * vertical error and is deliberately pessimistic, so an unknown-quality fix never outweighs a
     * measured one.
     */
    const val ASSUMED_VERTICAL_ACCURACY_METERS = 15.0

    /** Accuracy at which a fix carries half the weight of a perfect one; see [verticalAccuracyWeight]. */
    const val REFERENCE_VERTICAL_ACCURACY_METERS = 10.0

    /**
     * Replaces every GPS-sourced altitude that has GPS-sourced neighbours on both sides with the
     * accuracy-weighted 3-point average of the three. Endpoints of a GPS run, and every DEM or
     * barometric point, are left exactly as they were. Reads from a snapshot, so smoothing does not
     * feed on its own output.
     */
    fun smoothGpsRuns(
        altitudes: MutableList<Double?>,
        sources: List<ElevationSource>,
        samples: List<ElevationSample>,
    ) {
        val original = altitudes.toList()
        for (index in 1 until original.size - 1) {
            val previous = smoothableAltitude(index - 1, original, sources) ?: continue
            val current = smoothableAltitude(index, original, sources) ?: continue
            val next = smoothableAltitude(index + 1, original, sources) ?: continue
            val previousWeight = NEIGHBOUR_WEIGHT * verticalAccuracyWeight(samples[index - 1].verticalAccuracyMeters)
            val currentWeight = CENTER_WEIGHT * verticalAccuracyWeight(samples[index].verticalAccuracyMeters)
            val nextWeight = NEIGHBOUR_WEIGHT * verticalAccuracyWeight(samples[index + 1].verticalAccuracyMeters)
            val total = previousWeight + currentWeight + nextWeight
            altitudes[index] = (previous * previousWeight + current * currentWeight + next * nextWeight) / total
        }
    }

    /**
     * Inverse-variance weight of a fix whose altitude is known to [verticalAccuracyMeters]
     * (a 68 % confidence radius, so the variance is its square). Normalized to 1 for a perfect fix
     * and 0.5 at [REFERENCE_VERTICAL_ACCURACY_METERS]; never zero, so a bad fix is discounted but
     * never silently discarded.
     */
    fun verticalAccuracyWeight(verticalAccuracyMeters: Float?): Double {
        val accuracy =
            verticalAccuracyMeters
                ?.toDouble()
                ?.takeIf { it.isFinite() && it > 0.0 }
                ?: ASSUMED_VERTICAL_ACCURACY_METERS
        val ratio = accuracy / REFERENCE_VERTICAL_ACCURACY_METERS
        return 1.0 / (1.0 + ratio * ratio)
    }

    private fun smoothableAltitude(
        index: Int,
        altitudes: List<Double?>,
        sources: List<ElevationSource>,
    ): Double? = if (sources[index] == ElevationSource.GPS_MSL) altitudes[index] else null
}
