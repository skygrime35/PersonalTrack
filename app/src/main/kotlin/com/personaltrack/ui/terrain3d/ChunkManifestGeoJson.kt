package com.personaltrack.ui.terrain3d

import com.personaltrack.data.db.CorridorChunkEntity
import com.personaltrack.data.settings.Terrain3dDownloadMode
import com.personaltrack.map.TileMath

/**
 * Builds the `/data/chunks.geojson` `FeatureCollection` payload served by [TerrainRoute.ChunkManifest]
 * (see [Terrain3dWebViewClient] — plan §B.1) — the grid overlay app.js's `chunks` MapLibre source
 * renders over the corridor: one `Polygon` feature per chunk, plus (MANUAL mode only) one feature per
 * not-yet-enqueued cell within reach of the current track. Pure Kotlin/JVM, no Android/MapLibre-SDK
 * dependency, mirroring [com.personaltrack.map.TerrainGeoJson]'s split between this builder and the
 * `TrackData` route it serves — the naming mirrors that precedent 1:1 (`TrackData`/`TerrainGeoJson`,
 * `ChunkManifest`/`ChunkManifestGeoJson`) so the two "route enum case" / "pure builder" pairs read the
 * same way and never collide on the unqualified name `ChunkManifest` (that one stays reserved for
 * [TerrainRoute.ChunkManifest]).
 *
 * Unlike [com.personaltrack.map.TerrainGeoJson.featureCollection] (captured once per screen open),
 * this is called on every corridor-state emission — see `Terrain3dScreen`'s collector — so it must
 * stay cheap: no I/O, only the [chunks] snapshot and [missingChunks] set already computed by the
 * caller.
 */
object ChunkManifestGeoJson {
    private const val TYPE_FEATURE_COLLECTION = """{"type":"FeatureCollection","features":["""
    private const val MISSING_STATUS = "MISSING"

    /** `chunks.geojson` for an empty/unknown corridor state — served until the first real snapshot arrives. */
    val EMPTY: ByteArray = "$TYPE_FEATURE_COLLECTION]}".toByteArray(Charsets.UTF_8)

    /**
     * @param chunks every `corridor_chunks` row, e.g. a snapshot of [com.personaltrack.map.corridor.CorridorPrefetchManager.chunks].
     * @param currentGridZ the grid zoom the app currently enqueues at (see
     *   [com.personaltrack.map.corridor.CorridorPrefetchManager.gridZoomFor]). Rows in [chunks] from a
     *   *different* `gridZ` (the user changed the chunk-size setting since they were enqueued, and
     *   haven't been evicted/re-enqueued yet) are deliberately excluded from the rendered grid: mixing
     *   two chunk sizes on screen at once would draw overlapping polygons of different scales, more
     *   confusing than a chunk that's briefly missing from the overlay until it is naturally
     *   re-enqueued at the new size.
     * @param mode current [Terrain3dDownloadMode]. [missingChunks] is only ever rendered in MANUAL —
     *   an AUTO/ASK corridor has no "tap to download" affordance for app.js to attach to a MISSING cell.
     * @param missingChunks candidate `(gridZ, gridX, gridY)` cells not present in [chunks] at all —
     *   MANUAL mode's download candidates around the visible track (see `CorridorChunks`). Cells
     *   outside [currentGridZ], or already covered by a [chunks] row at [currentGridZ], are skipped.
     *   Ignored entirely outside MANUAL mode — callers may pass it non-empty regardless, this function
     *   is the single place that enforces the mode gate.
     */
    fun build(
        chunks: List<CorridorChunkEntity>,
        currentGridZ: Int,
        mode: Terrain3dDownloadMode,
        missingChunks: Set<Triple<Int, Long, Long>> = emptySet(),
    ): ByteArray {
        val out = StringBuilder(TYPE_FEATURE_COLLECTION)
        var wrote = false
        val onGrid = chunks.filter { it.gridZ == currentGridZ }
        for (chunk in onGrid) {
            if (wrote) out.append(",")
            wrote = true
            writeFeature(out, chunk.chunkKey, currentGridZ, chunk.gridX, chunk.gridY, chunk.state.name)
        }
        if (mode == Terrain3dDownloadMode.MANUAL && missingChunks.isNotEmpty()) {
            val existing = onGrid.mapTo(mutableSetOf()) { Triple(it.gridZ, it.gridX, it.gridY) }
            for ((z, x, y) in missingChunks) {
                if (z != currentGridZ || Triple(z, x, y) in existing) continue
                if (wrote) out.append(",")
                wrote = true
                writeFeature(out, chunkKey(z, x, y), z, x, y, MISSING_STATUS)
            }
        }
        out.append("]}")
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * Parses a `chunkKey` produced by [build] (format `"c/{gridZ}/{gridX}/{gridY}"`, matching
     * [CorridorChunkEntity.chunkKey]'s own contract) back into its `(gridZ, gridX, gridY)` triple —
     * the inverse app.js's click handler needs, feeding
     * `TerrainBridge.onChunkDownloadRequested(chunkKey)` (plan §B.2). Only the last three `/`-separated
     * tokens are read (the leading `"c/"` segment is not otherwise inspected), so a key missing that
     * prefix still parses. Returns null for anything that doesn't parse as `Int/Long/Long` — the
     * bridge caller drops a malformed key instead of crashing.
     */
    fun parseChunkKey(key: String): Triple<Int, Long, Long>? {
        val parts = key.split("/")
        if (parts.size < 3) return null
        val (zText, xText, yText) = parts.takeLast(3)
        val z = zText.toIntOrNull() ?: return null
        val x = xText.toLongOrNull() ?: return null
        val y = yText.toLongOrNull() ?: return null
        return Triple(z, x, y)
    }

    private fun chunkKey(
        z: Int,
        x: Long,
        y: Long,
    ): String = "c/$z/$x/$y"

    /**
     * One `Polygon` feature: [TileMath.tileBounds]'s bbox as a closed 5-point ring. Property names
     * are `key`/`state` — the EXACT identifiers app.js reads (layer filter, color match, click
     * handler, READY-transition diff). The 0.4.0 emulator validation caught a `chunkKey`/`status`
     * spelling here rendering the whole manual mode dead (invisible grid, tap never firing); these
     * two literals are the cross-language contract, do not rename one side without the other.
     */
    private fun writeFeature(
        out: StringBuilder,
        key: String,
        z: Int,
        x: Long,
        y: Long,
        status: String,
    ) {
        val bounds = TileMath.tileBounds(z, x, y)
        out.append("{\"type\":\"Feature\",\"properties\":{\"key\":\"").append(key)
            .append("\",\"state\":\"").append(status)
            .append("\"},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[")
            .append("[").append(bounds.minLon).append(",").append(bounds.minLat).append("],")
            .append("[").append(bounds.maxLon).append(",").append(bounds.minLat).append("],")
            .append("[").append(bounds.maxLon).append(",").append(bounds.maxLat).append("],")
            .append("[").append(bounds.minLon).append(",").append(bounds.maxLat).append("],")
            .append("[").append(bounds.minLon).append(",").append(bounds.minLat).append("]")
            .append("]]}}")
    }
}
