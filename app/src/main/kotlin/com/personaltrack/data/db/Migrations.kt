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
