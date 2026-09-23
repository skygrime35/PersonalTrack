package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity

/**
 * One presentation of the trip being recorded, shared by every live screen.
 *
 * [recorded] is what figures are computed from (the recorded geometry, altitudes above MSL — see
 * [TrackPresenter.mslCorrected]); [drawn] is what a map draws: [recorded] itself with the smoothing
 * toggle off, otherwise its smoothed counterpart as maintained by [LiveTrackPresenter]. Both are
 * immutable snapshots, index-aligned with the stored points.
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
 * - Only the tail after the frozen prefix is re-smoothed, and the smoother is run from
 *   [OVERLAP_POINTS] points before the junction: those already-frozen points warm the filter up on
 *   the same data the frozen values were computed from, so the first tail point lands where the
 *   frozen line leads (the per-step memory of the filter decays geometrically, well below a
 *   centimetre after 30 steps at every accuracy the recorder accepts). Their re-smoothed values are
 *   discarded.
 * - Re-smoothing runs at most once per [RESMOOTH_INTERVAL_MILLIS]. In between, new points are
 *   appended to the drawn tail unsmoothed (altitude-corrected only), so the line keeps reaching the
 *   live position dot every second; the next re-smoothing replaces them.
 * - Stored points only ever grow at the end, except for the auto-pause purge, which deletes a
 *   suffix. A change anywhere in points already seen truncates both the frozen prefix and the
 *   corrected list to what is still valid, then re-smooths immediately, throttle or not.
 *
 * Per update: the altitude correction runs on new points only, the smoother on at most
 * `OVERLAP_POINTS` + the points of the last `FREEZE_AGE_MILLIS + RESMOOTH_INTERVAL_MILLIS`. The
 * emitted lists are fresh copies (n references, no per-point work): consumers keep them while this
 * instance mutates its own buffers.
 *
 * Not thread-safe; one instance per collection (see [com.personaltrack.data.trips.LiveTrackFeed]).
 */
class LiveTrackPresenter(
    /** [TrackPresenter.mslCorrected] in production; injectable so tests can count the work done. */
    private val mslCorrected: (List<TrackPointEntity>) -> List<TrackPointEntity>,
    private val smooth: (List<TrackPointEntity>) -> List<TrackPointEntity> = TrackSmoother::smooth,
) {
    private var tripId: Long? = null
    private var smoothed = false
    private var lastInput: List<TrackPointEntity> = emptyList()

    /** Index-aligned with [lastInput]: altitude-corrected, geometry untouched. */
    private val recorded = ArrayList<TrackPointEntity>()

    /** Smoothed points that will never be recomputed: indices `[0, frozen.size)`. */
    private val frozen = ArrayList<TrackPointEntity>()

    /** Drawn points for indices `[frozen.size, lastInput.size)`: last smoothed tail plus raw appends. */
    private val tail = ArrayList<TrackPointEntity>()

    /** Null until the first re-smoothing of the current trip and mode. */
    private var lastResmoothMillis: Long? = null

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
        if (tripId != this.tripId || smoothed != this.smoothed) reset(tripId, smoothed)
        if (tripId == null) return LiveTrack.NONE

        val previousSize = lastInput.size
        val unchanged = unchangedPrefixLength(lastInput, points)
        truncate(recorded, unchanged)
        recorded.addAll(mslCorrected(points.subList(unchanged, points.size)))
        lastInput = points
        val recordedSnapshot = recorded.toList()
        if (!smoothed) return LiveTrack(tripId, recordedSnapshot, recordedSnapshot)

        val edited = unchanged < previousSize
        truncate(frozen, unchanged)
        val lastRun = lastResmoothMillis
        if (edited || lastRun == null || nowMillis - lastRun >= RESMOOTH_INTERVAL_MILLIS) {
            resmoothTail(nowMillis)
        } else {
            tail.addAll(recorded.subList(frozen.size + tail.size, recorded.size))
        }
        val drawn =
            ArrayList<TrackPointEntity>(frozen.size + tail.size).apply {
                addAll(frozen)
                addAll(tail)
            }
        return LiveTrack(tripId, recordedSnapshot, drawn)
    }

    /** Re-smooths everything after the frozen prefix (plus the overlap), then freezes what aged out. */
    private fun resmoothTail(nowMillis: Long) {
        tail.clear()
        lastResmoothMillis = nowMillis
        if (recorded.isEmpty()) return
        val junction = frozen.size
        val windowStart = maxOf(0, junction - OVERLAP_POINTS)
        val window = smooth(recorded.subList(windowStart, recorded.size))
        val cutoffTs = recorded.last().ts - FREEZE_AGE_MILLIS
        for (index in junction - windowStart until window.size) {
            val point = window[index]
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
        frozen.clear()
        tail.clear()
        lastResmoothMillis = null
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
        /** A smoothed point this much older than the newest point is frozen: past 60 s the replay
         *  measured at most 0.3 m of later revision, in every scenario. */
        const val FREEZE_AGE_MILLIS = 60_000L

        /** Floor between two re-smoothings of the tail; new points are appended raw in between. */
        const val RESMOOTH_INTERVAL_MILLIS = 5_000L

        /** Already-frozen points the smoother is re-run over, so the tail joins the frozen line. */
        const val OVERLAP_POINTS = 30
    }
}
