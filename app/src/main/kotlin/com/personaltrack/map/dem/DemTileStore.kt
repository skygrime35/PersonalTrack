package com.personaltrack.map.dem

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/**
 * Read/write access to downloaded DEM (Terrarium elevation) tiles, keyed by zoom/x/y and
 * refcounted per offline area. Implemented by [DemTileStore]; kept as an interface so the
 * downloader (a future chantier) can be unit-tested against a fake without touching SQLite.
 */
interface DemTileStoreApi {
    /**
     * Raw PNG bytes for tile ([z], [x], [y]), or null if not cached. A primary-key SELECT —
     * sub-millisecond — so this is safe to call synchronously from a WebView's
     * `shouldInterceptRequest` callback thread. Contract: this method never suspends, blocks on
     * I/O longer than a local disk read, or should be wrapped in a coroutine by callers — the
     * whole point of this store is that it doesn't need one there.
     */
    fun tileBytes(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray?

    /** Whether tile ([z], [x], [y]) is already stored, regardless of which area(s) own it. */
    fun contains(
        z: Int,
        x: Int,
        y: Int,
    ): Boolean

    /** Stores [data] for tile ([z], [x], [y]) if not already present, then registers [areaId] as an owner. */
    fun put(
        z: Int,
        x: Int,
        y: Int,
        data: ByteArray,
        areaId: Long,
    )

    /** Downloader's skip-existing path: the tile is already stored by another area — just add [areaId] as an owner. */
    fun registerOwnership(
        z: Int,
        x: Int,
        y: Int,
        areaId: Long,
    )

    /** Sum of the real stored byte size of every tile currently owned by [areaId]. */
    fun areaSizeBytes(areaId: Long): Long

    /** Count of tiles owned by [areaId]. */
    fun ownedTileCount(areaId: Long): Long

    /** Distinct area ids that own at least one tile — used to detect/GC orphaned ownership rows. */
    fun ownedAreaIds(): Set<Long>

    /**
     * Removes [areaId]'s ownership of every tile, then deletes any tile left with zero owners.
     * A tile shared with another area survives until that other area is deleted too.
     */
    fun deleteArea(areaId: Long)
}

/**
 * Standalone SQLite store for downloaded DEM elevation tiles, deliberately separate from both
 * the Room database and [com.personaltrack.data.backup.BackupManager]'s backup:
 * - **Backup**: [com.personaltrack.data.backup.BackupManager] zips the main Room database file
 *   whole. DEM tiles are public, freely re-downloadable OpenTopography/Terrarium data that can
 *   run into the hundreds of MB across a few offline areas — bundling that into every user's
 *   backup would bloat it for data that costs nothing to fetch again, so this store lives under
 *   `filesDir/dem/` instead, outside the backup's reach entirely.
 * - **Refcounting**: a tile can be covered by several overlapping offline areas. Room/SQLDelight
 *   style foreign-key cascades would delete a still-needed shared tile the moment any one owner
 *   is removed; the separate `tile_owners` table makes exact refcounting an explicit query
 *   ([deleteArea]'s `NOT EXISTS` GC) instead of an accident of cascade semantics.
 * - **Synchronous reads**: [tileBytes] is called from a WebView's `shouldInterceptRequest`, which
 *   is synchronous by platform contract — no coroutine, no Room `suspend` DAO. A raw
 *   [SQLiteOpenHelper] with `journal_mode=WAL` lets that read proceed concurrently with an
 *   in-progress download write, which Room's single-writer-connection default would serialize.
 */
class DemTileStore(context: Context) :
    SQLiteOpenHelper(context, dbFile(context).absolutePath, null, DATABASE_VERSION),
    DemTileStoreApi {
    init {
        // Lets reads (tileBytes, called synchronously off the WebView thread) proceed while a
        // download is mid-write, instead of blocking behind SQLite's default single writer lock.
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE tiles (
              z INTEGER NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL,
              data BLOB NOT NULL,
              PRIMARY KEY (z, x, y)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE tile_owners (
              z INTEGER NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL,
              areaId INTEGER NOT NULL,
              PRIMARY KEY (z, x, y, areaId)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_tile_owners_area ON tile_owners(areaId)")
    }

    override fun onUpgrade(
        db: SQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) {
        // No-op: this is schema version 1, there is no prior version to migrate from yet.
    }

    override fun tileBytes(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray? =
        readableDatabase.query(
            "tiles",
            arrayOf("data"),
            "z = ? AND x = ? AND y = ?",
            arrayOf(z.toString(), x.toString(), y.toString()),
            null,
            null,
            null,
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getBlob(0) else null }

    override fun contains(
        z: Int,
        x: Int,
        y: Int,
    ): Boolean =
        readableDatabase.query(
            "tiles",
            arrayOf("1"),
            "z = ? AND x = ? AND y = ?",
            arrayOf(z.toString(), x.toString(), y.toString()),
            null,
            null,
            null,
        ).use { cursor -> cursor.moveToFirst() }

    override fun put(
        z: Int,
        x: Int,
        y: Int,
        data: ByteArray,
        areaId: Long,
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL(
                "INSERT OR IGNORE INTO tiles (z, x, y, data) VALUES (?, ?, ?, ?)",
                arrayOf(z, x, y, data),
            )
            db.execSQL(
                "INSERT OR IGNORE INTO tile_owners (z, x, y, areaId) VALUES (?, ?, ?, ?)",
                arrayOf<Any>(z, x, y, areaId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun registerOwnership(
        z: Int,
        x: Int,
        y: Int,
        areaId: Long,
    ) {
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO tile_owners (z, x, y, areaId) VALUES (?, ?, ?, ?)",
            arrayOf<Any>(z, x, y, areaId),
        )
    }

    override fun areaSizeBytes(areaId: Long): Long =
        readableDatabase.rawQuery(
            """
            SELECT COALESCE(SUM(LENGTH(t.data)), 0) FROM tiles t
            JOIN tile_owners o ON (t.z = o.z AND t.x = o.x AND t.y = o.y)
            WHERE o.areaId = ?
            """.trimIndent(),
            arrayOf(areaId.toString()),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }

    override fun ownedTileCount(areaId: Long): Long =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM tile_owners WHERE areaId = ?",
            arrayOf(areaId.toString()),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }

    override fun ownedAreaIds(): Set<Long> =
        readableDatabase.rawQuery("SELECT DISTINCT areaId FROM tile_owners", null).use { cursor ->
            val result = mutableSetOf<Long>()
            while (cursor.moveToNext()) result.add(cursor.getLong(0))
            result
        }

    override fun deleteArea(areaId: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM tile_owners WHERE areaId = ?", arrayOf(areaId))
            db.execSQL(
                """
                DELETE FROM tiles WHERE NOT EXISTS (
                  SELECT 1 FROM tile_owners o WHERE o.z = tiles.z AND o.x = tiles.x AND o.y = tiles.y
                )
                """.trimIndent(),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        private const val DATABASE_VERSION = 1

        private fun dbFile(context: Context): File {
            val dir = File(context.filesDir, "dem")
            dir.mkdirs()
            return File(dir, "dem_tiles.db")
        }
    }
}
