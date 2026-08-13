package com.personaltrack.map.vector

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream

/** In-memory [VectorTileStoreApi], mirroring [VectorTileStore]'s refcounting semantics without SQLite. */
private class FakeVectorTileStore : VectorTileStoreApi {
    private data class Key(val z: Int, val x: Int, val y: Int)

    private val tiles = ConcurrentHashMap<Key, ByteArray>()
    private val owners = ConcurrentHashMap<Key, MutableSet<Long>>()
    private val meta = ConcurrentHashMap<String, ByteArray>()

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

    override fun metaGet(key: String): ByteArray? = meta[key]

    override fun metaPut(
        key: String,
        value: ByteArray,
    ) {
        meta[key] = value
    }

    fun isOwnedBy(
        z: Int,
        x: Int,
        y: Int,
        areaId: Long,
    ): Boolean = owners[Key(z, x, y)]?.contains(areaId) == true
}

@RunWith(RobolectricTestRunner::class)
class VectorTileDownloaderTest {
    private val someTiles = setOf(Triple(5, 10L, 20L), Triple(5, 11L, 20L), Triple(5, 12L, 20L))
    private val template = "https://tiles.example.org/{z}/{x}/{y}.pbf"

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    /** OkHttpClient whose calls never touch the network: an interceptor serves canned bodies keyed by URL. */
    private fun fakeClient(
        responses: Map<String, String>,
        callLog: MutableList<String> = mutableListOf(),
    ): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                callLog.add(url)
                val body = responses[url] ?: error("unexpected fetch: $url")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

    @Test
    fun `downloadTiles full success downloads every requested tile and reports zero failures`() =
        runTest {
            val store = FakeVectorTileStore()
            val fetcher = VectorTileFetcher { _, _, _, _ -> byteArrayOf(1, 2, 3) }
            val downloader = VectorTileDownloader(store, fetcher, OkHttpClient())

            val outcomes = downloader.downloadTiles(areaId = 1L, tileUrlTemplate = template, tiles = someTiles).toList()

            val last = outcomes.last()
            assertEquals(last.total, last.completed)
            assertEquals(0, last.failed)
            assertTrue(last.bytes > 0)
            for ((z, x, y) in someTiles) {
                assertTrue(store.contains(z, x.toInt(), y.toInt()))
                assertTrue(store.isOwnedBy(z, x.toInt(), y.toInt(), 1L))
            }
        }

    @Test
    fun `downloadTiles tiles already in the store are skipped but ownership is registered`() =
        runTest {
            val store = FakeVectorTileStore()
            val fetchCount = AtomicInteger(0)
            for ((z, x, y) in someTiles) {
                store.put(z, x.toInt(), y.toInt(), byteArrayOf(9), areaId = 99L)
            }
            val fetcher =
                VectorTileFetcher { _, _, _, _ ->
                    fetchCount.incrementAndGet()
                    byteArrayOf(1)
                }
            val downloader = VectorTileDownloader(store, fetcher, OkHttpClient())

            val outcomes = downloader.downloadTiles(areaId = 1L, tileUrlTemplate = template, tiles = someTiles).toList()

            assertEquals(0, fetchCount.get())
            val last = outcomes.last()
            assertEquals(last.total, last.completed)
            assertEquals(0, last.failed)
            for ((z, x, y) in someTiles) {
                assertTrue(store.isOwnedBy(z, x.toInt(), y.toInt(), 1L))
            }
        }

    @Test
    fun `downloadTiles a tile that fails every retry does not throw and is counted as failed`() =
        runTest {
            val store = FakeVectorTileStore()
            val badTile = someTiles.first()
            val fetcher =
                VectorTileFetcher { z, x, y, _ ->
                    if (Triple(z, x, y) == badTile) throw IOException("simulated persistent failure")
                    byteArrayOf(1)
                }
            val downloader = VectorTileDownloader(store, fetcher, OkHttpClient(), maxAttemptsPerTile = 3)

            val outcomes = downloader.downloadTiles(areaId = 1L, tileUrlTemplate = template, tiles = someTiles).toList()

            val last = outcomes.last()
            // Never throws: every tile is counted as processed even though one failed permanently.
            assertEquals(last.total, last.completed)
            assertEquals(1, last.failed)
            val (bz, bx, by) = badTile
            assertTrue(store.contains(bz, bx.toInt(), by.toInt()).not())
            for ((z, x, y) in someTiles) {
                if (Triple(z, x, y) != badTile) {
                    assertTrue(store.contains(z, x.toInt(), y.toInt()))
                    assertTrue(store.isOwnedBy(z, x.toInt(), y.toInt(), 1L))
                }
            }
        }

    @Test
    fun `downloadTiles a tile that fails twice then succeeds completes with zero failures`() =
        runTest {
            val store = FakeVectorTileStore()
            val flakyTile = someTiles.first()
            val attemptCounts = ConcurrentHashMap<Triple<Int, Long, Long>, AtomicInteger>()
            val fetcher =
                VectorTileFetcher { z, x, y, _ ->
                    val key = Triple(z, x, y)
                    if (key == flakyTile) {
                        val attempt = attemptCounts.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                        if (attempt <= 2) throw IOException("transient failure #$attempt")
                    }
                    byteArrayOf(1)
                }
            val downloader = VectorTileDownloader(store, fetcher, OkHttpClient(), maxAttemptsPerTile = 3)

            val outcomes = downloader.downloadTiles(areaId = 1L, tileUrlTemplate = template, tiles = someTiles).toList()

            val last = outcomes.last()
            assertEquals(last.total, last.completed)
            assertEquals(0, last.failed)
            val (fz, fx, fy) = flakyTile
            assertTrue(store.contains(fz, fx.toInt(), fy.toInt()))
        }

    @Test
    fun `downloadTiles emits monotonically increasing progress reaching total completed`() =
        runTest {
            val store = FakeVectorTileStore()
            val fetcher = VectorTileFetcher { _, _, _, _ -> byteArrayOf(1, 2) }
            val downloader = VectorTileDownloader(store, fetcher, OkHttpClient())

            val outcomes = downloader.downloadTiles(areaId = 1L, tileUrlTemplate = template, tiles = someTiles).toList()

            assertEquals(someTiles.size.toLong(), outcomes.first().total)
            assertEquals(0, outcomes.first().completed)
            outcomes.zipWithNext { previous, next ->
                assertTrue(next.completed >= previous.completed)
            }
            val last = outcomes.last()
            assertEquals(last.total, last.completed)
        }

    @Test
    fun `downloadTiles ungzips bytes that still carry the gzip magic header before storing`() =
        runTest {
            val store = FakeVectorTileStore()
            val plain = byteArrayOf(10, 20, 30, 40)
            val fetcher = VectorTileFetcher { _, _, _, _ -> gzip(plain) }
            val downloader = VectorTileDownloader(store, fetcher, OkHttpClient())
            val tile = Triple(5, 10L, 20L)

            downloader.downloadTiles(areaId = 1L, tileUrlTemplate = template, tiles = setOf(tile)).toList()

            assertTrue(plain.contentEquals(store.tileBytes(5, 10, 20)))
        }

    @Test
    fun `downloadTiles stores already-plain bytes unchanged`() =
        runTest {
            val store = FakeVectorTileStore()
            val plain = byteArrayOf(1, 2, 3, 4)
            val fetcher = VectorTileFetcher { _, _, _, _ -> plain }
            val downloader = VectorTileDownloader(store, fetcher, OkHttpClient())
            val tile = Triple(5, 10L, 20L)

            downloader.downloadTiles(areaId = 1L, tileUrlTemplate = template, tiles = setOf(tile)).toList()

            assertTrue(plain.contentEquals(store.tileBytes(5, 10, 20)))
        }

    @Test
    fun `concurrency is bounded by the configured limit`() =
        runTest {
            val store = FakeVectorTileStore()
            val inFlight = AtomicInteger(0)
            val maxObserved = AtomicInteger(0)
            val fetcher =
                VectorTileFetcher { _, _, _, _ ->
                    val current = inFlight.incrementAndGet()
                    maxObserved.updateAndGet { prev -> maxOf(prev, current) }
                    delay(10)
                    inFlight.decrementAndGet()
                    byteArrayOf(1)
                }
            val manyTiles = (0 until 20L).map { Triple(5, it, 0L) }.toSet()
            val downloader = VectorTileDownloader(store, fetcher, OkHttpClient(), concurrency = 4)

            downloader.downloadTiles(areaId = 1L, tileUrlTemplate = template, tiles = manyTiles).toList()

            assertTrue("max observed concurrency was ${maxObserved.get()}", maxObserved.get() <= 4)
        }

    @Test
    fun `resolveTileUrlTemplate fetches the style then its TileJSON and extracts the tiles template`() =
        runTest {
            val styleUrl = "https://tiles.example.org/style.json"
            val tileJsonUrl = "https://tiles.example.org/tilejson.json"
            val style = """{"sources":{"openfreemap":{"type":"vector","url":"$tileJsonUrl"}}}"""
            val tileJson = """{"tiles":["$template"]}"""
            val callLog = mutableListOf<String>()
            val client = fakeClient(mapOf(styleUrl to style, tileJsonUrl to tileJson), callLog)
            val store = FakeVectorTileStore()
            val downloader = VectorTileDownloader(store, VectorTileFetcher { _, _, _, _ -> byteArrayOf() }, client)

            val resolved = downloader.resolveTileUrlTemplate(styleUrl)

            assertEquals(template, resolved)
            assertEquals(listOf(styleUrl, tileJsonUrl), callLog)
        }

    @Test
    fun `resolveTileUrlTemplate caches the result and does not refetch on a second call`() =
        runTest {
            val styleUrl = "https://tiles.example.org/style.json"
            val tileJsonUrl = "https://tiles.example.org/tilejson.json"
            val style = """{"sources":{"openfreemap":{"type":"vector","url":"$tileJsonUrl"}}}"""
            val tileJson = """{"tiles":["$template"]}"""
            val callLog = mutableListOf<String>()
            val client = fakeClient(mapOf(styleUrl to style, tileJsonUrl to tileJson), callLog)
            val store = FakeVectorTileStore()
            val downloader = VectorTileDownloader(store, VectorTileFetcher { _, _, _, _ -> byteArrayOf() }, client)

            downloader.resolveTileUrlTemplate(styleUrl)
            callLog.clear()
            val resolved = downloader.resolveTileUrlTemplate(styleUrl)

            assertEquals(template, resolved)
            assertTrue("expected no network calls on the cached path, got $callLog", callLog.isEmpty())
        }
}
