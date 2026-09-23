package com.personaltrack.recording.baseline

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity

/**
 * Test fixture: 0.20.0's (= production 0.18.0's) `TrackPointProcessor`, logic unchanged, KDoc
 * stripped (`git show v0.20.0:app/src/main/kotlin/com/personaltrack/recording/TrackPointProcessor.kt`
 * has it). The baseline `PipelineEvaluationTest` and `Recording018DefectsTest` replay
 * against: accuracy ceiling and dynamic caps (ultra set 30/25/15 m), warm-up cap, implied-speed
 * rejection with outlier-streak recovery, anchored minimum-displacement gate, segment break on a gap
 * between *considered* fixes, raw fix-to-fix distance.
 */
internal class Baseline020Processor(var ultra: Boolean = false) {
    private var lastPoint: StoredFix? = null
    private var currentSegment = 0
    private var totalDistanceMeters = 0.0
    private var totalMovingTimeMillis = 0L
    private var warmupStartTs: Long? = null
    private var pendingOutlier: StoredFix? = null
    private var outlierStreak = 0
    private var lastConsideredTs: Long? = null

    val maxAccuracyMeters: Float get() = if (ultra) 30f else 50f
    private val movingMaxAccuracyMeters: Float get() = if (ultra) 25f else 35f
    private val stationaryMaxAccuracyMeters: Float get() = if (ultra) 15f else 20f

    val activeSegment: Int get() = currentSegment
    val currentDistanceMeters: Double get() = totalDistanceMeters

    fun seed(points: List<TrackPointEntity>) {
        lastPoint = points.lastOrNull()?.let { StoredFix(it.lat, it.lon, it.ts) }
        currentSegment = points.lastOrNull()?.segment ?: 0
        totalDistanceMeters =
            points.zipWithNext().sumOf { (a, b) ->
                if (a.segment == b.segment) Geo.plausibleDistanceMeters(a.lat, a.lon, a.ts, b.lat, b.lon, b.ts) else 0.0
            }
        totalMovingTimeMillis = points.zipWithNext().sumOf { (a, b) -> if (a.segment == b.segment) (b.ts - a.ts) else 0L }
        lastConsideredTs = points.lastOrNull()?.ts
    }

    /** Returns the segment of the stored point, or null when the fix is rejected. */
    fun process(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracy: Float?,
        speed: Float?,
        intervalMillis: Long,
    ): Int? {
        if (accuracy != null && accuracy > maxAccuracyMeters) return null
        val previous = lastPoint
        if (previous == null) {
            val startTs = warmupStartTs ?: ts.also { warmupStartTs = it }
            if (ts - startTs < WARMUP_WINDOW_MILLIS && accuracy != null && accuracy > WARMUP_MAX_ACCURACY_METERS) return null
        } else {
            val gapMillis = ts - previous.ts
            val distance = Geo.haversineMeters(previous.lat, previous.lon, lat, lon)
            val impliedSpeed = impliedSpeedMps(distance, gapMillis)
            if (impliedSpeed > Geo.MAX_PLAUSIBLE_SPEED_MPS) {
                if (!recovers(lat, lon, ts)) return null
            } else {
                pendingOutlier = null
                outlierStreak = 0
                val reference = speed?.toDouble() ?: impliedSpeed
                val cap = if (reference < STATIONARY_SPEED_THRESHOLD_MPS) stationaryMaxAccuracyMeters else movingMaxAccuracyMeters
                if (accuracy != null && accuracy > cap) return null
            }
            val gapSinceConsidered = ts - (lastConsideredTs ?: previous.ts)
            lastConsideredTs = ts
            if (distance < maxOf(MIN_STORE_DISPLACEMENT_METERS, 0.7 * (accuracy ?: 0f))) return null
            if (gapSinceConsidered > intervalMillis * 3) {
                currentSegment++
            } else {
                totalMovingTimeMillis += gapMillis
                totalDistanceMeters += distance
            }
        }
        lastPoint = StoredFix(lat, lon, ts)
        return currentSegment
    }

    private fun recovers(
        lat: Double,
        lon: Double,
        ts: Long,
    ): Boolean {
        val anchor = pendingOutlier
        val speedFromAnchor = anchor?.let { impliedSpeedMps(Geo.haversineMeters(it.lat, it.lon, lat, lon), ts - it.ts) }
        outlierStreak = if (speedFromAnchor != null && speedFromAnchor <= Geo.MAX_PLAUSIBLE_SPEED_MPS) outlierStreak + 1 else 1
        pendingOutlier = StoredFix(lat, lon, ts)
        if (outlierStreak >= 2) {
            pendingOutlier = null
            outlierStreak = 0
            return true
        }
        return false
    }

    private fun impliedSpeedMps(
        distanceMeters: Double,
        gapMillis: Long,
    ): Double {
        if (gapMillis <= 0) return if (distanceMeters > 0.0) Double.MAX_VALUE else 0.0
        return distanceMeters / (gapMillis / 1000.0)
    }

    private data class StoredFix(val lat: Double, val lon: Double, val ts: Long)

    private companion object {
        const val STATIONARY_SPEED_THRESHOLD_MPS = 0.5
        const val WARMUP_MAX_ACCURACY_METERS = 25f
        const val WARMUP_WINDOW_MILLIS = 30_000L
        const val MIN_STORE_DISPLACEMENT_METERS = 6.0
    }
}
