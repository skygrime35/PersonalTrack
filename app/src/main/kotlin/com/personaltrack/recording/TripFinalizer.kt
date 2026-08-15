package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity

/**
 * Pure trip finalization: derives endTs/distance/movingTime from the points actually stored for
 * a trip. Used both for a normal stop() and for recovering a trip left RECORDING by a crash/reboot
 * (no live service state to rely on, only what made it to the database).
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
        val endTs = points.lastOrNull()?.ts ?: startTs
        var distanceMeters = 0.0
        var movingTimeMillis = 0L
        groupConsecutiveBySegment(points).forEach { segment ->
            segment.zipWithNext().forEach { (a, b) ->
                // Plausibility-gated (see Geo.plausibleDistanceMeters's own doc): a single corrupted
                // stored point must not inject an absurd distance into this trip's finalized total —
                // the "biggest day: 1400 km" bug, seen on real device data.
                distanceMeters += Geo.plausibleDistanceMeters(a.lat, a.lon, a.ts, b.lat, b.lon, b.ts)
                movingTimeMillis += b.ts - a.ts
            }
        }
        return Result(endTs, distanceMeters, movingTimeMillis)
    }

    /** Splits points already ordered by ts into contiguous runs sharing the same `segment` value —
     *  same grouping as [com.personaltrack.data.trips.TripMetrics]'s private helper of the same name,
     *  reimplemented locally rather than shared so this package's pure engines stay independent of
     *  data/trips. A resumed trip's points span two runs (old session, new session) separated by
     *  whatever gap elapsed in between; distance and moving time must both stop at that boundary
     *  instead of counting the jump between the old trip's last fix and the resumed session's first.
     */
    private fun groupConsecutiveBySegment(points: List<TrackPointEntity>): List<List<TrackPointEntity>> {
        val groups = mutableListOf<MutableList<TrackPointEntity>>()
        for (point in points) {
            val current = groups.lastOrNull()
            if (current != null && current.last().segment == point.segment) {
                current.add(point)
            } else {
                groups.add(mutableListOf(point))
            }
        }
        return groups
    }
}
