package com.personaltrack.ui.terrain3d

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DemTileDiskCacheTest {
    @get:Rule
    val tmpFolder = TemporaryFolder()

    private fun cacheDir(): File = File(tmpFolder.root, "dem-tiles")

    @Test
    fun `put then get round-trips the same bytes`() {
        val cache = DemTileDiskCache(cacheDir())
        val bytes = byteArrayOf(1, 2, 3, 4)

        cache.put(10, 5, 6, bytes)

        assertArrayEquals(bytes, cache.get(10, 5, 6))
    }

    @Test
    fun `get on a tile that was never stored returns null`() {
        assertNull(DemTileDiskCache(cacheDir()).get(1, 2, 3))
    }

    @Test
    fun `filesToEvict keeps everything when the total is at or under the cap`() {
        val entries =
            listOf(
                DemTileDiskCache.Entry("a", sizeBytes = 10, lastModified = 100),
                DemTileDiskCache.Entry("b", sizeBytes = 10, lastModified = 200),
            )

        assertEquals(emptyList<String>(), DemTileDiskCache.filesToEvict(entries, maxCacheBytes = 20))
    }

    @Test
    fun `filesToEvict picks the oldest entries first, stopping as soon as the cap is met`() {
        val entries =
            listOf(
                DemTileDiskCache.Entry("newest", sizeBytes = 10, lastModified = 300),
                DemTileDiskCache.Entry("oldest", sizeBytes = 10, lastModified = 100),
                DemTileDiskCache.Entry("middle", sizeBytes = 10, lastModified = 200),
            )

        val evicted = DemTileDiskCache.filesToEvict(entries, maxCacheBytes = 20)

        assertEquals(listOf("oldest"), evicted)
    }

    @Test
    fun `evictIfNeeded deletes the least-recently-used file once the directory is over the byte cap`() {
        val dir = cacheDir()
        // Seeded with an unbounded cap so all three tiles land on disk before any eviction runs.
        val seedCache = DemTileDiskCache(dir, maxCacheBytes = Long.MAX_VALUE)
        val bytes = ByteArray(10)
        seedCache.put(1, 0, 0, bytes)
        seedCache.put(1, 0, 1, bytes)
        seedCache.put(1, 0, 2, bytes)
        // Pin explicit mtimes instead of relying on real-clock ordering between three fast writes,
        // which the filesystem's mtime resolution could otherwise collapse to the same instant.
        File(dir, "1_0_0.png").setLastModified(1_000)
        File(dir, "1_0_1.png").setLastModified(2_000)
        File(dir, "1_0_2.png").setLastModified(3_000)

        DemTileDiskCache(dir, maxCacheBytes = 20).evictIfNeeded()

        assertNull(DemTileDiskCache(dir).get(1, 0, 0))
        assertArrayEquals(bytes, DemTileDiskCache(dir).get(1, 0, 1))
        assertArrayEquals(bytes, DemTileDiskCache(dir).get(1, 0, 2))
    }

    @Test
    fun `get touches lastModified, sparing a tile that a later eviction would otherwise pick`() {
        val dir = cacheDir()
        val seedCache = DemTileDiskCache(dir, maxCacheBytes = Long.MAX_VALUE)
        val bytes = ByteArray(10)
        seedCache.put(1, 0, 0, bytes)
        seedCache.put(1, 0, 1, bytes)
        // Nominally, tile 0 is the older of the two.
        File(dir, "1_0_0.png").setLastModified(1_000)
        File(dir, "1_0_1.png").setLastModified(2_000)

        // Touch tile 0: its lastModified jumps to "now", past tile 1's pinned 2_000 — flipping
        // which of the two is actually least-recently-used.
        assertArrayEquals(bytes, DemTileDiskCache(dir, maxCacheBytes = Long.MAX_VALUE).get(1, 0, 0))

        DemTileDiskCache(dir, maxCacheBytes = 15).evictIfNeeded()

        assertArrayEquals(bytes, DemTileDiskCache(dir).get(1, 0, 0)) // protected by the touch above
        assertNull(DemTileDiskCache(dir).get(1, 0, 1)) // now the least-recently-used, evicted instead
    }
}
