package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.abs

/**
 * Coarse network fixes amid a GNSS drive. At a sparse cadence the fused provider interleaves network fixes without a speed
 * reading, often at exactly 100 m of accuracy, with GNSS fixes reading 6-9 m and a moving Doppler (owner's 2026-11-09 drive
 * at 12 s: 96 such fixes stored). Weighted by their own 100 m, they still bend the line: 12 s between fixes lets a car's
 * motion model wander 200 m, so the smoother drew them 37-41 m from their raw position, 118-146 m off the line their
 * neighbours draw, and one drew a 169 m needle.
 *
 * A **coarse fix** reads no speed, its accuracy is at least [ACCURACY_FACTOR] times that of the nearest fix with a speed
 * reading on each side (fixes without one in between are passed over, up to [MAX_MILLIS] away, in its segment, across
 * run cuts: at 12 s a delivery gap over [SmoothingModel.MAX_GAP_MILLIS] often cuts the run right beside it, and a run's
 * last fix is drawn where it lies), and both those neighbours read moving (at least
 * [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS]). Inside a run its position gets the teleport weight,
 * [SmoothingModel.MIN_WEIGHT], for every pass ([apply]: the weight starts there and its nominal variance is divided by it,
 * so the reweighting, which normalises residuals by the nominal sigma, cannot restore it); in a run too short to smooth
 * it is drawn on its neighbours' line ([IsolatedFixes]). Without a moving GNSS fix on both sides
 * (indoors, a network-only stretch, a stop) the rule never applies, and storage, the raw view and the GPX export keep the
 * fix where it was reported.
 */
internal object CoarseFixes {
    const val ACCURACY_FACTOR = 5.0
    const val MAX_MILLIS = 60_000L

    /** Demotes, in [inputs] (loaded from `points[from, from + inputs.length)`), every coarse fix's position. */
    fun apply(
        points: List<TrackPointEntity>,
        from: Int,
        inputs: RunInputs,
    ) {
        for (k in from until from + inputs.length) {
            if (!isCoarse(points, k)) continue
            inputs.positionWeight[k - from] = SmoothingModel.MIN_WEIGHT
            inputs.positionVariance[k - from] /= SmoothingModel.MIN_WEIGHT
        }
    }

    /** `points[k]` is a coarse fix (see the class doc). */
    fun isCoarse(
        points: List<TrackPointEntity>,
        k: Int,
    ): Boolean {
        val point = points[k]
        if (speedOf(point) != null) return false
        val accuracy = point.accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: return false
        val before = neighbour(points, k, -1) ?: return false
        val after = neighbour(points, k, 1) ?: return false
        return isMovingFinerBy(before, accuracy) && isMovingFinerBy(after, accuracy)
    }

    /** The nearest fix with a speed reading from [k] in [step] direction, within [MAX_MILLIS] and its segment. */
    private fun neighbour(
        points: List<TrackPointEntity>,
        k: Int,
        step: Int,
    ): TrackPointEntity? {
        var j = k + step
        while (j in points.indices && points[j].segment == points[k].segment && abs(points[j].ts - points[k].ts) <= MAX_MILLIS) {
            if (speedOf(points[j]) != null) return points[j]
            j += step
        }
        return null
    }

    private fun isMovingFinerBy(
        neighbour: TrackPointEntity,
        accuracy: Double,
    ): Boolean {
        val speed = speedOf(neighbour) ?: return false
        val neighbourAccuracy = neighbour.accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: return false
        return speed >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS && accuracy >= ACCURACY_FACTOR * neighbourAccuracy
    }

    private fun speedOf(point: TrackPointEntity): Double? = point.speedMps?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }
}
