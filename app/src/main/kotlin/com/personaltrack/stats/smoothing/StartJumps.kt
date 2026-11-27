package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.hypot
import kotlin.math.max

/**
 * A jump the receiver's own speed cannot explain in the first seconds of a segment cuts the smoother's run there. A car
 * pulling out of a parking space at 1 Hz (owner field log, 2026-11-09) delivered 14 fixes 3.7-17 m accurate moving at
 * 1.1-2 m/s, then a fix 43 m away 1 s later while the reading said 2.2 m/s, and the fixes went on from there. Smoothed as
 * one run, the readings forbade the line to cover both, and the robust reweighting gave up the few start fixes for the
 * hundreds after them: the start was drawn 60 m off where the car stood, on the road, and the car-park exit was missing.
 * Cut, each side is drawn where its own fixes are and the step between them is a straight join.
 *
 * The cut: the step from `points[index - 1]` to `points[index]` lies within [START_MILLIS] of the first fix of a segment
 * that starts where the segment before it ended (within max([JOIN_MIN_METERS], the hypot of the two accuracies): the
 * receiver leaves a stop it was seen at, so the start fixes are the trusted side) after [MIN_START_FIXES] or more fixes
 * all carrying a speed reading (during a long indoor stay at night a segment opening on one or two network fixes 30-140 m off jumped back
 * to the GNSS fixes: cut there, the bad start was drawn and the jump counted), both ends of the step read a confident
 * move (a frozen still Doppler bounds nothing: the bench's FLP-like car driving away under readings of 0 lost 2 points of
 * moving time when cut), and the step is longer than [MIN_JUMP_METERS] and than the faster of the two readings over the
 * step plus the hypot of the two accuracies, and the fixes after it stay
 * off: none comes back within half the jump (up to [KinematicJumps.MAX_FIXES] of them within
 * [KinematicJumps.MAX_MILLIS]), and at least [MIN_FOLLOWING] follow it in its run. An excursion out and back is
 * [KinematicJumps]'s, on one run; the last fixes before a hole jumping off a stop are a run end the reweighting demotes
 * (the run-end jumps of `BreakPatternSmoothingTest`). Not at a trip's first fixes nor at a segment starting elsewhere:
 * there the start can be the wrong side (a receiver converging, a bench walk drawn 40 m off its route when cut there).
 * Not mid-run either: a step the readings deny there is the provider re-converging, which the many fixes on both sides
 * arbitrate.
 */
internal object StartJumps {
    const val START_MILLIS = 30_000L
    const val MIN_JUMP_METERS = 30.0
    const val MIN_FOLLOWING = 2
    const val JOIN_MIN_METERS = 15.0
    const val MIN_START_FIXES = 5

    /** Whether the smoother's run is cut between `points[index - 1]` and `points[index]` (see the class doc). */
    fun cuts(
        points: List<TrackPointEntity>,
        index: Int,
    ): Boolean {
        val before = points[index - 1]
        val jump = points[index]
        if (before.segment != jump.segment || !readsMoving(before) || !readsMoving(jump)) return false
        val meters = distance(before, jump)
        if (meters <= MIN_JUMP_METERS) return false
        val seconds = max(jump.ts - before.ts, 0L) / 1_000.0
        if (meters <= max(speedOf(before), speedOf(jump)) * seconds + hypot(accuracyOf(before), accuracyOf(jump))) return false
        return nearResumedStart(points, index - 1) && persists(points, index, meters)
    }

    /** `points[last]` lies within [START_MILLIS] of its segment's first fix, which lies where the segment before it ended
     *  (within max([JOIN_MIN_METERS], the hypot of the two accuracies)): a departure from a known stop; and the start up to
     *  it holds [MIN_START_FIXES] or more fixes, all with a speed reading (GNSS fixes, not a network fix or two). */
    private fun nearResumedStart(
        points: List<TrackPointEntity>,
        last: Int,
    ): Boolean {
        val horizon = points[last].ts - START_MILLIS
        var first = last
        while (first > 0 && points[first - 1].segment == points[last].segment) {
            if (points[first - 1].ts < horizon) return false
            first--
        }
        if (first == 0 || last - first + 1 < MIN_START_FIXES || (first..last).any { points[it].speedMps == null }) return false
        val stop = points[first - 1]
        val start = points[first]
        return distance(stop, start) <= max(JOIN_MIN_METERS, hypot(accuracyOf(stop), accuracyOf(start)))
    }

    /** The fixes after the jump stay off: none of them comes back within half the jump, and at least [MIN_FOLLOWING] follow
     *  it in its run (a jump of the last fixes before a hole is a run end the reweighting demotes). */
    private fun persists(
        points: List<TrackPointEntity>,
        index: Int,
        jump: Double,
    ): Boolean {
        val before = points[index - 1]
        var following = 0
        var k = index + 1
        while (k < points.size && k - index <= KinematicJumps.MAX_FIXES && points[k].ts - before.ts <= KinematicJumps.MAX_MILLIS &&
            points[k].segment == before.segment && !RobustTrackSmoother.startsNewRun(points[k - 1], points[k])
        ) {
            if (distance(before, points[k]) < jump / 2) return false
            following++
            k++
        }
        return following >= MIN_FOLLOWING
    }

    /** A reading of [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS] or more over its own speed accuracy. */
    private fun readsMoving(point: TrackPointEntity): Boolean {
        val speed = point.speedMps?.takeIf { it.isFinite() } ?: return false
        return speed >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS && speed > (point.speedAccuracyMps ?: 0f)
    }

    private fun speedOf(point: TrackPointEntity): Double = point.speedMps?.toDouble()?.takeIf { it.isFinite() } ?: 0.0

    private fun accuracyOf(point: TrackPointEntity): Double =
        point.accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: SmoothingModel.FALLBACK_ACCURACY_METERS

    private fun distance(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ): Double = Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon)
}
