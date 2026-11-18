package com.personaltrack.data.trips

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.stats.smoothing.SmoothedTotals
import com.personaltrack.core.MAX_MOVING_GAP_MILLIS as CORE_MAX_MOVING_GAP_MILLIS

/**
 * Recomputes a trip's distance, moving time and start/end timestamps from its current points.
 * Shared by GPX import, split, crop and merge so the operations never drift apart, and by
 * [com.personaltrack.stats.HudAggregationCalculator]. Distance and moving time are [SmoothedTotals]:
 * the definition [com.personaltrack.recording.TripFinalizer] applies at stop (ADR 0006), so an edited
 * trip is measured the way a freshly recorded one is. Only an operation recomputes: a trip nobody
 * edits keeps the figures it was stored with.
 */
object TripMetrics {
    /** Re-exported for callers that referred to it here before it moved to core/TrackSegments.kt
     *  (now the single canonical definition, shared with [com.personaltrack.recording.TripFinalizer]
     *  and [com.personaltrack.stats.StatsEngine] — see its own doc there). */
    internal const val MAX_MOVING_GAP_MILLIS = CORE_MAX_MOVING_GAP_MILLIS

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
        val totals = SmoothedTotals.of(points)
        return trip.copy(
            distanceMeters = totals.distanceMeters,
            movingTimeMillis = totals.movingTimeMillis,
            startTs = points.first().ts,
            endTs = points.last().ts,
        )
    }
}
