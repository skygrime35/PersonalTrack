package com.personaltrack.recording.baseline

import com.personaltrack.core.Geo

/**
 * Test fixture: 0.20.0's `AutoPauseDetector`, logic unchanged, KDoc stripped, including the
 * stationary escape hatch 0.21 removed. Constants are the production defaults (15 m drift radius,
 * 120 s pause delay, 1.5 x accuracy, Doppler 0.5 / 1.0 m/s, windows of 5, band x2, streaks of 2).
 */
internal class Baseline020AutoPause {
    private var anchorLat: Double? = null
    private var anchorLon: Double? = null
    private var anchorTs = 0L
    private var isCandidateStationary = false
    private var highSpeedStreak = 0
    private var driftStreak = 0
    private val recentSpeeds = ArrayDeque<Double>()

    var isPaused = false
        private set

    val anchorTimestampMillis: Long get() = anchorTs

    fun onFix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracy: Float?,
        speed: Float?,
    ): Boolean {
        if (speed != null) {
            recentSpeeds.addLast(speed.toDouble())
            if (recentSpeeds.size > 5) recentSpeeds.removeFirst()
        }
        val lastLat = anchorLat
        val lastLon = anchorLon
        if (lastLat == null || lastLon == null) {
            confirmResume(lat, lon, ts)
            return isPaused
        }
        val drift = Geo.haversineMeters(lastLat, lastLon, lat, lon)
        val threshold = maxOf(15.0, 1.5 * (accuracy?.toDouble() ?: 0.0))
        val median = median()
        val stationaryByDoppler = median != null && median < 0.5
        val obvious = drift >= 2.0 * threshold && !stationaryByDoppler
        val ambiguous = drift > threshold && drift < 2.0 * threshold && !stationaryByDoppler
        driftStreak = if (ambiguous) driftStreak + 1 else 0
        highSpeedStreak = if (speed != null && speed > 1.0) highSpeedStreak + 1 else 0
        if (obvious || driftStreak >= 2 || highSpeedStreak >= 2) {
            confirmResume(lat, lon, ts)
        } else {
            isCandidateStationary = true
            if (ts - anchorTs >= 120_000L) isPaused = true
        }
        return isPaused
    }

    fun isWithinStationaryEscapeHatch(
        lat: Double,
        lon: Double,
        accuracy: Float?,
    ): Boolean {
        if (!isCandidateStationary) return false
        val la = anchorLat ?: return false
        val lo = anchorLon ?: return false
        return Geo.haversineMeters(la, lo, lat, lon) <= 2.0 * maxOf(15.0, 1.5 * (accuracy?.toDouble() ?: 0.0))
    }

    fun forceAnchor(
        lat: Double,
        lon: Double,
        ts: Long,
    ) = confirmResume(lat, lon, ts)

    private fun confirmResume(
        lat: Double,
        lon: Double,
        ts: Long,
    ) {
        anchorLat = lat
        anchorLon = lon
        anchorTs = ts
        isCandidateStationary = false
        highSpeedStreak = 0
        driftStreak = 0
        isPaused = false
    }

    private fun median(): Double? {
        if (recentSpeeds.isEmpty()) return null
        val sorted = recentSpeeds.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }
}
