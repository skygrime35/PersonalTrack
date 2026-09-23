package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.smoothing.SmoothedTotals

/**
 * Pure trip finalization: derives endTs/distance/movingTime from the points actually stored for
 * a trip. Used both for a normal stop() and for recovering a trip left RECORDING by a crash/reboot
 * (no live service state to rely on, only what made it to the database).
 *
 * Distance and moving time are [SmoothedTotals] of the stored points: read off the robust smoothed
 * geometry, segment-scoped and plausibility-gated, the same definition
 * [com.personaltrack.data.trips.TripMetrics] applies after a split/crop/merge and
 * [TrackPointProcessor] maintains live, so the figure shown while recording is the one stored here.
 */
object TripFinalizer {
    data class Result(
        val endTs: Long,
        val distanceMeters: Double,
        val movingTimeMillis: Long,
    )

    fun finalize(
        startTs: Long,
        points: List<TrackPointEntity>,
    ): Result {
        val totals = SmoothedTotals.of(points)
        return Result(points.lastOrNull()?.ts ?: startTs, totals.distanceMeters, totals.movingTimeMillis)
    }
}
