package com.personaltrack.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TripDao {
    @Insert
    suspend fun insertTrip(trip: TripEntity): Long

    @Update
    suspend fun updateTrip(trip: TripEntity)

    @Query("SELECT * FROM trips WHERE id = :id")
    suspend fun getTrip(id: Long): TripEntity?

    /** Batch counterpart of [getTrip] for an explicit id set — backs
     *  [com.personaltrack.data.trips.TripOperations.resolveForMerge], replacing what used to be N
     *  sequential [getTrip] lookups. Ids that don't resolve to a trip are silently absent from the result. */
    @Query("SELECT * FROM trips WHERE id IN (:ids)")
    suspend fun getTripsByIds(ids: Set<Long>): List<TripEntity>

    @Query("SELECT * FROM trips WHERE id = :id")
    fun observeTrip(id: Long): Flow<TripEntity?>

    @Query("SELECT * FROM trips WHERE state = 'RECORDING' LIMIT 1")
    suspend fun getActiveTrip(): TripEntity?

    @Query("SELECT * FROM trips WHERE state = 'RECORDING' LIMIT 1")
    fun observeActiveTrip(): Flow<TripEntity?>

    @Query("SELECT * FROM trips WHERE state = 'COMPLETED' ORDER BY startTs DESC")
    fun observeCompletedTrips(): Flow<List<TripEntity>>

    @Query("SELECT * FROM trips WHERE state = 'COMPLETED' ORDER BY startTs DESC")
    suspend fun getCompletedTrips(): List<TripEntity>

    @Query("DELETE FROM trips WHERE id = :id")
    suspend fun deleteTrip(id: Long)

    @Query("UPDATE trips SET name = :name WHERE id = :id")
    suspend fun renameTrip(
        id: Long,
        name: String?,
    )

    @Insert
    suspend fun insertPoint(point: TrackPointEntity): Long

    @Insert
    suspend fun insertPoints(points: List<TrackPointEntity>)

    /** The recorder's only write path for a fix: inserts [point] only while its trip is still RECORDING,
     *  checked in the same transaction, so a trip finalized meanwhile (user stop, orphan recovery) never
     *  receives a point its stored totals did not count. False when refused. */
    @Transaction
    suspend fun insertPointIfRecording(point: TrackPointEntity): Boolean {
        if (getTrip(point.tripId)?.state != TripState.RECORDING) return false
        insertPoint(point)
        return true
    }

    /** Finalizes trip [id] in one transaction with the point read [finalize] derives it from, and only
     *  while it is still RECORDING: a point insert lands either before (counted) or after (refused by
     *  [insertPointIfRecording]), never in between. False when the trip is absent or already COMPLETED. */
    @Transaction
    suspend fun completeRecordingTrip(
        id: Long,
        finalize: (TripEntity, List<TrackPointEntity>) -> TripEntity,
    ): Boolean {
        val trip = getTrip(id)?.takeIf { it.state == TripState.RECORDING } ?: return false
        updateTrip(finalize(trip, getPoints(id)).copy(state = TripState.COMPLETED))
        return true
    }

    /** The recorder's only retroactive purge: deletes the points of [tripId] after [afterTs] only while the
     *  trip is still RECORDING, checked in the same transaction as the delete, so a trip finalized meanwhile
     *  (user stop, orphan recovery) keeps the points its stored totals were computed from. False when refused. */
    @Transaction
    suspend fun purgePointsAfterIfRecording(
        tripId: Long,
        afterTs: Long,
    ): Boolean {
        if (getTrip(tripId)?.state != TripState.RECORDING) return false
        deletePointsAfter(tripId, afterTs)
        return true
    }

    @Query("SELECT * FROM track_points WHERE tripId = :tripId ORDER BY ts ASC")
    suspend fun getPoints(tripId: Long): List<TrackPointEntity>

    @Query("SELECT * FROM track_points WHERE tripId = :tripId ORDER BY ts ASC")
    fun observePoints(tripId: Long): Flow<List<TrackPointEntity>>

    @Query("SELECT * FROM track_points ORDER BY ts ASC")
    suspend fun getAllPoints(): List<TrackPointEntity>

    /** Most recent fix across every trip — backs [com.personaltrack.ui.map.GlobalMapViewModel.lastKnownTrackPoint]'s
     *  "center on me" fallback with a single indexed lookup instead of [getAllPoints] plus an in-memory `maxByOrNull`. */
    @Query("SELECT * FROM track_points ORDER BY ts DESC LIMIT 1")
    suspend fun getLastPoint(): TrackPointEntity?

    /** Points of an explicit set of trips (the merge preview). */
    @Query("SELECT * FROM track_points WHERE tripId IN (:tripIds) ORDER BY ts ASC")
    suspend fun getPointsForTrips(tripIds: Set<Long>): List<TrackPointEntity>

    /** Every trip with stored points, as a [TripSpan], oldest first: the global map's "all time" load. */
    @Query(
        "SELECT tripId, COUNT(*) AS count, MIN(ts) AS firstTs, MAX(ts) AS lastTs FROM track_points " +
            "GROUP BY tripId ORDER BY firstTs, tripId",
    )
    suspend fun getTripSpans(): List<TripSpan>

    /** [getTripSpans] restricted to the points between [fromTs] and [toTs]: a trip crossing a bound is cut there. */
    @Query(
        "SELECT tripId, COUNT(*) AS count, MIN(ts) AS firstTs, MAX(ts) AS lastTs FROM track_points " +
            "WHERE ts BETWEEN :fromTs AND :toTs GROUP BY tripId ORDER BY firstTs, tripId",
    )
    suspend fun getTripSpansBetween(
        fromTs: Long,
        toTs: Long,
    ): List<TripSpan>

    /** [getTripSpans] restricted to [tripIds] (the global map's trip selection). */
    @Query(
        "SELECT tripId, COUNT(*) AS count, MIN(ts) AS firstTs, MAX(ts) AS lastTs FROM track_points " +
            "WHERE tripId IN (:tripIds) GROUP BY tripId ORDER BY firstTs, tripId",
    )
    suspend fun getTripSpansOf(tripIds: Set<Long>): List<TripSpan>

    /** One trip's points between two timestamps, both included: a [TripSpan]'s points. */
    @Query("SELECT * FROM track_points WHERE tripId = :tripId AND ts BETWEEN :fromTs AND :toTs ORDER BY ts ASC")
    suspend fun getPointsOfTripBetween(
        tripId: Long,
        fromTs: Long,
        toTs: Long,
    ): List<TrackPointEntity>

    @Query("DELETE FROM track_points WHERE tripId = :tripId")
    suspend fun deletePointsOfTrip(tripId: Long)

    @Query("DELETE FROM track_points WHERE tripId = :tripId AND ts < :beforeTs")
    suspend fun deletePointsBefore(
        tripId: Long,
        beforeTs: Long,
    )

    @Query("DELETE FROM track_points WHERE tripId = :tripId AND ts > :afterTs")
    suspend fun deletePointsAfter(
        tripId: Long,
        afterTs: Long,
    )

    @Query("UPDATE track_points SET tripId = :newTripId WHERE tripId = :tripId AND ts >= :fromTs")
    suspend fun reassignPointsFrom(
        tripId: Long,
        fromTs: Long,
        newTripId: Long,
    )

    @Query("SELECT COALESCE(MAX(segment), -1) FROM track_points WHERE tripId = :tripId")
    suspend fun maxSegment(tripId: Long): Int

    @Query("UPDATE track_points SET tripId = :dstTripId, segment = segment + :segmentOffset WHERE tripId = :srcTripId")
    suspend fun reassignAllPoints(
        srcTripId: Long,
        dstTripId: Long,
        segmentOffset: Int,
    )

    @Transaction
    suspend fun deleteTripWithPoints(id: Long) {
        deletePointsOfTrip(id)
        deleteTrip(id)
    }
}

@Dao
interface WaypointDao {
    @Insert
    suspend fun insert(waypoint: WaypointEntity): Long

    @Update
    suspend fun update(waypoint: WaypointEntity)

    @Delete
    suspend fun delete(waypoint: WaypointEntity)

    @Query("SELECT * FROM waypoints WHERE id = :id")
    suspend fun get(id: Long): WaypointEntity?

    @Query("SELECT * FROM waypoints ORDER BY ts DESC")
    fun observeAll(): Flow<List<WaypointEntity>>

    @Query("SELECT * FROM waypoints ORDER BY ts DESC")
    suspend fun getAll(): List<WaypointEntity>

    @Query("SELECT * FROM waypoints WHERE tripId = :tripId ORDER BY ts ASC")
    suspend fun getForTrip(tripId: Long): List<WaypointEntity>

    @Query("SELECT * FROM waypoints WHERE tripId = :tripId ORDER BY ts ASC")
    fun observeForTrip(tripId: Long): Flow<List<WaypointEntity>>

    @Query("UPDATE waypoints SET tripId = :dstTripId WHERE tripId = :srcTripId")
    suspend fun reassignToTrip(
        srcTripId: Long,
        dstTripId: Long,
    )

    @Insert
    suspend fun insertMedia(media: List<WaypointMediaEntity>)

    @Update
    suspend fun updateMedia(media: WaypointMediaEntity)

    @Delete
    suspend fun deleteMedia(media: WaypointMediaEntity)

    @Query("SELECT * FROM waypoint_media WHERE waypointId = :waypointId ORDER BY sortOrder ASC")
    suspend fun getMediaForWaypoint(waypointId: Long): List<WaypointMediaEntity>

    @Query("DELETE FROM waypoint_media WHERE waypointId = :waypointId")
    suspend fun deleteMediaForWaypoint(waypointId: Long)

    /** Every media row belonging to a waypoint of [tripId], for
     *  [com.personaltrack.data.trips.TripOperations.deleteTrip] to resolve local file paths to
     *  delete — batched instead of one `getMediaForWaypoint` call per waypoint. */
    @Query(
        "SELECT waypoint_media.* FROM waypoint_media " +
            "INNER JOIN waypoints ON waypoint_media.waypointId = waypoints.id " +
            "WHERE waypoints.tripId = :tripId",
    )
    suspend fun getMediaForTrip(tripId: Long): List<WaypointMediaEntity>

    /** Batch counterpart of [deleteMediaForWaypoint] for every waypoint of [tripId]. */
    @Query(
        "DELETE FROM waypoint_media WHERE waypointId IN " +
            "(SELECT id FROM waypoints WHERE tripId = :tripId)",
    )
    suspend fun deleteMediaForTrip(tripId: Long)

    /** Batch counterpart of [delete] for every waypoint of [tripId]. */
    @Query("DELETE FROM waypoints WHERE tripId = :tripId")
    suspend fun deleteWaypointsForTrip(tripId: Long)

    /** Inserts [waypoint] then its [media] (each stamped with the resulting waypoint id), atomically. */
    @Transaction
    suspend fun insertWithMedia(
        waypoint: WaypointEntity,
        media: List<WaypointMediaEntity>,
    ): Long {
        val id = insert(waypoint)
        if (media.isNotEmpty()) {
            insertMedia(media.map { it.copy(waypointId = id) })
        }
        return id
    }

    /**
     * Edits a waypoint atomically: updates [waypoint] itself, inserts [newMedia] (already stamped
     * with [WaypointEntity.id] and id=0), updates [updatedMedia] in place, and deletes [removedMedia]
     * rows. The caller is responsible for deleting the underlying files of [removedMedia] — this only
     * touches the database.
     */
    @Transaction
    suspend fun updateWithMedia(
        waypoint: WaypointEntity,
        newMedia: List<WaypointMediaEntity>,
        updatedMedia: List<WaypointMediaEntity>,
        removedMedia: List<WaypointMediaEntity>,
    ) {
        update(waypoint)
        if (newMedia.isNotEmpty()) {
            insertMedia(newMedia)
        }
        updatedMedia.forEach { updateMedia(it) }
        removedMedia.forEach { deleteMedia(it) }
    }

    /**
     * Deletes [waypoint] and all its `waypoint_media` rows atomically. The caller is responsible
     * for deleting the underlying media files — this only touches the database.
     */
    @Transaction
    suspend fun deleteWithMedia(waypoint: WaypointEntity) {
        deleteMediaForWaypoint(waypoint.id)
        delete(waypoint)
    }
}

@Dao
interface OfflineAreaDao {
    @Insert
    suspend fun insert(area: OfflineAreaEntity): Long

    @Update
    suspend fun update(area: OfflineAreaEntity)

    @Query("DELETE FROM offline_areas WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM offline_areas WHERE id = :id")
    suspend fun get(id: Long): OfflineAreaEntity?

    @Query("SELECT * FROM offline_areas ORDER BY createdTs DESC")
    fun observeAll(): Flow<List<OfflineAreaEntity>>

    @Query("SELECT * FROM offline_areas ORDER BY createdTs DESC")
    suspend fun getAll(): List<OfflineAreaEntity>

    @Query("UPDATE offline_areas SET terrainState = :state WHERE id = :id")
    suspend fun updateTerrainState(
        id: Long,
        state: OfflineAreaState?,
    )

    @Query("UPDATE offline_areas SET terrainState = :state, terrainSizeBytes = :sizeBytes WHERE id = :id")
    suspend fun updateTerrainResult(
        id: Long,
        state: OfflineAreaState,
        sizeBytes: Long,
    )

    @Query("UPDATE offline_areas SET includeTerrain = 1, terrainState = :state, demMaxZoom = :demMaxZoom WHERE id = :id")
    suspend fun enableTerrain(
        id: Long,
        state: OfflineAreaState,
        demMaxZoom: Int,
    )

    @Query("UPDATE offline_areas SET state = :state WHERE id = :id")
    suspend fun updateBaseState(
        id: Long,
        state: OfflineAreaState,
    )
}
