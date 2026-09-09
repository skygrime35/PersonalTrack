package com.personaltrack.data.db

import android.content.Context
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
 *
 * Covers migrations 1-2, 2-3 and 3-4; migrations 4-5, 5-6 and 6-7 live in [MigrationLateTest].
 * Shared table-introspection helpers and the per-version [SupportSQLiteOpenHelper.Callback]
 * fixtures live in `MigrationTestSupport.kt`.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @Test
    fun `migrate 1 to 2 adds terrain columns and preserves existing rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(MIGRATION_TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(MIGRATION_TEST_DB)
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
            context.deleteDatabase(MIGRATION_TEST_DB)
        }
    }

    @Test
    fun `migrate 2 to 3 creates corridor_chunks with unique index and preserves offline_areas`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(MIGRATION_TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(MIGRATION_TEST_DB)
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
            val tableNamesFound = tableNames(v2)
            assertTrue(tableNamesFound.contains("corridor_chunks"))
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
            context.deleteDatabase(MIGRATION_TEST_DB)
        }
    }

    @Test
    fun `migrate 3 to 4 drops corridor_chunks and preserves offline_areas`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(MIGRATION_TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(MIGRATION_TEST_DB)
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
            context.deleteDatabase(MIGRATION_TEST_DB)
        }
    }
}
