package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity

/**
 * [SmoothedTotals] of a trip that grows one stored point at a time, maintained incrementally for
 * the recorder's live figures (notification, Record screen, Stats overlay), so that the distance
 * and moving time shown while recording are the ones [com.personaltrack.recording.TripFinalizer]
 * stores at stop, at a per-fix cost bounded by a time window instead of the trip length.
 *
 * **Frozen prefix.** A pair whose later point is at least [FREEZE_AGE_MILLIS] older than the newest
 * point is *frozen*: its contribution is added to a running total and never recomputed. The rest
 * (the tail) is re-smoothed on every [append] by [RobustTrackSmoother.smoothTail], whose own overlap
 * gives the first tail point nearly the history a full smoothing would. Past 60 s a smoothed point
 * moves by at most 0.25 m when later fixes arrive, so the frozen total and a one-shot
 * [SmoothedTotals.of] of the same points agree to well under 1 % (`LiveSmoothedTotalsTest`,
 * `PipelineEvaluationTest`).
 *
 * **Stops.** Each tail collapses a long stillness to its own window's mean, so two windows of one
 * stop put it a few decimetres apart and every frozen pair would count that shift. A step inside a long
 * stillness is a resting pair ([SmoothedTotals.restingPairs]) in the stored figure too, so the live
 * value does not grow during a stop (`LiveTotalsIndoorStopTest`).
 *
 * **Memory.** Only the tail, the overlap history smoothTail reads and the context the bearing tally
 * still needs ([BearingTally.neededFromTs]) are kept, trimmed after every append: a few hundred points
 * at 1 Hz, whatever the trip length.
 *
 * **Bearing verdict.** Each tail judges the bearing stream on the counts of the whole history before
 * its window plus its own ([BearingTally]), as the stored figure's full smoothing judges the trip.
 *
 * **Edits.** Stored points only grow at the end, except for the auto-pause purge (a suffix deleted)
 * and a service restart; both call [reset] with the points as they now stand, which costs one full
 * smoothing.
 *
 * Not thread-safe: owned by [com.personaltrack.recording.TrackPointProcessor].
 */
class LiveSmoothedTotals {
    /** Overlap history, then the unfrozen tail from [firstUnfrozen] on; ts-ascending. */
    private val buffer = ArrayList<TrackPointEntity>()
    private var firstUnfrozen = 0

    private var frozenDistance = 0.0
    private var frozenMoving = 0L

    /** Smoothed position of `buffer[firstUnfrozen - 1]`, the last frozen point, as frozen. */
    private var frozenLat = 0.0
    private var frozenLon = 0.0
    private var frozenHeading: Float? = null
    private var frozenSpeed = 0.0

    /** Whether a stored point of the trip carried a Doppler speed ([SmoothedTotals.carriesDoppler]). */
    private var dopplerKnown = false

    /** The bearing counts of the history before each tail's window ([BearingTally]). */
    private val tally = BearingTally()

    var distanceMeters: Double = 0.0
        private set

    var movingTimeMillis: Long = 0L
        private set

    /** Points currently held (overlap history and tail): bounded by a time window, not the trip. */
    internal val bufferedPoints: Int
        get() = buffer.size

    /** Starts over from [points] (one trip, ts-ascending), e.g. those left after a purge. */
    fun reset(points: List<TrackPointEntity>) {
        buffer.clear()
        firstUnfrozen = 0
        frozenDistance = 0.0
        frozenHeading = null
        frozenSpeed = 0.0
        tally.reset()
        frozenMoving = 0L
        distanceMeters = 0.0
        movingTimeMillis = 0L
        dopplerKnown = SmoothedTotals.carriesDoppler(points)
        if (points.isEmpty()) return
        val track = RobustTrackSmoother.smooth(points)
        val cutoff = points.last().ts - FREEZE_AGE_MILLIS
        // The newest point is never older than the cutoff, so at least one point stays unfrozen.
        var unfrozen = 0
        while (points[unfrozen].ts <= cutoff) unfrozen++
        val resting = SmoothedTotals.restingPairs(points, track)
        val stopped = ShortStops.pairs(points, 0)
        for (i in 1 until points.size) {
            val pairDistance =
                SmoothedTotals.pairDistanceMeters(
                    points[i - 1],
                    track.lat[i - 1],
                    track.lon[i - 1],
                    track.headingDeg(i - 1),
                    points[i],
                    track.lat[i],
                    track.lon[i],
                    track.headingDeg(i),
                )
            val moving =
                SmoothedTotals.pairMovingMillis(
                    points[i - 1],
                    points[i],
                    pairDistance,
                    resting[i] || stopped[i],
                    track.speedMps[i - 1],
                    track.speedMps[i],
                    dopplerKnown,
                )
            val distance = SmoothedTotals.countedDistance(pairDistance, resting[i])
            if (i < unfrozen) {
                frozenDistance += distance
                frozenMoving += moving
            }
            distanceMeters += distance
            movingTimeMillis += moving
        }
        if (unfrozen > 0) {
            frozenLat = track.lat[unfrozen - 1]
            frozenLon = track.lon[unfrozen - 1]
            frozenHeading = track.headingDeg(unfrozen - 1)
            frozenSpeed = track.speedMps[unfrozen - 1]
        }
        val windowStart = RobustTrackSmoother.tailWindowStart(points, unfrozen)
        tally.advance(points, windowStart)
        val historyStart = RobustTrackSmoother.tailHistoryStart(points, unfrozen)
        val keepFrom = minOf(historyStart, unfrozen - 1, firstAtOrAfter(points, tally.neededFromTs)).coerceAtLeast(0)
        buffer.addAll(points.subList(keepFrom, points.size))
        firstUnfrozen = unfrozen - keepFrom
    }

    /** Adds the newest stored [point] (ts after every point already seen) and refreshes the totals. */
    fun append(point: TrackPointEntity) {
        buffer.add(point)
        dopplerKnown = dopplerKnown || point.speedMps != null
        val track = RobustTrackSmoother.smoothTail(buffer, firstUnfrozen, tally)
        val cutoff = point.ts - FREEZE_AGE_MILLIS
        var tailDistance = 0.0
        var tailMoving = 0L
        var freezing = true
        var newlyFrozen = 0
        val resting = SmoothedTotals.restingPairs(buffer, track)
        val stopped = ShortStops.pairs(buffer, firstUnfrozen)
        for (k in 0 until track.size) {
            val i = firstUnfrozen + k
            var distance = 0.0
            var moving = 0L
            if (i > 0) {
                val previousLat = if (k == 0) frozenLat else track.lat[k - 1]
                val previousLon = if (k == 0) frozenLon else track.lon[k - 1]
                val previousHeading = if (k == 0) frozenHeading else track.headingDeg(k - 1)
                val previousSpeed = if (k == 0) frozenSpeed else track.speedMps[k - 1]
                val pairDistance =
                    SmoothedTotals.pairDistanceMeters(
                        buffer[i - 1],
                        previousLat,
                        previousLon,
                        previousHeading,
                        buffer[i],
                        track.lat[k],
                        track.lon[k],
                        track.headingDeg(k),
                    )
                val pairResting = resting[i - firstUnfrozen]
                moving =
                    SmoothedTotals.pairMovingMillis(
                        buffer[i - 1],
                        buffer[i],
                        pairDistance,
                        pairResting || stopped[i - firstUnfrozen],
                        previousSpeed,
                        track.speedMps[k],
                        dopplerKnown,
                    )
                distance = SmoothedTotals.countedDistance(pairDistance, pairResting)
            }
            freezing = freezing && buffer[i].ts <= cutoff
            if (freezing) {
                frozenDistance += distance
                frozenMoving += moving
                frozenLat = track.lat[k]
                frozenLon = track.lon[k]
                frozenHeading = track.headingDeg(k)
                frozenSpeed = track.speedMps[k]
                newlyFrozen++
            } else {
                tailDistance += distance
                tailMoving += moving
            }
        }
        distanceMeters = frozenDistance + tailDistance
        movingTimeMillis = frozenMoving + tailMoving
        firstUnfrozen += newlyFrozen
        trimHistory()
    }

    /**
     * Drops the history no future [RobustTrackSmoother.smoothTail] call can read: its window and stop context
     * ([RobustTrackSmoother.tailHistoryStart]) only move forward as [firstUnfrozen] does. The last frozen point always stays,
     * since the next pair starts from it.
     */
    private fun trimHistory() {
        if (firstUnfrozen >= buffer.size) return
        val keepFrom =
            minOf(
                RobustTrackSmoother.tailHistoryStart(buffer, firstUnfrozen),
                firstUnfrozen - 1,
                firstAtOrAfter(buffer, tally.neededFromTs),
            )
        if (keepFrom <= 0) return
        buffer.subList(0, keepFrom).clear()
        firstUnfrozen -= keepFrom
    }

    private fun firstAtOrAfter(
        points: List<TrackPointEntity>,
        ts: Long,
    ): Int {
        var index = 0
        while (index < points.size && points[index].ts < ts) index++
        return index
    }

    companion object {
        /** Same horizon as the live drawing ([com.personaltrack.stats.LiveTrackPresenter.FREEZE_AGE_MILLIS]):
         *  past it a smoothed point is final to within 0.25 m. */
        const val FREEZE_AGE_MILLIS = 60_000L
    }
}
