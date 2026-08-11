package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity

/**
 * Pure, stateful pipeline turning raw GPS fixes into stored points. Beyond the base accuracy/segment
 * logic it applies three trace-fidelity refinements, in order:
 *  - **warm-up gate**: the very first fix of a trip (before any point has been accepted) must clear
 *    [WARMUP_MAX_ACCURACY_METERS], since the first fixes after a cold GPS start are typically
 *    cell/wifi-derived. Bounded by [WARMUP_WINDOW_MILLIS] measured from the first fix ever seen, so a
 *    slow lock never leaves the trace with a long hole at the start — past the window whatever is
 *    available is accepted (still capped by the absolute [MAX_ACCURACY_METERS] ceiling).
 *  - **implausible-jump rejection**: once a previous point exists, a fix implying a physically
 *    impossible speed from it (> [MAX_IMPLIED_SPEED_MPS]) is dropped rather than stored. A short
 *    streak of mutually consistent rejected fixes still recovers (accepts) instead of rejecting
 *    forever — see [recoversFromOutlierStreak] — so a genuine relocation (e.g. GPS reacquisition
 *    after a tunnel) is not permanently stuck against a stale reference point.
 *  - **dynamic accuracy cap**: for fixes that pass the jump check, the allowed accuracy tightens
 *    below the hard ceiling depending on how fast the device is apparently moving — stationary fixes
 *    get the strictest cap since they would otherwise smear the trace with jitter the auto-pause
 *    anchor has not caught yet (it only kicks in after [AutoPauseDetector.DEFAULT_PAUSE_AFTER_MILLIS]).
 *    The GPS chip's own (Doppler-derived) [RawFix.speedMps] is preferred over the position-implied
 *    speed when available, since differencing two still-noisy positions is exactly the least reliable
 *    signal at low speed — using it to gate accuracy would be circular.
 *
 * None of these rejections mutate [lastPoint] / [currentSegment]: a rejected fix is invisible to the
 * segment/distance state machine, so it can never fabricate a spurious segment break.
 *
 * [ProcessedPoint.segment] increments across GPS gaps/pauses (delta between *stored* points over
 * `3 * intervalMillis`), and keeps running totals. Distance accumulates across every consecutive
 * stored pair (segment gaps included); moving time only accumulates within the same segment, since
 * a segment break is exactly where "hors pauses" time must not be counted.
 */
class TrackPointProcessor {
    private var lastPoint: StoredFix? = null
    private var currentSegment: Int = 0
    private var totalDistanceMeters: Double = 0.0
    private var totalMovingTimeMillis: Long = 0L

    private var warmupStartTs: Long? = null
    private var pendingOutlier: StoredFix? = null
    private var outlierStreak: Int = 0

    /** Rebuilds internal state from points already persisted for the trip (service restart mid-trip). */
    fun seed(points: List<TrackPointEntity>) {
        lastPoint = points.lastOrNull()?.let { StoredFix(it.lat, it.lon, it.ts) }
        currentSegment = points.lastOrNull()?.segment ?: 0
        totalDistanceMeters = Geo.pathLengthMeters(points.map { it.lat to it.lon })
        totalMovingTimeMillis =
            points.zipWithNext().sumOf { (a, b) -> if (a.segment == b.segment) (b.ts - a.ts) else 0L }
    }

    /** Returns the processed point to store, or null when the fix is rejected. */
    fun process(
        fix: RawFix,
        intervalMillis: Long,
    ): ProcessedPoint? {
        // Absolute ceiling: never store a fix worse than this, in any state.
        if (fix.accuracyMeters != null && fix.accuracyMeters > MAX_ACCURACY_METERS) return null

        val previous = lastPoint
        if (previous == null) {
            if (!passesWarmupGate(fix)) return null
        } else {
            val gapMillis = fix.ts - previous.ts
            val distance = Geo.haversineMeters(previous.lat, previous.lon, fix.lat, fix.lon)
            val impliedSpeedMps = impliedSpeedMps(distance, gapMillis)

            if (impliedSpeedMps > MAX_IMPLIED_SPEED_MPS) {
                if (!recoversFromOutlierStreak(fix)) return null
            } else {
                pendingOutlier = null
                outlierStreak = 0
                val referenceSpeedMps = fix.speedMps?.toDouble() ?: impliedSpeedMps
                val accuracyCap =
                    if (referenceSpeedMps < STATIONARY_SPEED_THRESHOLD_MPS) {
                        STATIONARY_MAX_ACCURACY_METERS
                    } else {
                        MOVING_MAX_ACCURACY_METERS
                    }
                if (fix.accuracyMeters != null && fix.accuracyMeters > accuracyCap) return null
            }

            val isNewSegment = gapMillis > intervalMillis * SEGMENT_GAP_MULTIPLIER
            if (isNewSegment) {
                currentSegment++
            } else {
                totalMovingTimeMillis += gapMillis
            }
            totalDistanceMeters += distance
        }

        val segment = currentSegment
        lastPoint = StoredFix(fix.lat, fix.lon, fix.ts)
        return ProcessedPoint(
            lat = fix.lat,
            lon = fix.lon,
            ts = fix.ts,
            altitude = fix.altitude,
            accuracyMeters = fix.accuracyMeters,
            speedMps = fix.speedMps,
            segment = segment,
            cumulativeDistanceMeters = totalDistanceMeters,
            cumulativeMovingTimeMillis = totalMovingTimeMillis,
        )
    }

    private fun passesWarmupGate(fix: RawFix): Boolean {
        val accuracy = fix.accuracyMeters
        val startTs = warmupStartTs ?: fix.ts.also { warmupStartTs = it }
        val withinWindow = fix.ts - startTs < WARMUP_WINDOW_MILLIS
        return !(withinWindow && accuracy != null && accuracy > WARMUP_MAX_ACCURACY_METERS)
    }

    /**
     * Tracks a small sliding window of a single anchor fix: consecutive implausible fixes consistent
     * with each other (i.e. describing the same real position, not independent noise) accumulate a
     * streak; once [OUTLIER_RECOVERY_STREAK] is reached the *current* fix is accepted against the
     * frozen [lastPoint], so a genuine large jump does not get rejected forever.
     */
    private fun recoversFromOutlierStreak(fix: RawFix): Boolean {
        val anchor = pendingOutlier
        val speedFromAnchor = anchor?.let { impliedSpeedMps(Geo.haversineMeters(it.lat, it.lon, fix.lat, fix.lon), fix.ts - it.ts) }
        val consistentWithAnchor = speedFromAnchor != null && speedFromAnchor <= MAX_IMPLIED_SPEED_MPS
        outlierStreak = if (consistentWithAnchor) outlierStreak + 1 else 1
        pendingOutlier = StoredFix(fix.lat, fix.lon, fix.ts)
        if (outlierStreak >= OUTLIER_RECOVERY_STREAK) {
            pendingOutlier = null
            outlierStreak = 0
            return true
        }
        return false
    }

    /** Zero/negative elapsed time with real displacement reads as an instant teleport (rejected). */
    private fun impliedSpeedMps(
        distanceMeters: Double,
        gapMillis: Long,
    ): Double {
        if (gapMillis <= 0) return if (distanceMeters > 0.0) Double.MAX_VALUE else 0.0
        return distanceMeters / (gapMillis / 1000.0)
    }

    private data class StoredFix(val lat: Double, val lon: Double, val ts: Long)

    data class RawFix(
        val lat: Double,
        val lon: Double,
        val ts: Long,
        val accuracyMeters: Float? = null,
        val altitude: Double? = null,
        val speedMps: Float? = null,
    )

    data class ProcessedPoint(
        val lat: Double,
        val lon: Double,
        val ts: Long,
        val altitude: Double?,
        val accuracyMeters: Float?,
        val speedMps: Float?,
        val segment: Int,
        val cumulativeDistanceMeters: Double,
        val cumulativeMovingTimeMillis: Long,
    )

    companion object {
        /** Hard ceiling: never store a fix worse than this, in any state. */
        const val MAX_ACCURACY_METERS = 50f

        /** Fine-grained cap once a reference point exists and the fix is not an implausible jump. */
        const val MOVING_MAX_ACCURACY_METERS = 35f
        const val STATIONARY_MAX_ACCURACY_METERS = 20f
        const val STATIONARY_SPEED_THRESHOLD_MPS = 0.5

        /** First-ever fix of a trip: stricter cap, bounded by [WARMUP_WINDOW_MILLIS] so it never blanks the trace. */
        const val WARMUP_MAX_ACCURACY_METERS = 25f
        const val WARMUP_WINDOW_MILLIS = 30_000L

        /** ~252 km/h: generous enough for any mode of transport a personal tracker realistically sees. */
        const val MAX_IMPLIED_SPEED_MPS = 70.0
        const val OUTLIER_RECOVERY_STREAK = 2

        const val SEGMENT_GAP_MULTIPLIER = 3
    }
}
