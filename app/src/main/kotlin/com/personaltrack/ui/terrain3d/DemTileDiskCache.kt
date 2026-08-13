package com.personaltrack.ui.terrain3d

import java.io.File

/**
 * On-disk LRU cache for Terrarium DEM (relief) tiles served through
 * [Terrain3dWebViewClient.demResponse]: the offline DEM store (`DemTileStore`, keyed by
 * downloaded-area ownership) is checked first, and this cache only ever sees tiles that store
 * doesn't have. Without it, every such tile was refetched from S3 on every screen open — the whole
 * terrain-3D page is rebuilt from scratch each time (see `Terrain3dScreen`'s KDoc) — so a
 * previously-viewed area stayed just as slow as a brand-new one. Plain files keyed on z/x/y (not
 * SQLite, unlike [com.personaltrack.map.dem.DemTileStore]) keep this cache free of refcounting: a
 * disk cache has no ownership concept, only "recently used or not", which is the whole policy
 * below.
 *
 * [get]/[put]/[evictIfNeeded] are the only I/O; [filesToEvict] is the pure eviction decision,
 * testable without touching a real filesystem — mirroring
 * [com.personaltrack.map.dem.DemDownloader]'s split between pure logic and I/O.
 */
class DemTileDiskCache(
    private val directory: File,
    private val maxCacheBytes: Long = MAX_CACHE_BYTES,
) {
    /**
     * Cached bytes for tile ([z], [x], [y]), or null on a miss (including a corrupt/unreadable
     * file, treated as absent rather than crashing the WebView's request-interception thread). A
     * hit touches the file's `lastModified` so it counts as recently used and survives the next
     * [evictIfNeeded] pass.
     */
    fun get(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray? {
        val file = tileFile(z, x, y)
        if (!file.isFile) return null
        return runCatching {
            val bytes = file.readBytes()
            file.setLastModified(System.currentTimeMillis())
            bytes
        }.getOrNull()
    }

    /**
     * Stores [bytes] for tile ([z], [x], [y]), then evicts the least-recently-used tiles until the
     * directory is back under [maxCacheBytes]. A write failure (e.g. disk full) is swallowed —
     * this is a best-effort cache, not a store the rest of the app depends on for correctness.
     */
    fun put(
        z: Int,
        x: Int,
        y: Int,
        bytes: ByteArray,
    ) {
        directory.mkdirs()
        runCatching { tileFile(z, x, y).writeBytes(bytes) }
        evictIfNeeded()
    }

    /**
     * Deletes the oldest (by `lastModified`) tiles until the directory's total size is at or under
     * [maxCacheBytes]. Safe to call any time, including when nothing needs evicting.
     */
    fun evictIfNeeded() {
        val entries = directory.listFiles()?.map { Entry(it.name, it.length(), it.lastModified()) } ?: return
        for (name in filesToEvict(entries, maxCacheBytes)) {
            File(directory, name).delete()
        }
    }

    private fun tileFile(
        z: Int,
        x: Int,
        y: Int,
    ) = File(directory, "${z}_${x}_$y.png")

    /**
     * One directory entry as seen by the pure eviction decision below: just enough to decide order
     * and when to stop, no [File] handle.
     */
    internal data class Entry(val name: String, val sizeBytes: Long, val lastModified: Long)

    companion object {
        /**
         * Disk budget for the whole cache directory: generous enough to hold several sessions'
         * worth of DEM tiles (a Terrarium PNG tile is typically a few KB up to ~50KB) while staying
         * a bounded, predictable slice of the app's cache partition.
         */
        const val MAX_CACHE_BYTES = 128L * 1024 * 1024

        /**
         * Pure eviction decision, oldest-first: given every entry currently on disk and the byte
         * cap, returns the names to delete so the remaining total lands at or under
         * [maxCacheBytes]. No [File]/I/O here — [DemTileDiskCacheTest] exercises this directly
         * against synthetic entries instead of writing real files for every LRU scenario.
         */
        internal fun filesToEvict(
            entries: List<Entry>,
            maxCacheBytes: Long,
        ): List<String> {
            var total = entries.sumOf { it.sizeBytes }
            if (total <= maxCacheBytes) return emptyList()
            val evicted = mutableListOf<String>()
            for (entry in entries.sortedBy { it.lastModified }) {
                if (total <= maxCacheBytes) break
                evicted += entry.name
                total -= entry.sizeBytes
            }
            return evicted
        }
    }
}
