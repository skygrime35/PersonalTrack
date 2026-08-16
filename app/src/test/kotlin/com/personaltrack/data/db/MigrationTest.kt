package com.personaltrack.data.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Exercises [MIGRATION_1_2] (the project's first Room migration) directly against a v1
 * `offline_areas` table: an existing row must survive untouched and pick up base-map-only
 * defaults for the five new terrain columns.
 *
 * This does not go through Room's [androidx.room.testing.MigrationTestHelper]: that helper loads
 * the exported schema JSON from `context.assets`, but AGP does not merge the `test` source set's
 * `assets.srcDir` into the merged-assets folder Robolectric reads from (`android_merged_assets`
 * in `test_config.properties` only ever points at the `debug` variant's assets) — confirmed by a
 * real `MigrationTestHelper` attempt failing with `FileNotFoundException: ... 1.json` even though
 * the source set declares that directory. Building the v1 table with the framework SQLite APIs
 * and calling [MIGRATION_1_2] directly avoids the asset lookup entirely while still exercising
 * the exact same migration code path the app runs in production.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @Test
    fun `migrate 1 to 2 adds terrain columns and preserves existing rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(TEST_DB)
                    .callback(V1Callback)
                    .build(),
            )

        try {
            val v1 = helper.writableDatabase
            v1.execSQL(
                """
                INSERT INTO offline_areas
                    (id, name, kind, minLat, minLon, maxLat, maxLon, minZoom, maxZoom, sizeBytes, filePath, state, createdTs)
                VALUES
                    (1, 'Alps', 'CUSTOM', 45.0, 5.0, 46.0, 6.0, 8, 14, 12345, 'areas/alps.mbtiles', 'READY', 1000)
                """.trimIndent(),
            )

            MIGRATION_1_2.migrate(v1)

            val columns = tableInfoColumnNames(v1)
            assertTrue(
                columns.containsAll(
                    listOf("includeBaseMap", "includeTerrain", "terrainState", "terrainSizeBytes", "demMaxZoom"),
                ),
            )

            v1.query(
                """
                SELECT includeBaseMap, includeTerrain, terrainState, terrainSizeBytes, demMaxZoom,
                       name, kind, minZoom, maxZoom, sizeBytes, filePath, state, createdTs
                FROM offline_areas WHERE id = 1
                """.trimIndent(),
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                // New columns: base-map-only defaults applied to the pre-existing row.
                assertEquals(1, cursor.getInt(0)) // includeBaseMap
                assertEquals(0, cursor.getInt(1)) // includeTerrain
                assertTrue(cursor.isNull(2)) // terrainState
                assertEquals(0L, cursor.getLong(3)) // terrainSizeBytes
                assertTrue(cursor.isNull(4)) // demMaxZoom
                // Pre-existing row untouched.
                assertEquals("Alps", cursor.getString(5))
                assertEquals("CUSTOM", cursor.getString(6))
                assertEquals(8, cursor.getInt(7))
                assertEquals(14, cursor.getInt(8))
                assertEquals(12345L, cursor.getLong(9))
                assertEquals("areas/alps.mbtiles", cursor.getString(10))
                assertEquals("READY", cursor.getString(11))
                assertEquals(1000L, cursor.getLong(12))
            }
        } finally {
            helper.close()
            context.deleteDatabase(TEST_DB)
        }
    }

    @Test
    fun `migrate 2 to 3 creates corridor_chunks with unique index and preserves offline_areas`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(TEST_DB)
                    .callback(V2Callback)
                    .build(),
            )

        try {
            val v2 = helper.writableDatabase
            v2.execSQL(
                """
                INSERT INTO offline_areas
                    (id, name, kind, minLat, minLon, maxLat, maxLon, minZoom, maxZoom, sizeBytes, filePath, state,
                     createdTs, includeBaseMap, includeTerrain, terrainState, terrainSizeBytes, demMaxZoom)
                VALUES
                    (1, 'Alps', 'CUSTOM', 45.0, 5.0, 46.0, 6.0, 8, 14, 12345, 'areas/alps.mbtiles', 'READY',
                     1000, 1, 0, NULL, 0, NULL)
                """.trimIndent(),
            )

            MIGRATION_2_3.migrate(v2)

            // New table + unique index exist.
            val tableNames = tableNames(v2)
            assertTrue(tableNames.contains("corridor_chunks"))
            assertTrue(
                tableInfoColumnNames(v2, "corridor_chunks").containsAll(
                    listOf(
                        "id", "chunkKey", "gridZ", "gridX", "gridY", "state", "sourceTripIds",
                        "demSizeBytes", "vectorSizeBytes", "lastTraversedTs", "createdTs", "attempts", "lastAttemptTs",
                    ),
                ),
            )
            assertTrue(indexNames(v2, "corridor_chunks").contains("index_corridor_chunks_chunkKey"))

            // Unique index actually enforces uniqueness.
            v2.execSQL(
                "INSERT INTO corridor_chunks (chunkKey, gridZ, gridX, gridY, state, demSizeBytes, vectorSizeBytes, " +
                    "lastTraversedTs, createdTs, attempts) VALUES ('c/13/10/20', 13, 10, 20, 'QUEUED', 0, 0, 5000, 5000, 0)",
            )
            var uniqueViolation = false
            try {
                v2.execSQL(
                    "INSERT INTO corridor_chunks (chunkKey, gridZ, gridX, gridY, state, demSizeBytes, vectorSizeBytes, " +
                        "lastTraversedTs, createdTs, attempts) VALUES ('c/13/10/20', 13, 10, 20, 'QUEUED', 0, 0, 6000, 6000, 0)",
                )
            } catch (e: android.database.sqlite.SQLiteConstraintException) {
                uniqueViolation = true
            }
            assertTrue(uniqueViolation)

            // Migration is purely additive: pre-existing offline_areas row untouched.
            v2.query("SELECT name, state, includeBaseMap FROM offline_areas WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Alps", cursor.getString(0))
                assertEquals("READY", cursor.getString(1))
                assertEquals(1, cursor.getInt(2))
            }
        } finally {
            helper.close()
            context.deleteDatabase(TEST_DB)
        }
    }

    @Test
    fun `migrate 3 to 4 drops corridor_chunks and preserves offline_areas`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(TEST_DB)
                    .callback(V3Callback)
                    .build(),
            )

        try {
            val v3 = helper.writableDatabase
            v3.execSQL(
                """
                INSERT INTO offline_areas
                    (id, name, kind, minLat, minLon, maxLat, maxLon, minZoom, maxZoom, sizeBytes, filePath, state,
                     createdTs, includeBaseMap, includeTerrain, terrainState, terrainSizeBytes, demMaxZoom)
                VALUES
                    (1, 'Alps', 'CUSTOM', 45.0, 5.0, 46.0, 6.0, 8, 14, 12345, 'areas/alps.mbtiles', 'READY',
                     1000, 1, 0, NULL, 0, NULL)
                """.trimIndent(),
            )
            v3.execSQL(
                "INSERT INTO corridor_chunks (chunkKey, gridZ, gridX, gridY, state, demSizeBytes, vectorSizeBytes, " +
                    "lastTraversedTs, createdTs, attempts) VALUES ('c/13/10/20', 13, 10, 20, 'QUEUED', 0, 0, 5000, 5000, 0)",
            )
            assertTrue(tableNames(v3).contains("corridor_chunks"))

            MIGRATION_3_4.migrate(v3)

            assertTrue(!tableNames(v3).contains("corridor_chunks"))

            // Migration only drops corridor_chunks: pre-existing offline_areas row untouched.
            v3.query("SELECT name, state, includeBaseMap FROM offline_areas WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Alps", cursor.getString(0))
                assertEquals("READY", cursor.getString(1))
                assertEquals(1, cursor.getInt(2))
            }
        } finally {
            helper.close()
            context.deleteDatabase(TEST_DB)
        }
    }

    @Test
    fun `migrate 4 to 5 moves photoPath into waypoint_media and drops the column`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(TEST_DB)
                    .callback(V4Callback)
                    .build(),
            )

        try {
            val v4 = helper.writableDatabase
            v4.execSQL(
                "INSERT INTO waypoints (id, tripId, ts, lat, lon, name, note, photoPath) VALUES " +
                    "(1, NULL, 1000, 45.0, 5.0, 'Summit', 'Nice view', 'photos/a.jpg')",
            )
            v4.execSQL(
                "INSERT INTO waypoints (id, tripId, ts, lat, lon, name, note, photoPath) VALUES " +
                    "(2, NULL, 2000, 46.0, 6.0, 'Lake', '', NULL)",
            )

            MIGRATION_4_5.migrate(v4)

            assertTrue(tableNames(v4).contains("waypoint_media"))
            assertTrue(indexNames(v4, "waypoint_media").contains("index_waypoint_media_waypointId"))
            assertTrue(!tableInfoColumnNames(v4, "waypoints").contains("photoPath"))
            assertTrue(
                tableInfoColumnNames(v4, "waypoints").containsAll(
                    listOf("id", "tripId", "ts", "lat", "lon", "name", "note"),
                ),
            )

            v4.query("SELECT waypointId, type, path, title, description, sortOrder FROM waypoint_media").use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(1L, cursor.getLong(0)) // waypointId = source waypoint id
                assertEquals("PHOTO", cursor.getString(1))
                assertEquals("photos/a.jpg", cursor.getString(2))
                assertEquals("", cursor.getString(3))
                assertEquals("", cursor.getString(4))
                assertEquals(0, cursor.getInt(5))
            }

            v4.query("SELECT id, tripId, ts, lat, lon, name, note FROM waypoints ORDER BY id").use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(1L, cursor.getLong(0))
                assertEquals(1_000L, cursor.getLong(2))
                assertEquals("Summit", cursor.getString(5))
                assertEquals("Nice view", cursor.getString(6))
                assertTrue(cursor.moveToNext())
                assertEquals(2L, cursor.getLong(0))
                assertEquals("Lake", cursor.getString(5))
            }

            assertTrue(indexNames(v4, "waypoints").contains("index_waypoints_tripId"))
            assertTrue(indexNames(v4, "waypoints").contains("index_waypoints_ts"))
        } finally {
            helper.close()
            context.deleteDatabase(TEST_DB)
        }
    }

    @Test
    fun `migrate 5 to 6 adds pin customization columns and preserves existing rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(TEST_DB)
                    .callback(V5Callback)
                    .build(),
            )

        try {
            val v5 = helper.writableDatabase
            v5.execSQL(
                "INSERT INTO waypoints (id, tripId, ts, lat, lon, name, note) VALUES " +
                    "(1, NULL, 1000, 45.0, 5.0, 'Summit', 'Nice view')",
            )

            MIGRATION_5_6.migrate(v5)

            val columns = tableInfoColumnNames(v5, "waypoints")
            assertTrue(columns.containsAll(listOf("colorHex", "shape", "emoji")))

            v5.query(
                "SELECT colorHex, shape, emoji, tripId, ts, lat, lon, name, note FROM waypoints WHERE id = 1",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                // New columns: default values applied to the pre-existing row.
                assertTrue(cursor.isNull(0)) // colorHex
                assertEquals("CIRCLE", cursor.getString(1)) // shape
                assertTrue(cursor.isNull(2)) // emoji
                // Pre-existing row untouched.
                assertEquals(1_000L, cursor.getLong(4))
                assertEquals(45.0, cursor.getDouble(5), 0.0)
                assertEquals(5.0, cursor.getDouble(6), 0.0)
                assertEquals("Summit", cursor.getString(7))
                assertEquals("Nice view", cursor.getString(8))
            }
        } finally {
            helper.close()
            context.deleteDatabase(TEST_DB)
        }
    }

    private fun tableNames(db: SupportSQLiteDatabase): Set<String> {
        val names = mutableSetOf<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                names.add(cursor.getString(nameIdx))
            }
        }
        return names
    }

    private fun indexNames(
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

    private fun tableInfoColumnNames(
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

    private fun tableInfoColumnNames(db: SupportSQLiteDatabase): Set<String> {
        val names = mutableSetOf<String>()
        db.query("PRAGMA table_info(offline_areas)").use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                names.add(cursor.getString(nameIdx))
            }
        }
        return names
    }

    /** Creates the `offline_areas` table exactly as captured in `app/schemas/.../1.json`. */
    private object V1Callback : SupportSQLiteOpenHelper.Callback(1) {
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
    private object V2Callback : SupportSQLiteOpenHelper.Callback(2) {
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
    private object V3Callback : SupportSQLiteOpenHelper.Callback(3) {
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
    private object V4Callback : SupportSQLiteOpenHelper.Callback(4) {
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
    private object V5Callback : SupportSQLiteOpenHelper.Callback(5) {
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

    companion object {
        private const val TEST_DB = "migration-test.db"
    }
}
