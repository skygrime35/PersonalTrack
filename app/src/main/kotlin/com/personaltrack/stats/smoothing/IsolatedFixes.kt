package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.max
import kotlin.math.min

/**
 * The last step of [RobustTrackSmoother]: a run too short to smooth ([SmoothingModel.MIN_RUN_POINTS])
 * comes back raw, so no robust weight ever judged it. When such a run lies far off the line its
 * neighbours draw, out and back (a fused fix 900 m away alone between two delivery holes), the map's
 * continuous line (`continuousLineOf`) drew it as a needle a kilometre or two long, and the distance
 * counted it. Such a run is an *isolated far fix*: drawn on the straight line between its neighbours,
 * at its own time, with the smallest weight, which is what the reweighting does to an outlier inside a
 * run. Storage, the raw view and the GPX export keep the fix where it was reported.
 *
 * **Test** (every value in the drawn geometry, before any repositioning): the run's two joins, from the
 * drawn point before it and to the drawn point after it, are both longer than
 * [SmoothingModel.ISOLATED_MIN_JOIN_METERS] and [SmoothingModel.ISOLATED_ACCURACY_FACTOR] times the
 * run's worst reported accuracy, and both more than [SmoothingModel.ISOLATED_BYPASS_FACTOR] times the
 * straight line between those two neighbours. No time limit: the needle is a shape the fix draws
 * whatever the holes around it last, and the reported accuracy already sizes what a sound fix may be
 * off. A run at the start or the end of the window (one neighbour only) is left raw.
 *
 * **At a standstill** (every fix of the run reports a still Doppler, neither neighbour a moving one) the
 * joins need only exceed [SmoothingModel.ISOLATED_STILL_MIN_JOIN_METERS] and
 * [SmoothingModel.ISOLATED_STILL_ACCURACY_FACTOR] times the accuracy, and a run of
 * [SmoothingModel.ISOLATED_MAX_RUN_POINTS] (smoothed, but with no neighbour to outvote it) qualifies
 * too: nobody walked 50-100 m out and back while the phone reported standing still. On the owner's
 * backup such fixes drew 50-96 m needles between holes of a minute or more. Moving, the 100 m threshold
 * stays: a real short excursion during an outage must not be hidden.
 *
 * A [CoarseFixes] fix in such a run (a network fix without speed amid a GNSS drive, since 2026-11-10) is drawn the same way
 * whatever its joins, between the nearest fixes that are not coarse: its reported accuracy already says it carries no
 * shape its neighbours do not (owner's 2026-11-09 drive at 12 s: one 100 m fix, run cut on both sides by 13-16 s
 * deliveries, drawn raw 227 m off its neighbours' line).
 */
internal object IsolatedFixes {
    /**
     * Repositions every isolated far fix of [shortRuns] (`[from, to)` bounds, ascending) in [track],
     * [points] being the list it was smoothed from. A neighbour before the track's first output index
     * is read raw.
     */
    fun reposition(
        points: List<TrackPointEntity>,
        shortRuns: List<IntRange>,
        track: SmoothedTrack,
    ) {
        if (shortRuns.isEmpty()) return
        val isolated = shortRuns.filter { run -> isIsolated(points, run, track) }
        for (run in isolated) {
            var before = run.first - 1
            while (isolated.any { before in it }) before--
            var after = run.last + 1
            while (isolated.any { after in it }) after++
            if (before < 0 || after >= points.size) continue
            val aLat = latOf(points, before, track)
            val aLon = lonOf(points, before, track)
            val cLat = latOf(points, after, track)
            val cLon = lonOf(points, after, track)
            val span = (points[after].ts - points[before].ts).toDouble()
            for (index in run) {
                if (index < track.fromIndex) continue
                val share = if (span > 0.0) (points[index].ts - points[before].ts) / span else 0.5
                val i = index - track.fromIndex
                track.lat[i] = aLat + share * (cLat - aLat)
                track.lon[i] = aLon + share * (cLon - aLon)
                track.eastVelocityMps[i] = 0.0
                track.northVelocityMps[i] = 0.0
                track.positionWeight[i] = SmoothingModel.MIN_WEIGHT
            }
        }
        for (run in shortRuns) {
            if (run.count() >= SmoothingModel.MIN_RUN_POINTS || isolated.contains(run)) continue
            for (index in run) if (index >= track.fromIndex && CoarseFixes.isCoarse(points, index)) {
                drawBetweenNeighbours(
                    points,
                    index,
                    track,
                )
            }
        }
    }

    /** Draws `points[index]` on the line between the nearest fixes before and after it that are not coarse, at its time,
     *  moving as they do. */
    private fun drawBetweenNeighbours(
        points: List<TrackPointEntity>,
        index: Int,
        track: SmoothedTrack,
    ) {
        val before = (index - 1 downTo 0).firstOrNull { !CoarseFixes.isCoarse(points, it) } ?: return
        val after = (index + 1 until points.size).firstOrNull { !CoarseFixes.isCoarse(points, it) } ?: return
        val span = (points[after].ts - points[before].ts).toDouble()
        val share = if (span > 0.0) (points[index].ts - points[before].ts) / span else 0.5
        val i = index - track.fromIndex
        track.lat[i] = latOf(points, before, track) + share * (latOf(points, after, track) - latOf(points, before, track))
        track.lon[i] = lonOf(points, before, track) + share * (lonOf(points, after, track) - lonOf(points, before, track))
        track.eastVelocityMps[i] = velocityOf(track.eastVelocityMps, before, after, share, track)
        track.northVelocityMps[i] = velocityOf(track.northVelocityMps, before, after, share, track)
        track.positionWeight[i] = SmoothingModel.MIN_WEIGHT
    }

    /** The neighbours' smoothed velocity component interpolated at [share]; 0 for a neighbour before the output. */
    private fun velocityOf(
        component: DoubleArray,
        before: Int,
        after: Int,
        share: Double,
        track: SmoothedTrack,
    ): Double {
        val a = if (before >= track.fromIndex) component[before - track.fromIndex] else 0.0
        val c = if (after >= track.fromIndex) component[after - track.fromIndex] else 0.0
        return a + share * (c - a)
    }

    private fun isIsolated(
        points: List<TrackPointEntity>,
        run: IntRange,
        track: SmoothedTrack,
    ): Boolean {
        val before = run.first - 1
        val after = run.last + 1
        if (before < 0 || after >= points.size || run.last < track.fromIndex) return false
        val joinIn = distance(points, track, before, run.first)
        val joinOut = distance(points, track, run.last, after)
        val bypass = distance(points, track, before, after)
        var accuracy = 0.0
        for (index in run) {
            val reported = points[index].accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: SmoothingModel.FALLBACK_ACCURACY_METERS
            accuracy = max(accuracy, reported)
        }
        val shorter = min(joinIn, joinOut)
        val standstill = run.all { isStill(points[it]) } && !isMoving(points[before]) && !isMoving(points[after])
        if (run.count() >= SmoothingModel.MIN_RUN_POINTS && !standstill) return false
        val threshold =
            if (standstill) {
                max(SmoothingModel.ISOLATED_STILL_MIN_JOIN_METERS, SmoothingModel.ISOLATED_STILL_ACCURACY_FACTOR * accuracy)
            } else {
                max(SmoothingModel.ISOLATED_MIN_JOIN_METERS, SmoothingModel.ISOLATED_ACCURACY_FACTOR * accuracy)
            }
        return shorter > threshold && shorter > SmoothingModel.ISOLATED_BYPASS_FACTOR * bypass
    }

    /** The fix reports a Doppler speed under [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS]. */
    private fun isStill(point: TrackPointEntity): Boolean {
        val speed = point.speedMps ?: return false
        return speed.isFinite() && speed < SmoothingModel.LOW_SPEED_LINEARIZATION_MPS
    }

    /** The fix reports a Doppler speed of [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS] or more. */
    private fun isMoving(point: TrackPointEntity): Boolean {
        val speed = point.speedMps ?: return false
        return speed.isFinite() && speed >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS
    }

    private fun distance(
        points: List<TrackPointEntity>,
        track: SmoothedTrack,
        a: Int,
        b: Int,
    ): Double = Geo.haversineMeters(latOf(points, a, track), lonOf(points, a, track), latOf(points, b, track), lonOf(points, b, track))

    private fun latOf(
        points: List<TrackPointEntity>,
        index: Int,
        track: SmoothedTrack,
    ): Double = if (index >= track.fromIndex) track.lat[index - track.fromIndex] else points[index].lat

    private fun lonOf(
        points: List<TrackPointEntity>,
        index: Int,
        track: SmoothedTrack,
    ): Double = if (index >= track.fromIndex) track.lon[index - track.fromIndex] else points[index].lon
}
