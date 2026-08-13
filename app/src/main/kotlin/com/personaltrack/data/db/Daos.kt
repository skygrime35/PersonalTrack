package com.personaltrack.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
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

    @Query("SELECT * FROM track_points WHERE tripId = :tripId ORDER BY ts ASC")
    suspend fun getPoints(tripId: Long): List<TrackPointEntity>

    @Query("SELECT * FROM track_points WHERE tripId = :tripId ORDER BY ts ASC")
    fun observePoints(tripId: Long): Flow<List<TrackPointEntity>>

    @Query("SELECT * FROM track_points ORDER BY ts ASC")
    suspend fun getAllPoints(): List<TrackPointEntity>

    @Query("SELECT * FROM track_points WHERE ts BETWEEN :fromTs AND :toTs ORDER BY ts ASC")
    suspend fun getPointsBetween(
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

    @Query("SELECT COUNT(*) FROM track_points WHERE tripId = :tripId")
    suspend fun countPoints(tripId: Long): Int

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

@Dao
interface CorridorChunkDao {
    /** Idempotent insert: returns -1 on a `chunkKey` conflict instead of throwing. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun tryInsert(entity: CorridorChunkEntity): Long

    @Query("SELECT * FROM corridor_chunks WHERE chunkKey = :key")
    suspend fun getByKey(key: String): CorridorChunkEntity?

    @Query("UPDATE corridor_chunks SET lastTraversedTs = :ts WHERE id = :id")
    suspend fun touchLastTraversed(
        id: Long,
        ts: Long,
    )

    @Query("SELECT * FROM corridor_chunks WHERE state IN ('QUEUED','FAILED') ORDER BY createdTs ASC")
    suspend fun getDrainable(): List<CorridorChunkEntity>

    @Query("UPDATE corridor_chunks SET state = :state WHERE id = :id")
    suspend fun updateState(
        id: Long,
        state: CorridorChunkState,
    )

    @Query("UPDATE corridor_chunks SET state = :state, demSizeBytes = :dem, vectorSizeBytes = :vector WHERE id = :id")
    suspend fun updateResult(
        id: Long,
        state: CorridorChunkState,
        dem: Long,
        vector: Long,
    )

    @Query("UPDATE corridor_chunks SET attempts = attempts + 1, lastAttemptTs = :ts WHERE id = :id")
    suspend fun incrementAttempts(
        id: Long,
        ts: Long,
    )

    @Query("UPDATE corridor_chunks SET state = 'QUEUED' WHERE state = 'DOWNLOADING'")
    suspend fun resetStuckDownloadingToQueued()

    @Query("SELECT COALESCE(SUM(demSizeBytes + vectorSizeBytes), 0) FROM corridor_chunks WHERE state = 'READY'")
    suspend fun totalReadyBytes(): Long

    @Query("SELECT * FROM corridor_chunks WHERE state = 'READY' ORDER BY lastTraversedTs ASC LIMIT 1")
    suspend fun oldestReady(): CorridorChunkEntity?

    @Query("DELETE FROM corridor_chunks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM corridor_chunks ORDER BY createdTs DESC")
    fun observeAll(): Flow<List<CorridorChunkEntity>>
}
