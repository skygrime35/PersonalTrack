package com.personaltrack.stats.smoothing

import com.personaltrack.core.LocalPlane
import com.personaltrack.data.db.TrackPointEntity

/**
 * The [BearingConsistency] counts of a growing trip's history, carried over from one live tail to the
 * next so that a tail's verdict on the bearing stream is the trip's, not its own 60 s window's.
 *
 * **Why.** [RobustTrackSmoother.smoothTail] judged the stream on its window alone. On the bench's
 * Samsung A52 (Hervanta, 1 s) streaks of bearings that disagree with biased positions filled a whole
 * window now and then: the live trace and the live totals were smoothed speed-only there while the
 * stored trip (judged whole) was not, live and stored distance 0.70 % apart. With the counts of
 * everything before the window added, the live verdict converges on the whole trip's.
 *
 * **How.** [advance] counts, once, the bearings of every point before the window start (by
 * timestamp, so the caller may drop history it no longer needs), loading each stretch with
 * [SmoothingModel.MAX_BASELINE_MILLIS] of context on both sides so its chords are the ones a full count
 * would form. The 5 s test spacing restarts at each stretch, so the counts are close to, not exactly,
 * those of a full count. Work per call: the newly aged points plus twice the context; the counts only
 * advance once [MIN_ADVANCE_MILLIS] of history has aged, so at 1 Hz a stretch is a few dozen points.
 *
 * Not thread-safe; one per live consumer, [reset] whenever its points change other than by growing.
 */
class BearingTally {
    private val counts = IntArray(2)

    /** Every point with a timestamp before this has been counted. */
    private var countedBeforeTs = Long.MIN_VALUE

    /** Tested and rejected bearings so far (a copy). */
    internal fun counts(): IntArray = counts.copyOf()

    /** Oldest timestamp [advance] may still need: history before it can be dropped. */
    internal val neededFromTs: Long
        get() = if (countedBeforeTs == Long.MIN_VALUE) Long.MIN_VALUE else countedBeforeTs - SmoothingModel.MAX_BASELINE_MILLIS

    fun reset() {
        counts.fill(0)
        countedBeforeTs = Long.MIN_VALUE
    }

    /**
     * Counts the bearings of the points of [points] (one trip, ts-ascending) before index [upTo] not
     * counted yet. [points] must still hold [neededFromTs] onwards.
     */
    internal fun advance(
        points: List<TrackPointEntity>,
        upTo: Int,
    ) {
        if (upTo <= 0 || upTo > points.size) return
        val untilTs = points[upTo - 1].ts + 1
        if (countedBeforeTs != Long.MIN_VALUE && untilTs - countedBeforeTs < MIN_ADVANCE_MILLIS) return
        var from = 0
        while (from < upTo && points[from].ts < countedBeforeTs) from++
        countedBeforeTs = untilTs
        if (from >= upTo) return
        var start = from
        while (start < upTo) {
            var end = start + 1
            while (end < upTo && !RobustTrackSmoother.startsNewRun(points[end - 1], points[end])) end++
            countStretch(points, start, end)
            start = end
        }
    }

    /** Counts the bearings of `[from, to)`, one run, with context taken from the same run. */
    private fun countStretch(
        points: List<TrackPointEntity>,
        from: Int,
        to: Int,
    ) {
        var first = from
        while (first > 0 && !RobustTrackSmoother.startsNewRun(points[first - 1], points[first]) &&
            points[from].ts - points[first - 1].ts <= SmoothingModel.MAX_BASELINE_MILLIS
        ) {
            first--
        }
        var last = to
        while (last < points.size && !RobustTrackSmoother.startsNewRun(points[last - 1], points[last]) &&
            points[last].ts - points[to - 1].ts <= SmoothingModel.MAX_BASELINE_MILLIS
        ) {
            last++
        }
        val length = last - first
        if (length < SmoothingModel.MIN_RUN_POINTS) return
        val inputs = RunInputs(length)
        inputs.loadMeasurements(points, first, length, LocalPlane(points[first].lat, points[first].lon))
        BearingConsistency.count(inputs, counts, from - first, to - first)
    }

    companion object {
        /** Least history aged between two counts. */
        const val MIN_ADVANCE_MILLIS = 15_000L
    }
}
