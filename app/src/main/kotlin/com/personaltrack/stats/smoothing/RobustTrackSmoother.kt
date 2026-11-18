package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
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
 * `[east, eastVelocity, north, northVelocity]` ([ConstantVelocityRts]). A run ends at a gap over
 * [SmoothingModel.MAX_GAP_MILLIS], unless the receiver stood still across it within one segment
 * ([startsNewRun]), and at a jump the readings deny in a segment's first seconds ([StartJumps]); each run is
 * smoothed independently, plane origin included.
 *
 * **Measurements** ([RunInputs]). Position with `R = max(accuracy, 1 m)^2` per axis. Doppler
 * velocity when the fix carries a speed: with a bearing at or above
 * [SmoothingModel.BEARING_MIN_SPEED_MPS], a full velocity vector (speed along the bearing,
 * zero across it, variances from `speedAccuracyMps` and a bearing variance growing as the speed
 * drops); otherwise the speed alone, as a magnitude constraint while moving and as a zero-velocity
 * update near standstill, which is what keeps a stop from drifting. A bearing stream the positions
 * contradict ([BearingConsistency], judged over every run of the window before any is smoothed) is
 * used as speed alone throughout: a device sending 0, a frozen or a random bearing must not steer the
 * track. The fused provider's placeholder bearing ([FakeBearing], a chain opening within half a degree of 90
 * and drifting less than 10 deg from it) is no bearing, fix by fix.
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
 * plain first pass is not dragged kilometres away by it. A run too short to smooth that lies far off
 * its neighbours' line, out and back, is drawn on that line instead ([IsolatedFixes]).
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
     *
     * With a [tally], the bearing stream is judged on the counts of the history before the window as
     * well as the window's own ([BearingTally]), as a full [smooth] judges the whole trip.
     */
    fun smoothTail(
        points: List<TrackPointEntity>,
        fromIndex: Int,
        tally: BearingTally? = null,
    ): SmoothedTrack {
        require(fromIndex in 0..points.size) { "fromIndex $fromIndex outside 0..${points.size}" }
        val plainStart = tailWindowStart(points, fromIndex)
        val markFrom = StillStops.contextStart(points, plainStart)
        val stops = StillStops.mark(points, markFrom, points.size)
        // A run a stop bridges ([StillStops.bridges]) goes on before the plain window start: the window follows it, as far
        // as the stop context, so a stop is never pinned on a window of its own.
        var windowStart = plainStart
        val horizon = if (fromIndex < points.size) points[fromIndex].ts - SmoothingModel.TAIL_OVERLAP_MILLIS else Long.MAX_VALUE
        while (windowStart > markFrom && !splits(points, windowStart, markFrom, stops) &&
            (points[windowStart - 1].ts >= horizon || fromIndex - windowStart < SmoothingModel.MIN_TAIL_OVERLAP_POINTS)
        ) {
            windowStart--
        }
        tally?.advance(points, windowStart)
        return smoothWindow(points, windowStart, fromIndex, tally?.counts(), markFrom, stops)
    }

    /**
     * Earliest index [smoothTail] at [fromIndex] reads: its window ([tailWindowStart]) and the stop context before it
     * ([StillStops.contextStart]). Non-decreasing in [fromIndex], like the window start.
     */
    internal fun tailHistoryStart(
        points: List<TrackPointEntity>,
        fromIndex: Int,
    ): Int = StillStops.contextStart(points, tailWindowStart(points, fromIndex))

    /** [stops]: [StillStops.mark] from [markFrom], at or before [windowStart]. */
    private fun smoothWindow(
        points: List<TrackPointEntity>,
        windowStart: Int,
        outputFrom: Int,
        priorBearingCounts: IntArray? = null,
        markFrom: Int = windowStart,
        stops: BooleanArray = StillStops.mark(points, markFrom, points.size),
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
                BooleanArray(size),
            )
        if (size == 0) return track
        val runner = RunSmoother(longestRunLength(points, windowStart, stops, markFrom))
        val bearingCounts = priorBearingCounts ?: IntArray(2)
        forEachRun(points, windowStart, stops, markFrom) { from, to -> runner.countBearings(points, from, to - from, bearingCounts) }
        val bearingStreamBroken = BearingConsistency.isBroken(bearingCounts)
        val shortRuns = ArrayList<IntRange>()
        forEachRun(points, windowStart, stops, markFrom) { from, to ->
            if (to > outputFrom) runner.smooth(points, from, to - from, track, bearingStreamBroken, stops, from - markFrom)
            if (to - from <= SmoothingModel.ISOLATED_MAX_RUN_POINTS) shortRuns += from until to
        }
        IsolatedFixes.reposition(points, shortRuns, track)
        return track
    }

    /** Calls [action] with the `[from, to)` bounds of every run from [windowStart] on ([stops]: [StillStops.mark] from
     *  [markFrom]). */
    private inline fun forEachRun(
        points: List<TrackPointEntity>,
        windowStart: Int,
        stops: BooleanArray,
        markFrom: Int,
        action: (Int, Int) -> Unit,
    ) {
        var from = windowStart
        while (from < points.size) {
            var to = from + 1
            while (to < points.size && !splits(points, to, markFrom, stops)) to++
            action(from, to)
            from = to
        }
    }

    /** A new run starts at [index] ([startsNewRun]), unless both ends of the gap lie in one stop ([StillStops.bridges]), or
     *  at a jump the readings deny in a segment's first seconds ([StartJumps]). */
    private fun splits(
        points: List<TrackPointEntity>,
        index: Int,
        markFrom: Int,
        stops: BooleanArray,
    ): Boolean =
        (startsNewRun(points[index - 1], points[index]) && !StillStops.bridges(points, index, markFrom, stops)) ||
            StartJumps.cuts(points, index)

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

    /**
     * True when [current] starts a new run: a gap over [SmoothingModel.MAX_GAP_MILLIS], except a
     * stationary bridge inside one segment ([isStationaryBridge]). A `segment` change within that gap
     * does not cut the run: at 1 s the 3 s break rule cut a recording whose delivery kept pausing
     * 4-10 s into segments of one or two fixes, each copied raw, unsmoothed and never down-weighted.
     * Segments keep every other meaning (distance across a hole, the straight join of a break, curves
     * only inside a segment, GPX `trkseg`).
     */
    internal fun startsNewRun(
        previous: TrackPointEntity,
        current: TrackPointEntity,
    ): Boolean {
        val gap = current.ts - previous.ts
        if (gap <= SmoothingModel.MAX_GAP_MILLIS) return false
        return current.segment != previous.segment || !isStationaryBridge(previous, current)
    }

    /**
     * A gap over [SmoothingModel.MAX_GAP_MILLIS] the receiver spent standing still: the Doppler at both
     * ends reads under [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS] and the two fixes lie within
     * [SmoothingModel.STATIONARY_BRIDGE_MIN_METERS] or [SmoothingModel.STATIONARY_BRIDGE_ACCURACY_FACTOR]
     * times the worse reported accuracy of each other. The pre-0.21 recorder thinned a stop to fixes
     * 18-200 s apart; cut at every such gap, each fix was a run of its own, copied raw, and the stop drew
     * as a cloud of jumps. Bridged, the stop is one run whose zero-velocity updates pin it ([RunInputs]
     * models the gap as a short, still step).
     */
    private fun isStationaryBridge(
        previous: TrackPointEntity,
        current: TrackPointEntity,
    ): Boolean {
        val before = previous.speedMps ?: return false
        val after = current.speedMps ?: return false
        if (!(before < SmoothingModel.LOW_SPEED_LINEARIZATION_MPS && after < SmoothingModel.LOW_SPEED_LINEARIZATION_MPS)) return false
        val accuracy = maxOf(accuracyOf(previous), accuracyOf(current))
        val limit = maxOf(SmoothingModel.STATIONARY_BRIDGE_MIN_METERS, SmoothingModel.STATIONARY_BRIDGE_ACCURACY_FACTOR * accuracy)
        return Geo.haversineMeters(previous.lat, previous.lon, current.lat, current.lon) <= limit
    }

    private fun accuracyOf(point: TrackPointEntity): Double =
        point.accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: SmoothingModel.FALLBACK_ACCURACY_METERS

    private fun longestRunLength(
        points: List<TrackPointEntity>,
        from: Int,
        stops: BooleanArray,
        markFrom: Int,
    ): Int {
        var longest = 1
        var current = 1
        for (index in from + 1 until points.size) {
            current = if (splits(points, index, markFrom, stops)) 1 else current + 1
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
            stops: BooleanArray,
            stopsOffset: Int,
        ) {
            if (length < SmoothingModel.MIN_RUN_POINTS) {
                copyRaw(points, from, length, out, bearingStreamBroken)
                return
            }
            val plane = LocalPlane(points[from].lat, points[from].lon)
            // The last run counted (the only one, usually) is still loaded: no second load.
            if (countedFrom != from || inputs.length != length) inputs.loadMeasurements(points, from, length, plane)
            inputs.markStillStops(stops, stopsOffset)
            inputs.completeLoad(bearingStreamBroken)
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
                out.longStillStep[i] = k > 0 && inputs.longStill[k] && inputs.longStill[k - 1]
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
                val usable = !bearingStreamBroken && !FakeBearing.isFake(points, from + k)
                val bearing = point.bearingDeg?.toDouble()?.takeIf { it.isFinite() && usable }?.let(Math::toRadians)
                out.eastVelocityMps[i] = if (bearing == null) 0.0 else out.speedMps[i] * sin(bearing)
                out.northVelocityMps[i] = if (bearing == null) 0.0 else out.speedMps[i] * cos(bearing)
                out.positionWeight[i] = 1.0
            }
        }
    }
}
