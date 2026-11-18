package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.core.MAX_MOVING_GAP_MILLIS
import com.personaltrack.core.isInterruption
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.hypot

/**
 * The hole chord (owner decision, 2026-11-18, ADR 0006 addendum): when the GNSS signal is lost in the middle of a move,
 * the straight line between the last point before the hole and the first point after it counts as distance, and the
 * hole's duration as moving time, at most [TRAVEL_CHORD_FACTOR] times the chord over the faster confident reading beside
 * it (a stop inside the hole is no moving time), all of it after a frozen run (the frozen minutes were a drive). The map
 * keeps drawing that join dashed (`DashedJoins`): the path is unknown, only its length is estimated, from below.
 *
 * **A hole, not a stop.** A pair is a candidate when it crosses a `segment` change of one step (a hole the recorder
 * broke on; resumes, service restarts and merges step the segment by more, see [isInterruption]) more than
 * [MAX_MOVING_GAP_MILLIS] apart (shorter holes keep their chord under [SmoothedTotals.pairDistanceMeters]), or leaves a
 * frozen run (below) begun more than that before. It is credited when
 *  - the chord, over the span from the hole's start to its end, implies [MIN_SPEED_MPS] or more (an auto-pause join is a
 *    few metres over two minutes or more: the departure is stored from the stop) and is plausible
 *    ([Geo.plausibleDistanceMeters]: at most 70 m/s or a few hundred metres);
 *  - the chord exceeds twice the hypot of the two accuracies (it is not the noise of two fixes at one place);
 *  - the span lasts [MAX_SPAN_MILLIS] at most;
 *  - one side at least shows the move: a confident moving reading ([isConfidentMove]) within [EVIDENCE_MILLIS] before
 *    the hole, or after it in the same segment, or a frozen run before it. Both sides still is a stop with a gap in it.
 *
 * **Frozen runs.** The fused provider can freeze while the car drives on: the same position repeated under exact-zero
 * readings, often with a good claimed accuracy (owner's trip 24, 16 November: four minutes frozen after a fix reading
 * 20.5 m/s). A stop there is physically impossible: a fix reading v (less its speed accuracy) cannot be followed by a still
 * reading closer than v^2 / (2 x [MAX_DECELERATION_MPS2]), less the two accuracies. Such a pair opens a run (when the
 * opener's own speed is confirmed by the pair into it), which every next still or speedless fix within max(15 m, twice the
 * hypot of the accuracies) of the opener continues. Its pairs rest (no distance, no moving time: [Context.frozen]), and a
 * hole leaving it is measured from the opener: the frozen stretch is part of the hole, not a stop.
 *
 * Every decision depends on the points before the pair (forward [Context], kept by [LiveSmoothedTotals] across its
 * trims) and on at most [EVIDENCE_MILLIS] after it, under the live freeze horizon: live and stored totals agree.
 */
internal object HoleChords {
    /** Slowest chord speed over a hole that counts: a slow walker's, whose path is not straight (the synthetic winding walk
     *  covers 0.77-0.82 m/s of chord across its 3 minute silence at 1.3 m/s), well above an auto-pause join (a few metres,
     *  at most the 15 m drift radius, over two minutes or more: 0.1-0.25 m/s). */
    const val MIN_SPEED_MPS = 0.5

    /** Longest hole credited: past it a resume or a day's interruption is more likely than one move. */
    const val MAX_SPAN_MILLIS = 30 * 60_000L

    /**
     * Moving time of a hole is at most this many times its chord over the faster confident reading beside it: a car that
     * drives 270 m into a car park and stops inside a 5 minute hole (owner's trip 18) moved about a minute, not five. Two
     * leaves a winding path its length (the synthetic walk's chord is 0.63 of its 1.3 m/s readings across its silence).
     */
    const val TRAVEL_CHORD_FACTOR = 2.0

    /** How far from the hole a confident moving reading still shows the move. */
    const val EVIDENCE_MILLIS = 30_000L

    /** A reading from which a fix reads moving, when it also exceeds its speed accuracy. */
    const val MOVING_READING_MPS = 0.5f

    /** A reading under which a fix reads still, for a frozen run. */
    const val STILL_READING_MPS = 0.3f

    /** Hard braking (about 0.8 g): no car stops in less than v^2 / (2 x this). */
    const val MAX_DECELERATION_MPS2 = 8.0

    /** Smallest radius around a frozen run's opener inside which the run continues. */
    const val MIN_FROZEN_RADIUS_METERS = 15.0

    /** Forward state at one point: whether it lies in a frozen run (and the run's opener), and the last moving reading. */
    class Context(
        /** The pair into this point lies inside a frozen run. */
        val frozen: Boolean,
        /** The run's opener ([frozen]), or this point when it may open one (a confirmed fast reading), else null. */
        val opener: TrackPointEntity?,
        /** Time of the latest confident moving reading at or before this point since the last interruption. */
        val lastMovingTs: Long,
        /** That reading's speed (0 when none). */
        val lastMovingMps: Float = 0f,
        /** The fastest confident reading within [EVIDENCE_MILLIS] before the latest one, and its time (a car braking into a
         *  hole reads slow last; its approach speed bounds the hole's travel time). */
        val peakMovingTs: Long = Long.MIN_VALUE,
        val peakMovingMps: Float = 0f,
    ) {
        /** Fastest confident reading within [EVIDENCE_MILLIS] before [ts], 0 when none. */
        fun speedBefore(ts: Long): Double =
            when {
                peakMovingTs >= ts - EVIDENCE_MILLIS -> peakMovingMps.toDouble()
                lastMovingTs >= ts - EVIDENCE_MILLIS -> lastMovingMps.toDouble()
                else -> 0.0
            }
    }

    /** Contexts of every point of [points] (one trip, ts-ascending). */
    fun contexts(points: List<TrackPointEntity>): List<Context> {
        val result = ArrayList<Context>(points.size)
        for (i in points.indices) result += next(points.getOrNull(i - 1), result.lastOrNull(), points[i])
        return result
    }

    /** Context of [point], the one after [previous] (null at a trip's first point) whose context is [before]. */
    fun next(
        previous: TrackPointEntity?,
        before: Context?,
        point: TrackPointEntity,
    ): Context {
        val confident = isConfidentMove(point)
        val speed = if (confident) point.speedMps!! else 0f
        if (previous == null || before == null || isInterruption(previous.segment, point.segment)) {
            val ts = if (confident) point.ts else Long.MIN_VALUE
            return Context(false, null, ts, speed, ts, speed)
        }
        val lastMoving = if (confident) point.ts else before.lastMovingTs
        val lastSpeed = if (confident) speed else before.lastMovingMps
        val newPeak = confident && (speed >= before.peakMovingMps || before.peakMovingTs < point.ts - EVIDENCE_MILLIS)
        val peakTs = if (newPeak) point.ts else before.peakMovingTs
        val peakSpeed = if (newPeak) speed else before.peakMovingMps
        val opener = before.opener
        if (opener != null && (if (before.frozen) continuesRun(opener, point) else opensRun(opener, point))) {
            return Context(true, opener, lastMoving, lastSpeed, peakTs, peakSpeed)
        }
        val canOpen = point.takeIf { confident && confirmedFast(previous, it) }
        return Context(false, canOpen, lastMoving, lastSpeed, peakTs, peakSpeed)
    }

    /**
     * Distance and moving time credited to the pair (`points[index - 1]`, `points[index]`) when it is a hole crossed while
     * moving (see the class doc), else null (the pair keeps the ordinary rules). [contextOf] gives a point's [Context] by
     * index; [chordMeters] is the straight line between the two drawn ends.
     */
    fun credit(
        points: List<TrackPointEntity>,
        index: Int,
        contextOf: (Int) -> Context,
        chordMeters: Double,
    ): TripTotals? {
        val a = points[index - 1]
        val b = points[index]
        val before = contextOf(index - 1)
        if (contextOf(index).frozen || isInterruption(a.segment, b.segment)) return null
        val startTs = if (before.frozen) before.opener!!.ts else a.ts
        val span = b.ts - startTs
        val hole = (a.segment != b.segment || before.frozen) && span > MAX_MOVING_GAP_MILLIS && span <= MAX_SPAN_MILLIS
        if (!hole || chordMeters < MIN_SPEED_MPS * span / 1000.0) return null
        if (chordMeters <= 2.0 * hypot(a.accuracyMeters?.toDouble() ?: 0.0, b.accuracyMeters?.toDouble() ?: 0.0)) return null
        val speedBefore = before.speedBefore(a.ts)
        val speedAfter = movingAfter(points, index)
        if (!before.frozen && speedBefore == 0.0 && speedAfter == 0.0) return null
        if (before.frozen) return TripTotals(chordMeters, span)
        val travelMillis = (TRAVEL_CHORD_FACTOR * chordMeters / maxOf(speedBefore, speedAfter) * 1000.0).toLong()
        return TripTotals(chordMeters, minOf(span, travelMillis))
    }

    /** The straight line between two drawn ends, through the plausibility gate of every stored distance. */
    fun chordMeters(
        a: TrackPointEntity,
        aLat: Double,
        aLon: Double,
        b: TrackPointEntity,
        bLat: Double,
        bLon: Double,
    ): Double = Geo.plausibleDistanceMeters(aLat, aLon, a.ts, bLat, bLon, b.ts)

    /** A reading of [MOVING_READING_MPS] or more that exceeds its own speed accuracy. */
    fun isConfidentMove(point: TrackPointEntity): Boolean {
        val speed = point.speedMps ?: return false
        return speed >= MOVING_READING_MPS && speed > (point.speedAccuracyMps ?: 0f)
    }

    /** Fastest confident moving reading within [EVIDENCE_MILLIS] after the hole in its segment, 0 when none. */
    private fun movingAfter(
        points: List<TrackPointEntity>,
        index: Int,
    ): Double {
        val first = points[index]
        var fastest = 0.0
        var j = index
        while (j < points.size && points[j].segment == first.segment && points[j].ts - first.ts <= EVIDENCE_MILLIS) {
            if (isConfidentMove(points[j])) fastest = maxOf(fastest, points[j].speedMps!!.toDouble())
            j++
        }
        return fastest
    }

    /** [point]'s reading is confirmed by the pair into it: the chord implies half of it, or [previous] reads as fast. */
    private fun confirmedFast(
        previous: TrackPointEntity,
        point: TrackPointEntity,
    ): Boolean {
        val floor = 0.5 * reliableSpeed(point)
        val seconds = (point.ts - previous.ts) / 1000.0
        if (seconds <= 0.0) return false
        val implied = Geo.haversineMeters(previous.lat, previous.lon, point.lat, point.lon) / seconds
        return implied >= floor || (previous.speedMps ?: 0f) >= floor
    }

    private fun reliableSpeed(point: TrackPointEntity): Double = ((point.speedMps ?: 0f) - (point.speedAccuracyMps ?: 0f)).toDouble()

    /** A still reading after [opener] closer than any stop from its speed allows. */
    private fun opensRun(
        opener: TrackPointEntity,
        point: TrackPointEntity,
    ): Boolean {
        val speed = point.speedMps ?: return false
        if (speed > STILL_READING_MPS) return false
        val v = reliableSpeed(opener)
        val stoppingDistance = v * v / (2.0 * MAX_DECELERATION_MPS2)
        return distance(opener, point) + accuracies(opener, point) < stoppingDistance
    }

    private fun continuesRun(
        opener: TrackPointEntity,
        point: TrackPointEntity,
    ): Boolean {
        val speed = point.speedMps
        if (speed != null && speed > STILL_READING_MPS) return false
        if (point.ts - opener.ts > MAX_SPAN_MILLIS) return false
        return distance(opener, point) <= maxOf(MIN_FROZEN_RADIUS_METERS, 2.0 * accuracies(opener, point))
    }

    private fun distance(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ): Double = Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon)

    private fun accuracies(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ): Double = hypot(a.accuracyMeters?.toDouble() ?: 0.0, b.accuracyMeters?.toDouble() ?: 0.0)
}
