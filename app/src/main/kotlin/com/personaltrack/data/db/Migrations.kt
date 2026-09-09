package com.personaltrack.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * First Room migration of the project.
 *
 * Splits `offline_areas` content into two independent pieces: the native MapLibre base-map
 * region (pre-existing, still tracked by [OfflineAreaEntity.state]) and an optional Terrarium
 * DEM (relief) download, tracked by its own `terrainState`/`terrainSizeBytes`/`demMaxZoom`
 * columns. Every area that already exists on a device only ever had a base-map, so it becomes
 * `includeBaseMap = true, includeTerrain = false` with no DEM state.
 */
val MIGRATION_1_2 =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE offline_areas ADD COLUMN includeBaseMap INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE offline_areas ADD COLUMN includeTerrain INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE offline_areas ADD COLUMN terrainState TEXT")
            db.execSQL("ALTER TABLE offline_areas ADD COLUMN terrainSizeBytes INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE offline_areas ADD COLUMN demMaxZoom INTEGER")
        }
    }

/**
 * Adds the `corridor_chunks` table for the corridor 3D chunk prefetch feature. Purely additive:
 * no `ALTER` on `offline_areas` — the two tables have structurally separate storage accounting
 * (corridor eviction never touches `offline_areas` and vice versa).
 */
val MIGRATION_2_3 =
    object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `corridor_chunks` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`chunkKey` TEXT NOT NULL, " +
                    "`gridZ` INTEGER NOT NULL, " +
                    "`gridX` INTEGER NOT NULL, " +
                    "`gridY` INTEGER NOT NULL, " +
                    "`state` TEXT NOT NULL, " +
                    "`sourceTripIds` TEXT, " +
                    "`demSizeBytes` INTEGER NOT NULL, " +
                    "`vectorSizeBytes` INTEGER NOT NULL, " +
                    "`lastTraversedTs` INTEGER NOT NULL, " +
                    "`createdTs` INTEGER NOT NULL, " +
                    "`attempts` INTEGER NOT NULL, " +
                    "`lastAttemptTs` INTEGER)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_corridor_chunks_chunkKey` ON `corridor_chunks` (`chunkKey`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_corridor_chunks_state` ON `corridor_chunks` (`state`)",
            )
        }
    }

/**
 * Drops `corridor_chunks`: the corridor 3D-terrain prefetch feature (True-3D screen + its chunk
 * downloads) was removed — parked at git tag `terrain3d-v0.4.0`, see `AGENTS/terrain3d-parked.md`.
 * `offline_areas` is untouched; the two tables were always structurally separate storage.
 */
val MIGRATION_3_4 =
    object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP TABLE IF EXISTS `corridor_chunks`")
        }
    }

/**
 * Waypoints move from a single [WaypointEntity.photoPath] column to N media items
 * ([WaypointMediaEntity]: photos and videos, each with its own title/description/order). Any
 * existing photo is carried over as one `waypoint_media` row (`type = 'PHOTO'`, `sortOrder = 0`),
 * then `photoPath` is dropped from `waypoints` via the standard SQLite recreate-copy-drop dance
 * (no native `DROP COLUMN` on the SQLite versions this app targets).
 */
val MIGRATION_4_5 =
    object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `waypoint_media` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`waypointId` INTEGER NOT NULL, `type` TEXT NOT NULL, `path` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                    "`description` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_waypoint_media_waypointId` ON `waypoint_media` (`waypointId`)",
            )

            db.execSQL(
                "INSERT INTO waypoint_media (waypointId, type, path, title, description, sortOrder) " +
                    "SELECT id, 'PHOTO', photoPath, '', '', 0 FROM waypoints WHERE photoPath IS NOT NULL",
            )

            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `waypoints_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`tripId` INTEGER, `ts` INTEGER NOT NULL, `lat` REAL NOT NULL, `lon` REAL NOT NULL, " +
                    "`name` TEXT NOT NULL, `note` TEXT NOT NULL)",
            )
            db.execSQL(
                "INSERT INTO waypoints_new (id, tripId, ts, lat, lon, name, note) " +
                    "SELECT id, tripId, ts, lat, lon, name, note FROM waypoints",
            )
            db.execSQL("DROP TABLE waypoints")
            db.execSQL("ALTER TABLE waypoints_new RENAME TO waypoints")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_waypoints_tripId` ON `waypoints` (`tripId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_waypoints_ts` ON `waypoints` (`ts`)")
        }
    }

/**
 * Adds pin customization to `waypoints`: an optional [WaypointEntity.colorHex] override, a
 * [WaypointEntity.shape] (defaults to `CIRCLE`, matching every pre-existing pin), and an optional
 * [WaypointEntity.emoji] that replaces the shape at display time when set. Purely additive.
 */
val MIGRATION_5_6 =
    object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE waypoints ADD COLUMN colorHex TEXT")
            db.execSQL("ALTER TABLE waypoints ADD COLUMN shape TEXT NOT NULL DEFAULT 'CIRCLE'")
            db.execSQL("ALTER TABLE waypoints ADD COLUMN emoji TEXT")
        }
    }

/**
 * Adds tracking-precision columns to `track_points` for the tracking-precision programme:
 * [TrackPointEntity.verticalAccuracyMeters], [TrackPointEntity.speedAccuracyMps],
 * [TrackPointEntity.bearingDeg], [TrackPointEntity.pressureHpa] (nearest barometer sample, ultra
 * mode only) and [TrackPointEntity.provider] ("fused" or "gps"). Purely additive; every
 * pre-existing row reads back null for all five, matching the entity's defaults.
 */
val MIGRATION_6_7 =
    object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE track_points ADD COLUMN verticalAccuracyMeters REAL")
            db.execSQL("ALTER TABLE track_points ADD COLUMN speedAccuracyMps REAL")
            db.execSQL("ALTER TABLE track_points ADD COLUMN bearingDeg REAL")
            db.execSQL("ALTER TABLE track_points ADD COLUMN pressureHpa REAL")
            db.execSQL("ALTER TABLE track_points ADD COLUMN provider TEXT")
        }
    }
