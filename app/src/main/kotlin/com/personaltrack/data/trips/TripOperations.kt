package com.personaltrack.data.trips

import android.content.Context
import com.personaltrack.core.INTERRUPTION_SEGMENT_STEP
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

    /**
     * Deletes the trip, its points, its waypoints and the media files those waypoints reference.
     * A constant number of DB calls regardless of waypoint count W (previously 1 + 3·W: one
     * `getMediaForWaypoint`/`deleteMediaForWaypoint`/`delete` trio per waypoint).
     */
    suspend fun deleteTrip(id: Long) {
        waypointDao.getMediaForTrip(id).forEach { media ->
            File(context.filesDir, media.path).delete()
        }
        waypointDao.deleteMediaForTrip(id)
        waypointDao.deleteWaypointsForTrip(id)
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
     * Resolves [ids] to their existing [TripEntity] rows, sorted chronologically by
     * [TripEntity.startTs] — the "oldest trip is the merge target" / "preview lists trips
     * oldest-first" rule both [mergeTrips] and
     * [com.personaltrack.ui.history.HistoryViewModel.openMergePreview] need, previously duplicated
     * in each (the latter also paid N sequential [TripDao.getTrip] calls where this pays one batch
     * [TripDao.getTripsByIds] call). Ids that don't resolve to an existing trip are silently
     * dropped; callers decide what "fewer than 2 resolved" means for them.
     */
    suspend fun resolveForMerge(ids: Collection<Long>): List<TripEntity> = tripDao.getTripsByIds(ids.toSet()).sortedBy { it.startTs }

    /**
     * Merges [ids] into a single trip: a chronological concatenation (by `startTs`), not a blind
     * union. The oldest trip is kept as the target — its id and name survive — and every other
     * trip's points/waypoints are reparented onto it, then the source trip rows are deleted.
     *
     * Each reparented trip's points get their `segment` shifted past the target's current max
     * segment by [INTERRUPTION_SEGMENT_STEP] before the move, so the join is an interruption: [TripMetrics] never counts it
     * as travelled distance unless the two trips are at most 60 s apart (see
     * [SmoothedTotals][com.personaltrack.stats.smoothing.SmoothedTotals]); the map draws the merged trip
     * continuous, a straight line across the join (see `continuousLineOf` in `map/TrackGeometry.kt`).
     *
     * Returns the target trip id, or null if fewer than 2 of [ids] resolve to an existing trip
     * (nothing to merge).
     */
    suspend fun mergeTrips(ids: List<Long>): Long? {
        val ordered = resolveForMerge(ids)
        if (ordered.size < 2) return null

        val target = ordered.first()
        ordered.drop(1).forEach { source ->
            val offset = tripDao.maxSegment(target.id) + INTERRUPTION_SEGMENT_STEP
            tripDao.reassignAllPoints(source.id, target.id, offset)
            waypointDao.reassignToTrip(source.id, target.id)
            tripDao.deleteTrip(source.id)
        }
        TripMetrics.recomputeTripMetrics(tripDao, target.id)
        return target.id
    }
}
