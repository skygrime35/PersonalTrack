package com.personaltrack.data.trips

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao

/**
 * Recomputes a trip's distance, moving time and start/end timestamps from its current points.
 * Shared by GPX import, split and crop so the three operations never drift apart.
 */
object TripMetrics {
    private const val MAX_MOVING_GAP_MILLIS = 60_000L

    suspend fun recomputeTripMetrics(
        tripDao: TripDao,
        tripId: Long,
    ) {
        val trip = tripDao.getTrip(tripId) ?: return
        val points = tripDao.getPoints(tripId)
        if (points.isEmpty()) {
            tripDao.updateTrip(trip.copy(distanceMeters = 0.0, movingTimeMillis = 0))
            return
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
        tripDao.updateTrip(
            trip.copy(
                distanceMeters = distance,
                movingTimeMillis = movingTime,
                startTs = points.first().ts,
                endTs = points.last().ts,
            ),
        )
    }

    /** Splits points already ordered by ts into contiguous runs sharing the same `segment` value. */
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
