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

    companion object {
        private const val TEST_DB = "migration-test.db"
    }
}
