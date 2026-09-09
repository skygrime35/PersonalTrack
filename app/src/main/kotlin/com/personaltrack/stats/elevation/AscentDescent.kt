package com.personaltrack.stats.elevation

/**
 * Cumulative gain and loss over a corrected altitude series.
 *
 * Summing every positive step of a raw altitude series is the classic way to report double the
 * real ascent: a few metres of jitter per fix, summed over a thousand fixes, is kilometres of
 * imaginary climbing. The fix is hysteresis — an anchor that only moves once the series has
 * genuinely drifted past a threshold — and the threshold has to match the noise floor of whatever
 * produced the number. Strava publishes exactly that split: about 2 m when the data is barometric,
 * about 10 m when it is GPS-derived. [BAROMETRIC_THRESHOLD_METERS] and [GPS_THRESHOLD_METERS] sit
 * on that scale, the GPS side slightly tighter than Strava's since these altitudes have already
 * been geoid-corrected, DEM-checked and smoothed by [ElevationPipeline].
 */
object AscentDescent {
    /**
     * Threshold for a barometric or DEM value. Both resolve relative change far better than GNSS:
     * a barometer detects tens of centimetres, and a DEM has no per-sample jitter at all — its
     * error is a deterministic function of position, so it repeats rather than accumulating.
     */
    const val BAROMETRIC_THRESHOLD_METERS = 2.0

    /** Threshold for a geoid-corrected GNSS altitude, whose per-fix vertical noise is metres. */
    const val GPS_THRESHOLD_METERS = 8.0

    /**
     * Gain and loss (both positive) across [altitudes], in point order, skipping nulls. [sources]
     * must be parallel to [altitudes] and decides the threshold at each step: a difference is only
     * as trustworthy as its noisier end, so the two samples being compared take the larger of their
     * thresholds.
     */
    fun compute(
        altitudes: List<Double?>,
        sources: List<ElevationSource>,
    ): Pair<Double, Double> {
        require(altitudes.size == sources.size) { "altitudes (${altitudes.size}) and sources (${sources.size}) must be parallel" }
        var ascent = 0.0
        var descent = 0.0
        var anchor: Double? = null
        var anchorSource = ElevationSource.NONE
        for (index in altitudes.indices) {
            val altitude = altitudes[index] ?: continue
            val source = sources[index]
            if (anchor == null) {
                anchor = altitude
                anchorSource = source
                continue
            }
            val threshold = maxOf(thresholdFor(anchorSource), thresholdFor(source))
            val difference = altitude - anchor
            when {
                difference > threshold -> ascent += difference
                difference < -threshold -> descent -= difference
                else -> continue
            }
            anchor = altitude
            anchorSource = source
        }
        return ascent to descent
    }

    private fun thresholdFor(source: ElevationSource): Double =
        when (source) {
            ElevationSource.BAROMETER, ElevationSource.DEM -> BAROMETRIC_THRESHOLD_METERS
            ElevationSource.GPS_MSL, ElevationSource.NONE -> GPS_THRESHOLD_METERS
        }
}
