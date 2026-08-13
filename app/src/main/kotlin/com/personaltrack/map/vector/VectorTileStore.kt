package com.personaltrack.map.vector

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/**
 * Read/write access to downloaded OpenFreeMap vector tiles, keyed by zoom/x/y and refcounted per
 * offline area (or corridor chunk — see `CORRIDOR_AREA_ID_OFFSET` in the corridor prefetch
 * chantier), plus a small key/value [meta] table for things resolved once and reused (the
 * TileJSON-resolved tile URL template today; a natural anchor point for glyphs/sprites/style JSON
 * later, left to the WebView-serving chantier).
 *
 * Mirrors [com.personaltrack.map.dem.DemTileStoreApi] exactly for the tiles/ownership half of the
 * contract — see that interface's KDoc for the refcounting and synchronous-read rationale, which
 * applies unchanged here.
 *
 * **Byte contract**: bytes stored via [put] are always already-decompressed vector tile payloads
 * (plain, ungzipped Mapbox Vector Tile protobufs). Gzip transport decoding is the downloader's
 * responsibility at fetch time — this store never inspects or transforms the bytes it is handed,
 * it only stores/serves opaque [ByteArray]s.
 */
interface VectorTileStoreApi {
    /**
     * Raw, already-decompressed vector tile bytes for tile ([z], [x], [y]), or null if not
     * cached. A primary-key SELECT — sub-millisecond — so this is safe to call synchronously from
     * a WebView's `shouldInterceptRequest` callback thread. Contract: this method never suspends,
     * blocks on I/O longer than a local disk read, or should be wrapped in a coroutine by callers.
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

    /** Stores already-decompressed [data] for tile ([z], [x], [y]) if not already present, then registers [areaId] as an owner. */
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

    /** Value previously stored under [key] via [metaPut], or null if never set. */
    fun metaGet(key: String): ByteArray?

    /** Upserts [value] under [key] — a plain key/value slot, unrelated to tile ownership. */
    fun metaPut(
        key: String,
        value: ByteArray,
    )
}

/**
 * Standalone SQLite store for downloaded OpenFreeMap vector tiles, deliberately separate from
 * both the Room database and [com.personaltrack.data.backup.BackupManager]'s backup — same
 * rationale as [com.personaltrack.map.dem.DemTileStore]: vector tiles are public, freely
 * re-downloadable data that shouldn't bloat every user's backup, and refcounting across
 * overlapping areas needs an explicit `tile_owners` table rather than cascade semantics. Kept in
 * its own `filesDir/vector/vector_tiles.db` file, independent of the DEM store's database, so the
 * two can be sized/evicted/GC'd independently.
 */
class VectorTileStore(context: Context) :
    SQLiteOpenHelper(context, dbFile(context).absolutePath, null, DATABASE_VERSION),
    VectorTileStoreApi {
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
        db.execSQL(
            """
            CREATE TABLE meta (
              key TEXT NOT NULL PRIMARY KEY,
              data BLOB NOT NULL
            )
            """.trimIndent(),
        )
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

    override fun metaGet(key: String): ByteArray? =
        readableDatabase.query(
            "meta",
            arrayOf("data"),
            "key = ?",
            arrayOf(key),
            null,
            null,
            null,
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getBlob(0) else null }

    override fun metaPut(
        key: String,
        value: ByteArray,
    ) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO meta (key, data) VALUES (?, ?)",
            arrayOf(key, value),
        )
    }

    companion object {
        private const val DATABASE_VERSION = 1

        private fun dbFile(context: Context): File {
            val dir = File(context.filesDir, "vector")
            dir.mkdirs()
            return File(dir, "vector_tiles.db")
        }
    }
}
