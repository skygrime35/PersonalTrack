package com.personaltrack.data.trips

import android.content.Context
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.data.db.WaypointDao
import java.io.File

/**
 * Trip-level edits (must-haves #3, #7): rename, delete, split, crop. Every operation that
 * changes the point set finishes by recomputing distance/moving time via [TripMetrics].
 */
class TripOperations(
    private val tripDao: TripDao,
    private val waypointDao: WaypointDao,
    private val context: Context,
) {
    suspend fun rename(
        id: Long,
        name: String?,
    ) {
        tripDao.renameTrip(id, name)
    }

    /** Deletes the trip, its points, its waypoints and the media files those waypoints reference. */
    suspend fun deleteTrip(id: Long) {
        waypointDao.getForTrip(id).forEach { waypoint ->
            waypointDao.getMediaForWaypoint(waypoint.id).forEach { media ->
                File(context.filesDir, media.path).delete()
            }
            waypointDao.deleteMediaForWaypoint(waypoint.id)
            waypointDao.delete(waypoint)
        }
        tripDao.deleteTripWithPoints(id)
    }

    /**
     * Splits [tripId] at [atTs]: points with ts >= atTs move to a brand-new trip. Returns the new
     * trip id, or null if the split point leaves either side empty (nothing to split).
     */
    suspend fun split(
        tripId: Long,
        atTs: Long,
    ): Long? {
        val trip = tripDao.getTrip(tripId) ?: return null
        val points = tripDao.getPoints(tripId)
        val hasBefore = points.any { it.ts < atTs }
        val hasAfter = points.any { it.ts >= atTs }
        if (!hasBefore || !hasAfter) return null

        val originalName = trip.name ?: TripNaming.defaultName(trip.startTs)
        val newTripId =
            tripDao.insertTrip(
                TripEntity(name = "$originalName (2)", startTs = atTs, state = TripState.COMPLETED),
            )
        tripDao.reassignPointsFrom(tripId, atTs, newTripId)
        TripMetrics.recomputeTripMetrics(tripDao, tripId)
        TripMetrics.recomputeTripMetrics(tripDao, newTripId)
        return newTripId
    }

    /** Drops points before [beforeTs]. Refuses (returns false) if fewer than 2 points would remain. */
    suspend fun cropStart(
        tripId: Long,
        beforeTs: Long,
    ): Boolean {
        val remaining = tripDao.getPoints(tripId).count { it.ts >= beforeTs }
        if (remaining < 2) return false
        tripDao.deletePointsBefore(tripId, beforeTs)
        TripMetrics.recomputeTripMetrics(tripDao, tripId)
        return true
    }

    /** Drops points after [afterTs]. Refuses (returns false) if fewer than 2 points would remain. */
    suspend fun cropEnd(
        tripId: Long,
        afterTs: Long,
    ): Boolean {
        val remaining = tripDao.getPoints(tripId).count { it.ts <= afterTs }
        if (remaining < 2) return false
        tripDao.deletePointsAfter(tripId, afterTs)
        TripMetrics.recomputeTripMetrics(tripDao, tripId)
        return true
    }

    /**
     * Merges [ids] into a single trip: a chronological concatenation (by `startTs`), not a blind
     * union. The oldest trip is kept as the target — its id and name survive — and every other
     * trip's points/waypoints are reparented onto it, then the source trip rows are deleted.
     *
     * Each reparented trip's points get their `segment` shifted past the target's current max
     * segment before the move, so [TrackRenderer][com.personaltrack.map.TrackRenderer] (which
     * only connects consecutive points sharing a segment) never draws a straight line across the
     * join, and [TripMetrics] never counts that join as travelled distance/time.
     *
     * Returns the target trip id, or null if fewer than 2 of [ids] resolve to an existing trip
     * (nothing to merge).
     */
    suspend fun mergeTrips(ids: List<Long>): Long? {
        val trips = ids.mapNotNull { tripDao.getTrip(it) }
        if (trips.size < 2) return null

        val ordered = trips.sortedBy { it.startTs }
        val target = ordered.first()
        ordered.drop(1).forEach { source ->
            val offset = tripDao.maxSegment(target.id) + 1
            tripDao.reassignAllPoints(source.id, target.id, offset)
            waypointDao.reassignToTrip(source.id, target.id)
            tripDao.deleteTrip(source.id)
        }
        TripMetrics.recomputeTripMetrics(tripDao, target.id)
        return target.id
    }
}
