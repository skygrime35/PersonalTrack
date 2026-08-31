package com.personaltrack.data.trips

import com.personaltrack.core.Geo
import com.personaltrack.core.groupConsecutiveBySegment
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity

/**
 * Recomputes a trip's distance, moving time and start/end timestamps from its current points.
 * Shared by GPX import, split and crop so the three operations never drift apart.
 */
object TripMetrics {
    /** Same "gap too long to count as moving" bound [com.personaltrack.stats.StatsEngine] applies
     *  via [com.personaltrack.stats.StatsEngine.pointAttributions] — see that function's own doc. */
    internal const val MAX_MOVING_GAP_MILLIS = 60_000L

    suspend fun recomputeTripMetrics(
        tripDao: TripDao,
        tripId: Long,
    ) {
        val trip = tripDao.getTrip(tripId) ?: return
        val points = tripDao.getPoints(tripId)
        tripDao.updateTrip(recompute(trip, points))
    }

    /**
     * Pure variant of [recomputeTripMetrics]: same distance/moving-time/start-end recompute, but
     * over an in-memory [points] list instead of a fresh DB read — lets a caller that already holds
     * the full point set (e.g. [com.personaltrack.data.gpx.GpxImporter], right after inserting it)
     * recompute without re-reading everything it just wrote back out of the database.
     */
    fun recompute(
        trip: TripEntity,
        points: List<TrackPointEntity>,
    ): TripEntity {
        if (points.isEmpty()) {
            return trip.copy(distanceMeters = 0.0, movingTimeMillis = 0)
        }
        var distance = 0.0
        var movingTime = 0L
        groupConsecutiveBySegment(points).forEach { segment ->
            segment.zipWithNext().forEach { (a, b) ->
                // Plausibility-gated (see Geo.plausibleDistanceMeters's own doc): this recompute backs
                // every point-set edit (GPX import, split, crop, merge) — a single corrupted point
                // (e.g. a stray near-(0,0) GPX fix) must not inject an absurd distance into the trip's
                // stored total, which would then contaminate records/"biggest day" — the "1400 km"
                // bug, seen on real device data.
                distance += Geo.plausibleDistanceMeters(a.lat, a.lon, a.ts, b.lat, b.lon, b.ts)
                val delta = b.ts - a.ts
                if (delta in 0..MAX_MOVING_GAP_MILLIS) movingTime += delta
            }
        }
        return trip.copy(
            distanceMeters = distance,
            movingTimeMillis = movingTime,
            startTs = points.first().ts,
            endTs = points.last().ts,
        )
    }
}
