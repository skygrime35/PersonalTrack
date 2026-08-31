package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.core.groupConsecutiveBySegment
import com.personaltrack.core.movingTimeContributionMillis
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
        // groupConsecutiveBySegment (core/TrackSegments.kt) is shared with
        // com.personaltrack.data.trips.TripMetrics — same splitting, so a resumed trip's points span
        // two runs (old session, new session) separated by whatever gap elapsed between them, and
        // distance/moving time both stop at that boundary instead of counting the jump. Moving time is
        // also gap-filtered the same way TripMetrics is, via the shared movingTimeContributionMillis
        // (core/TrackSegments.kt) — a resumed trip's finalize() and a later recompute() (split/crop/
        // merge/heal) now agree on the trip's moving time instead of diverging.
        groupConsecutiveBySegment(points).forEach { segment ->
            segment.zipWithNext().forEach { (a, b) ->
                // Plausibility-gated (see Geo.plausibleDistanceMeters's own doc): a single corrupted
                // stored point must not inject an absurd distance into this trip's finalized total —
                // the "biggest day: 1400 km" bug, seen on real device data.
                distanceMeters += Geo.plausibleDistanceMeters(a.lat, a.lon, a.ts, b.lat, b.lon, b.ts)
                movingTimeMillis += movingTimeContributionMillis(b.ts - a.ts)
            }
        }
        return Result(endTs, distanceMeters, movingTimeMillis)
    }
}
