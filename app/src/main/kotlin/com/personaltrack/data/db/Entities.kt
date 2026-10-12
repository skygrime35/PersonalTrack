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
 * A recorded GPS fix. `segment` increments after every auto-pause or GPS gap (and at the resume or
 * merge of a trip): distance and moving time do not count a long hole, the smoother restarts there,
 * and the GPX export writes one `trkseg` per segment. The map draws a trip continuous across segments.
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
    val verticalAccuracyMeters: Float? = null,
    val speedAccuracyMps: Float? = null,
    val bearingDeg: Float? = null,
    /** Nearest barometer sample (0.19.x ultra mode only). No barometer is sampled since 0.20.0: always
     *  null for new rows, the column kept because a schema never downgrades. */
    val pressureHpa: Float? = null,
    /** `Location.getProvider()` of the fix: "fused", the only source since 0.20.0 (0.19.x rows may
     *  also read "gps"). */
    val provider: String? = null,
)

/** A user-marked point of interest: name + note, taken mid-trip or standalone. Media (photos/videos) live in [WaypointMediaEntity]. */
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
    /** Pin color as `#RRGGBB`/`#AARRGGBB`; null falls back to the theme's default pin color. */
    val colorHex: String? = null,
    /** Pin shape, used unless [emoji] overrides it. */
    val shape: WaypointShape = WaypointShape.CIRCLE,
    /** When non-null, replaces [shape] at display time with this emoji glyph. */
    val emoji: String? = null,
)

enum class WaypointShape { CIRCLE, SQUARE, TRIANGLE, DIAMOND, STAR }

/** One media item attached to a waypoint. [path] is relative to filesDir (photos/... or videos/...). */
@Entity(tableName = "waypoint_media", indices = [Index("waypointId")])
data class WaypointMediaEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val waypointId: Long,
    val type: WaypointMediaType,
    val path: String,
    val title: String = "",
    val description: String = "",
    /** Capture order within the waypoint (0-based). */
    val sortOrder: Int = 0,
)

enum class WaypointMediaType { PHOTO, VIDEO }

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
