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
