package com.personaltrack.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper

/** Shared filename used by every migration test's [androidx.sqlite.db.SupportSQLiteOpenHelper]. */
internal const val MIGRATION_TEST_DB = "migration-test.db"

internal fun tableNames(db: SupportSQLiteDatabase): Set<String> {
    val names = mutableSetOf<String>()
    db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
        val nameIdx = cursor.getColumnIndexOrThrow("name")
        while (cursor.moveToNext()) {
            names.add(cursor.getString(nameIdx))
        }
    }
    return names
}

internal fun indexNames(
    db: SupportSQLiteDatabase,
    table: String,
): Set<String> {
    val names = mutableSetOf<String>()
    db.query("PRAGMA index_list(`$table`)").use { cursor ->
        val nameIdx = cursor.getColumnIndexOrThrow("name")
        while (cursor.moveToNext()) {
            names.add(cursor.getString(nameIdx))
        }
    }
    return names
}

internal fun tableInfoColumnNames(
    db: SupportSQLiteDatabase,
    table: String,
): Set<String> {
    val names = mutableSetOf<String>()
    db.query("PRAGMA table_info(`$table`)").use { cursor ->
        val nameIdx = cursor.getColumnIndexOrThrow("name")
        while (cursor.moveToNext()) {
            names.add(cursor.getString(nameIdx))
        }
    }
    return names
}

internal fun tableInfoColumnNames(db: SupportSQLiteDatabase): Set<String> = tableInfoColumnNames(db, "offline_areas")

/** Creates the `offline_areas` table exactly as captured in `app/schemas/.../1.json`. */
internal object V1Callback : SupportSQLiteOpenHelper.Callback(1) {
    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `offline_areas` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `kind` TEXT NOT NULL, `minLat` REAL NOT NULL, `minLon` REAL NOT NULL, " +
                "`maxLat` REAL NOT NULL, `maxLon` REAL NOT NULL, `minZoom` INTEGER NOT NULL, " +
                "`maxZoom` INTEGER NOT NULL, `sizeBytes` INTEGER NOT NULL, `filePath` TEXT, " +
                "`state` TEXT NOT NULL, `createdTs` INTEGER NOT NULL)",
        )
    }

    override fun onUpgrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) = Unit
}

/** Creates the `offline_areas` table exactly as captured in `app/schemas/.../2.json`. */
internal object V2Callback : SupportSQLiteOpenHelper.Callback(2) {
    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `offline_areas` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `kind` TEXT NOT NULL, `minLat` REAL NOT NULL, `minLon` REAL NOT NULL, " +
                "`maxLat` REAL NOT NULL, `maxLon` REAL NOT NULL, `minZoom` INTEGER NOT NULL, " +
                "`maxZoom` INTEGER NOT NULL, `sizeBytes` INTEGER NOT NULL, `filePath` TEXT, " +
                "`state` TEXT NOT NULL, `createdTs` INTEGER NOT NULL, `includeBaseMap` INTEGER NOT NULL, " +
                "`includeTerrain` INTEGER NOT NULL, `terrainState` TEXT, `terrainSizeBytes` INTEGER NOT NULL, " +
                "`demMaxZoom` INTEGER)",
        )
    }

    override fun onUpgrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) = Unit
}

/** Creates `offline_areas` + `corridor_chunks` exactly as captured in `app/schemas/.../3.json`. */
internal object V3Callback : SupportSQLiteOpenHelper.Callback(3) {
    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `offline_areas` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `kind` TEXT NOT NULL, `minLat` REAL NOT NULL, `minLon` REAL NOT NULL, " +
                "`maxLat` REAL NOT NULL, `maxLon` REAL NOT NULL, `minZoom` INTEGER NOT NULL, " +
                "`maxZoom` INTEGER NOT NULL, `sizeBytes` INTEGER NOT NULL, `filePath` TEXT, " +
                "`state` TEXT NOT NULL, `createdTs` INTEGER NOT NULL, `includeBaseMap` INTEGER NOT NULL, " +
                "`includeTerrain` INTEGER NOT NULL, `terrainState` TEXT, `terrainSizeBytes` INTEGER NOT NULL, " +
                "`demMaxZoom` INTEGER)",
        )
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

    override fun onUpgrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) = Unit
}

/** Creates the `waypoints` table exactly as captured in `app/schemas/.../4.json`. */
internal object V4Callback : SupportSQLiteOpenHelper.Callback(4) {
    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `waypoints` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`tripId` INTEGER, `ts` INTEGER NOT NULL, `lat` REAL NOT NULL, `lon` REAL NOT NULL, " +
                "`name` TEXT NOT NULL, `note` TEXT NOT NULL, `photoPath` TEXT)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_waypoints_tripId` ON `waypoints` (`tripId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_waypoints_ts` ON `waypoints` (`ts`)")
    }

    override fun onUpgrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) = Unit
}

/** Creates the `waypoints` table exactly as captured in `app/schemas/.../5.json`. */
internal object V5Callback : SupportSQLiteOpenHelper.Callback(5) {
    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `waypoints` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`tripId` INTEGER, `ts` INTEGER NOT NULL, `lat` REAL NOT NULL, `lon` REAL NOT NULL, " +
                "`name` TEXT NOT NULL, `note` TEXT NOT NULL)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_waypoints_tripId` ON `waypoints` (`tripId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_waypoints_ts` ON `waypoints` (`ts`)")
    }

    override fun onUpgrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) = Unit
}

/** Creates the `track_points` table exactly as captured in `app/schemas/.../6.json`. */
internal object V6Callback : SupportSQLiteOpenHelper.Callback(6) {
    override fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `track_points` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`tripId` INTEGER NOT NULL, `ts` INTEGER NOT NULL, `lat` REAL NOT NULL, `lon` REAL NOT NULL, " +
                "`altitude` REAL, `accuracyMeters` REAL, `speedMps` REAL, `segment` INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_points_tripId` ON `track_points` (`tripId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_points_ts` ON `track_points` (`ts`)")
    }

    override fun onUpgrade(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) = Unit
}
