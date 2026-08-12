package com.personaltrack.map.dem

import com.personaltrack.map.GeoBounds
import com.personaltrack.map.TileMath
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** In-memory [DemTileStoreApi], mirroring [DemTileStore]'s refcounting semantics without SQLite. */
private class FakeDemTileStore : DemTileStoreApi {
    private data class Key(val z: Int, val x: Int, val y: Int)

    private val tiles = ConcurrentHashMap<Key, ByteArray>()
    private val owners = ConcurrentHashMap<Key, MutableSet<Long>>()

    override fun tileBytes(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray? = tiles[Key(z, x, y)]

    override fun contains(
        z: Int,
        x: Int,
        y: Int,
    ): Boolean = tiles.containsKey(Key(z, x, y))

    override fun put(
        z: Int,
        x: Int,
        y: Int,
        data: ByteArray,
        areaId: Long,
    ) {
        val key = Key(z, x, y)
        tiles.putIfAbsent(key, data)
        owners.computeIfAbsent(key) { ConcurrentHashMap.newKeySet() }.add(areaId)
    }

    override fun registerOwnership(
        z: Int,
        x: Int,
        y: Int,
        areaId: Long,
    ) {
        owners.computeIfAbsent(Key(z, x, y)) { ConcurrentHashMap.newKeySet() }.add(areaId)
    }

    override fun areaSizeBytes(areaId: Long): Long =
        owners.entries.filter { areaId in it.value }.sumOf { tiles[it.key]?.size?.toLong() ?: 0L }

    override fun ownedTileCount(areaId: Long): Long = owners.entries.count { areaId in it.value }.toLong()

    override fun ownedAreaIds(): Set<Long> = owners.values.flatten().toSet()

    override fun deleteArea(areaId: Long) {
        owners.values.forEach { it.remove(areaId) }
        val orphaned = owners.filterValues { it.isEmpty() }.keys
        orphaned.forEach {
            owners.remove(it)
            tiles.remove(it)
        }
    }

    fun isOwnedBy(
        z: Int,
        x: Int,
        y: Int,
        areaId: Long,
    ): Boolean = owners[Key(z, x, y)]?.contains(areaId) == true
}

class DemDownloaderTest {
    private val smallBounds = GeoBounds(minLat = 48.85, minLon = 2.34, maxLat = 48.86, maxLon = 2.35)

    @Test
    fun `full success downloads every tile and reports a complete final progress`() =
        runTest {
            val store = FakeDemTileStore()
            val fetcher = DemTileFetcher { _, _, _ -> byteArrayOf(1, 2, 3) }
            val downloader = DemDownloader(store, fetcher)

            val progress = downloader.download(areaId = 1L, bounds = smallBounds, minZoom = 0, maxZoom = 2).toList()

            val last = progress.last()
            assertEquals(last.total, last.completed)
            assertTrue(last.bytes > 0)
            for ((z, x, y) in TileMath.enumerateTiles(smallBounds, 0, 2)) {
                assertTrue(store.contains(z, x.toInt(), y.toInt()))
                assertTrue(store.isOwnedBy(z, x.toInt(), y.toInt(), 1L))
            }
        }

    @Test
    fun `tiles already in the store are not re-fetched but ownership is still registered`() =
        runTest {
            val store = FakeDemTileStore()
            val fetchCount = AtomicInteger(0)
            // Pre-populate every tile under a different area, so the downloader should skip fetching.
            for ((z, x, y) in TileMath.enumerateTiles(smallBounds, 0, 1)) {
                store.put(z, x.toInt(), y.toInt(), byteArrayOf(9), areaId = 99L)
            }
            val fetcher =
                DemTileFetcher { _, _, _ ->
                    fetchCount.incrementAndGet()
                    byteArrayOf(1)
                }
            val downloader = DemDownloader(store, fetcher)

            val progress = downloader.download(areaId = 1L, bounds = smallBounds, minZoom = 0, maxZoom = 1).toList()

            assertEquals(0, fetchCount.get())
            val last = progress.last()
            assertEquals(last.total, last.completed)
            for ((z, x, y) in TileMath.enumerateTiles(smallBounds, 0, 1)) {
                assertTrue(store.isOwnedBy(z, x.toInt(), y.toInt(), 1L))
            }
        }

    @Test
    fun `a tile that fails every retry fails the flow with IOException`() =
        runTest {
            val store = FakeDemTileStore()
            val tiles = TileMath.enumerateTiles(smallBounds, 0, 1).toList()
            val badTile = tiles.first()
            val fetcher =
                DemTileFetcher { z, x, y ->
                    if (z == badTile.first && x == badTile.second && y == badTile.third) {
                        throw IOException("simulated persistent failure")
                    }
                    byteArrayOf(1)
                }
            val downloader = DemDownloader(store, fetcher, maxAttemptsPerTile = 3)

            var thrown: Throwable? = null
            try {
                downloader.download(areaId = 1L, bounds = smallBounds, minZoom = 0, maxZoom = 1).toList()
            } catch (e: IOException) {
                thrown = e
            }

            assertTrue(thrown is IOException)
            // Idempotence: tiles that did succeed before the failure remain in the store.
            for ((z, x, y) in tiles) {
                if (z != badTile.first || x != badTile.second || y != badTile.third) {
                    // May or may not have completed depending on scheduling, but never corrupted.
                    if (store.contains(z, x.toInt(), y.toInt())) {
                        assertTrue(store.isOwnedBy(z, x.toInt(), y.toInt(), 1L))
                    }
                }
            }
        }

    @Test
    fun `concurrency is bounded by the configured limit`() =
        runTest {
            val store = FakeDemTileStore()
            val inFlight = AtomicInteger(0)
            val maxObserved = AtomicInteger(0)
            val fetcher =
                DemTileFetcher { _, _, _ ->
                    val current = inFlight.incrementAndGet()
                    maxObserved.updateAndGet { prev -> maxOf(prev, current) }
                    delay(10)
                    inFlight.decrementAndGet()
                    byteArrayOf(1)
                }
            val downloader = DemDownloader(store, fetcher, concurrency = 4)

            downloader.download(areaId = 1L, bounds = smallBounds, minZoom = 0, maxZoom = 3).toList()

            assertTrue("max observed concurrency was ${maxObserved.get()}", maxObserved.get() <= 4)
        }

    @Test
    fun `a tile that fails twice then succeeds completes the download without exception`() =
        runTest {
            val store = FakeDemTileStore()
            val tiles = TileMath.enumerateTiles(smallBounds, 0, 0).toList()
            val flakyTile = tiles.first()
            val attemptCounts = ConcurrentHashMap<Triple<Int, Long, Long>, AtomicInteger>()
            val fetcher =
                DemTileFetcher { z, x, y ->
                    val key = Triple(z, x, y)
                    if (key == flakyTile) {
                        val attempt = attemptCounts.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                        if (attempt <= 2) throw IOException("transient failure #$attempt")
                    }
                    byteArrayOf(1)
                }
            val downloader = DemDownloader(store, fetcher, maxAttemptsPerTile = 3)

            val progress = downloader.download(areaId = 1L, bounds = smallBounds, minZoom = 0, maxZoom = 0).toList()

            val last = progress.last()
            assertEquals(last.total, last.completed)
            assertTrue(store.contains(flakyTile.first, flakyTile.second.toInt(), flakyTile.third.toInt()))
        }
}
