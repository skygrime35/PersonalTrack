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
 * Covers migrations 4-5, 5-6 and 6-7, split out of [MigrationTest] (which covers 1-2, 2-3 and
 * 3-4) to stay under the anti-monolith file-size gate. Same approach as [MigrationTest]: build
 * the source-version table with the framework SQLite APIs and call the migration directly,
 * bypassing Room's [androidx.room.testing.MigrationTestHelper] (see [MigrationTest]'s KDoc for
 * why). Shared table-introspection helpers and the per-version [SupportSQLiteOpenHelper.Callback]
 * fixtures live in `MigrationTestSupport.kt`.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationLateTest {
    @Test
    fun `migrate 4 to 5 moves photoPath into waypoint_media and drops the column`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(MIGRATION_TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(MIGRATION_TEST_DB)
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
            context.deleteDatabase(MIGRATION_TEST_DB)
        }
    }

    @Test
    fun `migrate 5 to 6 adds pin customization columns and preserves existing rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(MIGRATION_TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(MIGRATION_TEST_DB)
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
            context.deleteDatabase(MIGRATION_TEST_DB)
        }
    }

    @Test
    fun `migrate 6 to 7 adds tracking-precision columns and preserves existing rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(MIGRATION_TEST_DB)
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(MIGRATION_TEST_DB)
                    .callback(V6Callback)
                    .build(),
            )

        try {
            val v6 = helper.writableDatabase
            v6.execSQL(
                "INSERT INTO track_points (id, tripId, ts, lat, lon, altitude, accuracyMeters, speedMps, segment) " +
                    "VALUES (1, 10, 1000, 45.0, 5.0, 1200.0, 5.0, 2.5, 0)",
            )

            MIGRATION_6_7.migrate(v6)

            val columns = tableInfoColumnNames(v6, "track_points")
            assertTrue(
                columns.containsAll(
                    listOf("verticalAccuracyMeters", "speedAccuracyMps", "bearingDeg", "pressureHpa", "provider"),
                ),
            )

            v6.query(
                "SELECT verticalAccuracyMeters, speedAccuracyMps, bearingDeg, pressureHpa, provider, " +
                    "tripId, ts, lat, lon, altitude, accuracyMeters, speedMps, segment FROM track_points WHERE id = 1",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                // New columns: null default applied to the pre-existing row.
                assertTrue(cursor.isNull(0)) // verticalAccuracyMeters
                assertTrue(cursor.isNull(1)) // speedAccuracyMps
                assertTrue(cursor.isNull(2)) // bearingDeg
                assertTrue(cursor.isNull(3)) // pressureHpa
                assertTrue(cursor.isNull(4)) // provider
                // Pre-existing row untouched.
                assertEquals(10L, cursor.getLong(5))
                assertEquals(1_000L, cursor.getLong(6))
                assertEquals(45.0, cursor.getDouble(7), 0.0)
                assertEquals(5.0, cursor.getDouble(8), 0.0)
                assertEquals(1200.0, cursor.getDouble(9), 0.0)
                assertEquals(5.0, cursor.getDouble(10), 0.0)
                assertEquals(2.5, cursor.getDouble(11), 0.0)
                assertEquals(0, cursor.getInt(12))
            }
        } finally {
            helper.close()
            context.deleteDatabase(MIGRATION_TEST_DB)
        }
    }
}
