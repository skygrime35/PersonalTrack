package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.max

/**
 * Out-and-back excursions entered by a jump the Doppler cannot explain. At a signal loss the fused provider can throw its
 * fixes 59-180 m away and back within 20 s while reporting speeds of 11-16 m/s that match them (the owner's car, parked,
 * 2026-10-30): the readings agree with the excursion, so neither the reweighting nor [IsolatedFixes] (a run too short to
 * smooth, joins over 100 m) removed it, and the line drew 95 m out and back.
 *
 * The gate: the step into the excursion's first fix is longer than [JUMP_MIN_METERS] and [ACCURACY_FACTOR] times the
 * accuracy of its two ends, and implies more than [SPEED_FACTOR] times the speed both ends read (a step the receiver's own
 * velocity cannot have made). The excursion is the run of fixes that follows, each farther from the fix before the jump
 * than half the jump, up to [MAX_FIXES] of them within [MAX_MILLIS], ended by a fix back within half the jump: out and
 * back. Its fixes start at the smallest position weight; their readings, and the first fix back's, are no measurement when
 * they too read over [SPEED_FACTOR] times the speed before the jump (the return carries the same false speed). A multipath
 * excursion whose readings stay true keeps them (dropping them cost the bench's harsh 1 s cells 1-2 %).
 */
internal object KinematicJumps {
    const val JUMP_MIN_METERS = 30.0
    const val ACCURACY_FACTOR = 3.0
    const val SPEED_FACTOR = 3.0
    const val MAX_FIXES = 5
    const val MAX_MILLIS = 30_000L

    /** Demotes, in [inputs] (loaded from `points[from, from + inputs.length)`), every excursion's fixes to the smallest
     *  position weight; a reading of the excursion or of the first fix back over [SPEED_FACTOR] times the reading before
     *  the jump (at least 1 m/s) is no measurement either (the false speeds that came with it). */
    fun apply(
        points: List<TrackPointEntity>,
        from: Int,
        inputs: RunInputs,
    ) {
        val until = from + inputs.length
        var k = from + 1
        while (k < until) {
            val back = excursionEnd(points, k, until)
            if (back == null) {
                k++
                continue
            }
            val ceiling = SPEED_FACTOR * max(speedOf(points[k - 1]), 1.0)
            for (m in k..back) {
                if (m < back) inputs.positionWeight[m - from] = SmoothingModel.MIN_WEIGHT
                if (speedOf(points[m]) > ceiling) inputs.velocityKind[m - from] = RunInputs.VELOCITY_NONE
            }
            k = back + 1
        }
    }

    /** The first fix back when an excursion starts at [first], or null. */
    private fun excursionEnd(
        points: List<TrackPointEntity>,
        first: Int,
        until: Int,
    ): Int? {
        val before = points[first - 1]
        val jump = distance(before, points[first])
        if (!isImpossibleStep(before, points[first], jump)) return null
        var k = first + 1
        while (k < until && k - first <= MAX_FIXES && points[k].ts - before.ts <= MAX_MILLIS && points[k].segment == before.segment) {
            if (distance(before, points[k]) < jump / 2) return k
            k++
        }
        return null
    }

    private fun isImpossibleStep(
        a: TrackPointEntity,
        b: TrackPointEntity,
        meters: Double,
    ): Boolean {
        val seconds = max(b.ts - a.ts, 1L) / 1_000.0
        val fastest = max(speedOf(a), speedOf(b))
        return a.segment == b.segment && meters > max(JUMP_MIN_METERS, ACCURACY_FACTOR * max(accuracyOf(a), accuracyOf(b))) &&
            meters / seconds > SPEED_FACTOR * fastest
    }

    private fun speedOf(point: TrackPointEntity): Double = point.speedMps?.toDouble()?.takeIf { it.isFinite() } ?: 0.0

    private fun accuracyOf(point: TrackPointEntity): Double =
        point.accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: SmoothingModel.FALLBACK_ACCURACY_METERS

    private fun distance(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ): Double = Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon)
}
