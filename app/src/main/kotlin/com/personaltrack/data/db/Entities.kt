package com.personaltrack.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One trip = everything between tile ON and tile OFF (splittable afterwards).
 * All timestamps are epoch millis (UTC). Distances in meters.
 */
@Entity(tableName = "trips")
data class TripEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String? = null,
    val startTs: Long,
    val endTs: Long? = null,
    val distanceMeters: Double = 0.0,
    val movingTimeMillis: Long = 0,
    /** RECORDING while the session is live; COMPLETED once the tile is toggled off. */
    val state: TripState = TripState.RECORDING,
)

enum class TripState { RECORDING, COMPLETED }

/**
 * A recorded GPS fix. `segment` increments after every auto-pause or GPS gap so
 * the UI draws disconnected polylines instead of straight lines across gaps.
 */
@Entity(
    tableName = "track_points",
    indices = [Index("tripId"), Index("ts")],
)
data class TrackPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long,
    val ts: Long,
    val lat: Double,
    val lon: Double,
    val altitude: Double? = null,
    val accuracyMeters: Float? = null,
    val speedMps: Float? = null,
    val segment: Int = 0,
)

/** A user-marked point of interest: name + note + optional photo, taken mid-trip or standalone. */
@Entity(
    tableName = "waypoints",
    indices = [Index("tripId"), Index("ts")],
)
data class WaypointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long? = null,
    val ts: Long,
    val lat: Double,
    val lon: Double,
    val name: String = "",
    val note: String = "",
    /** Path relative to the app's files dir (photos/...), null when no photo. */
    val photoPath: String? = null,
)

/** A downloaded offline map area — either a predefined pack or a custom framed bbox. */
@Entity(tableName = "offline_areas")
data class OfflineAreaEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val kind: OfflineAreaKind,
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
    val minZoom: Int,
    val maxZoom: Int,
    val sizeBytes: Long = 0,
    /** Path (relative to files dir) of the map data file, or region identifier. */
    val filePath: String? = null,
    val state: OfflineAreaState = OfflineAreaState.DOWNLOADING,
    val createdTs: Long,
    /** True when this area includes the native MapLibre base-map region. [state] tracks it. */
    val includeBaseMap: Boolean = true,
    /** True when this area includes Terrarium DEM tiles in the local DEM store. */
    val includeTerrain: Boolean = false,
    /** State of the DEM content; null while [includeTerrain] is false. */
    val terrainState: OfflineAreaState? = null,
    val terrainSizeBytes: Long = 0,
    /** Max DEM zoom actually downloaded; null when the area has no terrain. */
    val demMaxZoom: Int? = null,
)

enum class OfflineAreaKind { PACK, CUSTOM }

enum class OfflineAreaState { DOWNLOADING, READY, FAILED }

/**
 * A prefetched terrain/vector-tile chunk on the corridor grid — one XYZ tile at a fixed
 * `gridZ` covering the whole chunk's DEM (z0..corridorDemMaxZoom) and vector (z0..14) content.
 * Structurally separate from [OfflineAreaEntity]: corridor storage accounting and eviction never
 * touch `offline_areas`, and vice versa.
 */
@Entity(
    tableName = "corridor_chunks",
    indices = [Index("chunkKey", unique = true), Index("state")],
)
data class CorridorChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** "c/{gridZ}/{gridX}/{gridY}" — unique. */
    val chunkKey: String,
    val gridZ: Int,
    val gridX: Long,
    val gridY: Long,
    val state: CorridorChunkState = CorridorChunkState.QUEUED,
    /** JSON array of trip ids that touched this chunk — diagnostic only. */
    val sourceTripIds: String? = null,
    val demSizeBytes: Long = 0,
    val vectorSizeBytes: Long = 0,
    val lastTraversedTs: Long,
    val createdTs: Long,
    val attempts: Int = 0,
    val lastAttemptTs: Long? = null,
)

enum class CorridorChunkState { QUEUED, DOWNLOADING, READY, FAILED }
