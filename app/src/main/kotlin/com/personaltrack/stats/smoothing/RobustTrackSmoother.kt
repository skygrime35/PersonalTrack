package com.personaltrack.stats.smoothing

import com.personaltrack.core.LocalPlane
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Read-time GPS post-processing for a pipeline that stores every fix: a robust, Doppler-aided,
 * forward-backward (Rauch-Tung-Striebel) smoother over the whole stored track or a tail of it.
 *
 * **Model.** 2D constant velocity in a local metric plane per run, state
 * `[east, eastVelocity, north, northVelocity]` ([ConstantVelocityRts]). A run ends at a `segment`
 * change or a gap over [SmoothingModel.MAX_GAP_MILLIS]; each run is smoothed independently, plane
 * origin included.
 *
 * **Measurements** ([RunInputs]). Position with `R = max(accuracy, 1 m)^2` per axis. Doppler
 * velocity when the fix carries a speed: with a bearing at or above
 * [SmoothingModel.BEARING_MIN_SPEED_MPS], a full velocity vector (speed along the bearing,
 * zero across it, variances from `speedAccuracyMps` and a bearing variance growing as the speed
 * drops); otherwise the speed alone, as a magnitude constraint while moving and as a zero-velocity
 * update near standstill, which is what keeps a stop from drifting. A bearing stream the positions
 * contradict ([BearingConsistency], judged over every run of the window before any is smoothed) is
 * used as speed alone throughout: a device sending 0, a frozen or a random bearing must not steer the
 * track.
 *
 * **Process noise** ([ProcessNoise]) from the apparent regime (walk, cycle, drive) read off the
 * Doppler speed around each point, raised where the Doppler saw a lasting manoeuvre, lowered where
 * the previous pass found the receiver still.
 *
 * **Robustness instead of gates** ([RobustReweighting]). [SmoothingModel.PASSES] forward-backward
 * passes: plain, then Huber-weighted, then Cauchy-weighted from the previous pass's residuals. A
 * multipath excursion keeps a vanishing weight instead of being deleted, so no decision is ever
 * irreversible and no chord is ever drawn across a rejected fix. A corrupted fix hundreds of metres
 * off whose neighbours agree with each other starts at that vanishing weight ([RunInputs]), so the
 * plain first pass is not dragged kilometres away by it.
 *
 * **Cost.** O(n) time per pass, flat arrays sized to the longest run and reused across runs, no
 * per-point object except the output entities of [SmoothedTrack.applyTo].
 *
 * **Incremental use.** [smoothTail] re-smooths only the last points (plus
 * [SmoothingModel.TAIL_OVERLAP_MILLIS] of history), so a live caller can freeze an older prefix and
 * splice the tail on: O(window) per tick instead of O(trip).
 *
 * Derived layer only: raw fixes stay authoritative in storage.
 */
object RobustTrackSmoother {
    /** The whole of [points] (one trip, ts-ascending), smoothed. */
    fun smooth(points: List<TrackPointEntity>): SmoothedTrack = smoothWindow(points, 0, 0)

    /**
     * Only the points from [fromIndex] on, smoothed on a window that starts [SmoothingModel.TAIL_OVERLAP_MILLIS]
     * (at least [SmoothingModel.MIN_TAIL_OVERLAP_POINTS] points) earlier, or at the start of the run
     * `fromIndex` belongs to if that is later.
     *
     * Live use: freeze the smoothed points older than the overlap and splice this tail on each tick.
     * In the evaluation scenarios a point 60 s old still moved by at most 0.25 m as later fixes
     * arrived, and the truncated window shifted the tail start by at most 0.52 m against a full
     * [smooth] of the same list (a few centimetres at bike and car speeds): the seam stays well
     * inside the fixes' own noise.
     */
    fun smoothTail(
        points: List<TrackPointEntity>,
        fromIndex: Int,
    ): SmoothedTrack {
        require(fromIndex in 0..points.size) { "fromIndex $fromIndex outside 0..${points.size}" }
        return smoothWindow(points, tailWindowStart(points, fromIndex), fromIndex)
    }

    private fun smoothWindow(
        points: List<TrackPointEntity>,
        windowStart: Int,
        outputFrom: Int,
    ): SmoothedTrack {
        val size = points.size - outputFrom
        val track =
            SmoothedTrack(
                outputFrom,
                DoubleArray(size),
                DoubleArray(size),
                DoubleArray(size),
                DoubleArray(size),
                DoubleArray(size),
                DoubleArray(size),
            )
        if (size == 0) return track
        val runner = RunSmoother(longestRunLength(points, windowStart))
        val bearingCounts = IntArray(2)
        forEachRun(points, windowStart) { from, to -> runner.countBearings(points, from, to - from, bearingCounts) }
        val bearingStreamBroken = BearingConsistency.isBroken(bearingCounts)
        forEachRun(points, windowStart) { from, to ->
            if (to > outputFrom) runner.smooth(points, from, to - from, track, bearingStreamBroken)
        }
        return track
    }

    /** Calls [action] with the `[from, to)` bounds of every run from [windowStart] on. */
    private inline fun forEachRun(
        points: List<TrackPointEntity>,
        windowStart: Int,
        action: (Int, Int) -> Unit,
    ) {
        var from = windowStart
        while (from < points.size) {
            var to = from + 1
            while (to < points.size && !startsNewRun(points[to - 1], points[to])) to++
            action(from, to)
            from = to
        }
    }

    /**
     * Earliest index whose history the tail at [fromIndex] still depends on (see [smoothTail]).
     * Non-decreasing in [fromIndex], which is what lets [LiveSmoothedTotals] drop everything before it.
     */
    internal fun tailWindowStart(
        points: List<TrackPointEntity>,
        fromIndex: Int,
    ): Int {
        if (fromIndex >= points.size) return fromIndex
        val horizon = points[fromIndex].ts - SmoothingModel.TAIL_OVERLAP_MILLIS
        var start = fromIndex
        while (start > 0 && !startsNewRun(points[start - 1], points[start])) {
            val withinOverlap = points[start - 1].ts >= horizon || fromIndex - start < SmoothingModel.MIN_TAIL_OVERLAP_POINTS
            if (!withinOverlap) break
            start--
        }
        return start
    }

    internal fun startsNewRun(
        previous: TrackPointEntity,
        current: TrackPointEntity,
    ): Boolean = current.segment != previous.segment || current.ts - previous.ts > SmoothingModel.MAX_GAP_MILLIS

    private fun longestRunLength(
        points: List<TrackPointEntity>,
        from: Int,
    ): Int {
        var longest = 1
        var current = 1
        for (index in from + 1 until points.size) {
            current = if (startsNewRun(points[index - 1], points[index])) 1 else current + 1
            if (current > longest) longest = current
        }
        return longest
    }

    /** Scratch space for one run at a time, sized to the longest run of the window. */
    private class RunSmoother(capacity: Int) {
        private val inputs = RunInputs(capacity)
        private val rts = ConstantVelocityRts(capacity)

        /** First index of the run whose measurements [inputs] still holds from [countBearings], or -1. */
        private var countedFrom = -1

        /** Adds the run's [BearingConsistency.count] into [counts]. */
        fun countBearings(
            points: List<TrackPointEntity>,
            from: Int,
            length: Int,
            counts: IntArray,
        ) {
            if (length < SmoothingModel.MIN_RUN_POINTS) return
            inputs.loadMeasurements(points, from, length, LocalPlane(points[from].lat, points[from].lon))
            BearingConsistency.count(inputs, counts)
            countedFrom = from
        }

        fun smooth(
            points: List<TrackPointEntity>,
            from: Int,
            length: Int,
            out: SmoothedTrack,
            bearingStreamBroken: Boolean,
        ) {
            if (length < SmoothingModel.MIN_RUN_POINTS) {
                copyRaw(points, from, length, out, bearingStreamBroken)
                return
            }
            val plane = LocalPlane(points[from].lat, points[from].lon)
            // The last run counted (the only one, usually) is still loaded: no second load.
            if (countedFrom == from && inputs.length == length) {
                inputs.completeLoad(bearingStreamBroken)
            } else {
                inputs.load(points, from, length, plane, bearingStreamBroken)
            }
            countedFrom = -1
            for (pass in 0 until SmoothingModel.PASSES) {
                if (pass == 1) ProcessNoise.refine(inputs, rts.smoothed)
                if (pass > 0) {
                    val kernel = if (pass == 1) RobustReweighting.Kernel.HUBER else RobustReweighting.Kernel.CAUCHY
                    RobustReweighting.reweight(inputs, rts.smoothed, kernel)
                }
                rts.forward(inputs, linearizeOnSmoothed = pass > 0)
                rts.backward(inputs)
            }
            val state = rts.smoothed
            val stride = ConstantVelocityRts.STATE
            for (k in maxOf(0, out.fromIndex - from) until length) {
                val i = from + k - out.fromIndex
                out.lat[i] = plane.latFromNorth(state[k * stride + 2])
                out.lon[i] = plane.lonFromEast(state[k * stride])
                out.eastVelocityMps[i] = state[k * stride + 1] / inputs.eastScale[k]
                out.northVelocityMps[i] = state[k * stride + 3]
                out.speedMps[i] = hypot(out.eastVelocityMps[i], out.northVelocityMps[i])
                out.positionWeight[i] = inputs.positionWeight[k]
            }
        }

        private fun copyRaw(
            points: List<TrackPointEntity>,
            from: Int,
            length: Int,
            out: SmoothedTrack,
            bearingStreamBroken: Boolean,
        ) {
            for (k in maxOf(0, out.fromIndex - from) until length) {
                val point = points[from + k]
                val i = from + k - out.fromIndex
                out.lat[i] = point.lat
                out.lon[i] = point.lon
                out.speedMps[i] = point.speedMps?.toDouble()?.takeIf { it.isFinite() } ?: 0.0
                val bearing = point.bearingDeg?.toDouble()?.takeIf { it.isFinite() && !bearingStreamBroken }?.let(Math::toRadians)
                out.eastVelocityMps[i] = if (bearing == null) 0.0 else out.speedMps[i] * sin(bearing)
                out.northVelocityMps[i] = if (bearing == null) 0.0 else out.speedMps[i] * cos(bearing)
                out.positionWeight[i] = 1.0
            }
        }
    }
}
