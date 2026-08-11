package com.personaltrack.recording

import com.personaltrack.core.Geo

/**
 * Pure, stateful auto-pause detector: fed one GPS fix at a time, decides whether the user is
 * stationary (drift below [driftThresholdMeters] for at least [pauseAfterMillis]). Movement past
 * the threshold resets the anchor and resumes immediately, matching the "resume on movement" spec.
 */
class AutoPauseDetector(
    private val driftThresholdMeters: Double = DEFAULT_DRIFT_THRESHOLD_METERS,
    private val pauseAfterMillis: Long = DEFAULT_PAUSE_AFTER_MILLIS,
) {
    private var anchorLat: Double? = null
    private var anchorLon: Double? = null
    private var anchorTs: Long = 0L

    var isPaused: Boolean = false
        private set

    /** Feeds one fix and returns the updated paused state. */
    fun onFix(
        lat: Double,
        lon: Double,
        ts: Long,
    ): Boolean {
        val lastLat = anchorLat
        val lastLon = anchorLon
        if (lastLat == null || lastLon == null) {
            anchor(lat, lon, ts)
            isPaused = false
            return isPaused
        }

        val drift = Geo.haversineMeters(lastLat, lastLon, lat, lon)
        if (drift > driftThresholdMeters) {
            anchor(lat, lon, ts)
            isPaused = false
        } else if (ts - anchorTs >= pauseAfterMillis) {
            isPaused = true
        }
        return isPaused
    }

    fun reset() {
        anchorLat = null
        anchorLon = null
        anchorTs = 0L
        isPaused = false
    }

    private fun anchor(
        lat: Double,
        lon: Double,
        ts: Long,
    ) {
        anchorLat = lat
        anchorLon = lon
        anchorTs = ts
    }

    companion object {
        const val DEFAULT_DRIFT_THRESHOLD_METERS = 15.0
        const val DEFAULT_PAUSE_AFTER_MILLIS = 120_000L
    }
}
