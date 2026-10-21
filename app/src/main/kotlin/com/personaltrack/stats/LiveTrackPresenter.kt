package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.smoothing.BearingTally
import com.personaltrack.stats.smoothing.RobustTrackSmoother

/**
 * One presentation of the trip being recorded, shared by every live screen.
 *
 * [recorded] is what figures are computed from (the recorded geometry, altitudes above MSL — see
 * [TrackPresenter.mslCorrected]); [drawn] is what a map draws: [recorded] itself with the smoothing
 * toggle off, otherwise its smoothed counterpart as maintained by [LiveTrackPresenter]. Both are
 * immutable snapshots, index-aligned with the stored points. A drawn point that is not smoothed (the
 * raw view, or a fix appended between two re-smoothings) carries no bearing
 * ([TrackPresenter.straight]): only a smoothed heading curves the line.
 */
data class LiveTrack(
    val tripId: Long?,
    val recorded: List<TrackPointEntity>,
    val drawn: List<TrackPointEntity>,
) {
    companion object {
        /** Nothing is recording. */
        val NONE = LiveTrack(tripId = null, recorded = emptyList(), drawn = emptyList())
    }
}

/**
 * [TrackPresenter] for a trip that grows by a point every few seconds, done incrementally so the
 * per-update work is bounded by a time window instead of the trip length, and so a line already
 * drawn stops moving once it is old enough.
 *
 * **Why.** Re-smoothing the whole trip on every new fix (what 0.19 did, once per consumer and per
 * second) costs O(n) per tick, and RTS smoothing revises the recent past each time a point is
 * appended: the replay measured already-drawn points moving by up to 21 m per tick, which reads as
 * small jumps all along the line. The same replay showed that a point older than 60 s moves by at
 * most 0.3 m when later data arrives, so freezing it loses nothing visible.
 *
 * **How.**
 * - A smoothed point whose `ts` is at least [FREEZE_AGE_MILLIS] older than the newest point is
 *   *frozen*: kept as it is and never recomputed.
 * - Only the tail after the frozen prefix is re-smoothed, by [RobustTrackSmoother.smoothTail]: it
 *   re-runs the smoother over 60 s (at least 10 points) of already-frozen history first, so the
 *   first tail point lands where the frozen line leads, and discards those re-smoothed values.
 * - Re-smoothing runs at most once per [RESMOOTH_INTERVAL_MILLIS]. In between, new points are
 *   appended to the drawn tail unsmoothed (altitude-corrected, bearing dropped), so the line keeps
 *   reaching the live position dot every second; the next re-smoothing replaces them.
 * - Stored points only ever grow at the end, except for the auto-pause purge, which deletes a
 *   suffix. A change anywhere in points already seen truncates both the frozen prefix and the
 *   corrected list to what is still valid, then re-smooths immediately, throttle or not.
 *
 * Per update: the altitude correction runs on new points only, the smoother on at most the points of
 * the last `FREEZE_AGE_MILLIS + RESMOOTH_INTERVAL_MILLIS` plus its own overlap. The
 * emitted lists are fresh copies (n references, no per-point work): consumers keep them while this
 * instance mutates its own buffers.
 *
 * Not thread-safe. One instance per feed, kept across that feed's collections so a screen coming back
 * finds the frozen prefix still there (see [com.personaltrack.data.trips.LiveTrackFeed]).
 */
class LiveTrackPresenter(
    /** [TrackPresenter.mslCorrected] in production; injectable so tests can count the work done. */
    private val mslCorrected: (List<TrackPointEntity>) -> List<TrackPointEntity>,
    /** The bearing counts of the history before each tail's window ([BearingTally]), reset with the
     *  presentation. */
    private val bearingTally: BearingTally = BearingTally(),
    /** The points from the given index on, smoothed ([RobustTrackSmoother.smoothTail], the bearing
     *  stream judged with [bearingTally]); injectable so tests can count the work done. */
    private val smoothTail: (List<TrackPointEntity>, Int) -> List<TrackPointEntity> = { points, from ->
        RobustTrackSmoother.smoothTail(points, from, bearingTally).applyTo(points)
    },
) {
    private var tripId: Long? = null
    private var smoothed = false
    private var lastInput: List<TrackPointEntity> = emptyList()

    /** Index-aligned with [lastInput]: altitude-corrected, geometry untouched. */
    private val recorded = ArrayList<TrackPointEntity>()

    /** Index-aligned with [recorded], bearings dropped ([TrackPresenter.straight]): the raw view's drawing. */
    private val straight = ArrayList<TrackPointEntity>()

    /** Smoothed points that will never be recomputed: indices `[0, frozen.size)`. */
    private val frozen = ArrayList<TrackPointEntity>()

    /** Drawn points for indices `[frozen.size, lastInput.size)`: last smoothed tail plus raw appends. */
    private val tail = ArrayList<TrackPointEntity>()

    /** Null until the first re-smoothing of the current trip and mode. */
    private var lastResmoothMillis: Long? = null

    /** A stored suffix was purged since the last re-smoothing: the next [update] re-smooths at once. */
    private var editPending = false

    /**
     * The presentation of [points] (one trip, ts-ascending, as `TripDao.observePoints` emits them)
     * for [tripId]. [nowMillis] is any monotonic clock; it only drives the re-smoothing throttle.
     */
    fun update(
        tripId: Long?,
        points: List<TrackPointEntity>,
        smoothed: Boolean,
        nowMillis: Long,
    ): LiveTrack {
        if (!ingest(tripId, points, smoothed)) return LiveTrack.NONE
        val recordedSnapshot = recorded.toList()
        if (!smoothed) return LiveTrack(tripId, recordedSnapshot, straight.toList())

        if (resmoothDue(nowMillis)) {
            resmoothTail(nowMillis)
        } else {
            tail.addAll(straight.subList(frozen.size + tail.size, straight.size))
        }
        val drawn =
            ArrayList<TrackPointEntity>(frozen.size + tail.size).apply {
                addAll(frozen)
                addAll(tail)
            }
        return LiveTrack(tripId, recordedSnapshot, drawn)
    }

    /**
     * What to draw while the [update] that follows with the same arguments smooths a long tail: the
     * frozen prefix, then the stored fixes after it, straight (altitude-corrected, bearings dropped,
     * like a fix appended between two re-smoothings). Costs no smoothing, and the corrections it
     * makes are the ones that [update] then reuses. Null when that [update] would be cheap anyway:
     * smoothing off, no re-smoothing due, or fewer than [PREVIEW_MIN_POINTS] points to re-smooth.
     *
     * The long tail only happens when the frozen prefix is missing: the first presentation of a trip
     * (a cold start in the middle of a long recording) or right after the smoothing toggle.
     */
    fun preview(
        tripId: Long?,
        points: List<TrackPointEntity>,
        smoothed: Boolean,
        nowMillis: Long,
    ): LiveTrack? {
        if (!ingest(tripId, points, smoothed) || !smoothed || !resmoothDue(nowMillis)) return null
        if (recorded.size - frozen.size < PREVIEW_MIN_POINTS) return null
        val drawn =
            ArrayList<TrackPointEntity>(straight.size).apply {
                addAll(frozen)
                addAll(straight.subList(frozen.size, straight.size))
            }
        return LiveTrack(tripId, recorded.toList(), drawn)
    }

    /**
     * Brings [recorded] and [straight] up to [points], resetting on a new trip or mode; false when
     * nothing is recording. Only points past the unchanged prefix are corrected; a purged suffix also
     * truncates the frozen prefix and marks a re-smoothing as due.
     */
    private fun ingest(
        tripId: Long?,
        points: List<TrackPointEntity>,
        smoothed: Boolean,
    ): Boolean {
        if (tripId != this.tripId || smoothed != this.smoothed) reset(tripId, smoothed)
        if (tripId == null) return false
        val previousSize = lastInput.size
        val unchanged = unchangedPrefixLength(lastInput, points)
        truncate(recorded, unchanged)
        truncate(straight, unchanged)
        recorded.addAll(mslCorrected(points.subList(unchanged, points.size)))
        straight.addAll(TrackPresenter.straight(recorded.subList(straight.size, recorded.size)))
        lastInput = points
        if (unchanged < previousSize) {
            editPending = true
            bearingTally.reset()
            truncate(frozen, unchanged)
        }
        return true
    }

    private fun resmoothDue(nowMillis: Long): Boolean {
        val lastRun = lastResmoothMillis
        return editPending || lastRun == null || nowMillis - lastRun >= RESMOOTH_INTERVAL_MILLIS
    }

    /** Re-smooths everything after the frozen prefix, then freezes what aged out. */
    private fun resmoothTail(nowMillis: Long) {
        tail.clear()
        lastResmoothMillis = nowMillis
        editPending = false
        if (recorded.isEmpty()) return
        val cutoffTs = recorded.last().ts - FREEZE_AGE_MILLIS
        for (point in smoothTail(recorded, frozen.size)) {
            if (tail.isEmpty() && point.ts <= cutoffTs) frozen.add(point) else tail.add(point)
        }
    }

    private fun reset(
        tripId: Long?,
        smoothed: Boolean,
    ) {
        this.tripId = tripId
        this.smoothed = smoothed
        lastInput = emptyList()
        recorded.clear()
        straight.clear()
        frozen.clear()
        tail.clear()
        lastResmoothMillis = null
        editPending = false
        bearingTally.reset()
    }

    private fun truncate(
        list: ArrayList<TrackPointEntity>,
        size: Int,
    ) {
        if (list.size > size) list.subList(size, list.size).clear()
    }

    /**
     * How many leading points of [current] are still the ones [previous] held. Room re-emits the whole
     * list on every insert, so the common case is a pure extension, recognised by the last previously
     * seen point still sitting at its index (points only ever grow at the end or lose a suffix; ids are
     * never reused). Anything else falls back to a linear scan.
     */
    private fun unchangedPrefixLength(
        previous: List<TrackPointEntity>,
        current: List<TrackPointEntity>,
    ): Int {
        if (previous.isEmpty()) return 0
        if (current.size >= previous.size && current[previous.size - 1] == previous[previous.size - 1]) return previous.size
        var index = 0
        val limit = minOf(previous.size, current.size)
        while (index < limit && current[index] == previous[index]) index++
        return index
    }

    companion object {
        /** A smoothed point this much older than the newest point is frozen: past 60 s it moves by at
         *  most 0.25 m when later fixes arrive (robust smoother evaluation). Same horizon as the live
         *  totals ([com.personaltrack.stats.smoothing.LiveSmoothedTotals.FREEZE_AGE_MILLIS]). */
        const val FREEZE_AGE_MILLIS = 60_000L

        /** Floor between two re-smoothings of the tail; new points are appended raw in between. */
        const val RESMOOTH_INTERVAL_MILLIS = 5_000L

        /** From this many points to re-smooth, [preview] offers the straight track first: a few hundred
         *  milliseconds of smoothing on a phone, the most a first trace should wait for. */
        const val PREVIEW_MIN_POINTS = 2_000
    }
}
