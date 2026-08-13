package com.personaltrack.map.vector

import com.personaltrack.map.dem.TileDownloadOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream

/**
 * The one thing that touches the network for a single vector tile. Throws [IOException] on
 * failure. [tileUrlTemplate] carries the `{z}/{x}/{y}` (or `.pbf`-suffixed) placeholders resolved
 * once by [VectorTileDownloader.resolveTileUrlTemplate] from a style's TileJSON.
 */
fun interface VectorTileFetcher {
    suspend fun fetch(
        z: Int,
        x: Long,
        y: Long,
        tileUrlTemplate: String,
    ): ByteArray
}

/**
 * Fetches one vector tile over [client] by substituting `{z}`/`{x}`/`{y}` into the caller-supplied
 * template. OkHttp transparently gunzips a response served with `Content-Encoding: gzip` before
 * `body.bytes()` returns — no manual `Accept-Encoding` header, no manual ungzip needed for that
 * case. This fetcher does **not** attempt to ungzip: [VectorTileDownloader] does that defensively
 * right before storing, since a server could still hand back gzip-magic bytes without the header
 * OkHttp relies on (e.g. a proxy that strips `Content-Encoding` but not the body).
 */
class OkHttpVectorTileFetcher(private val client: OkHttpClient) : VectorTileFetcher {
    override suspend fun fetch(
        z: Int,
        x: Long,
        y: Long,
        tileUrlTemplate: String,
    ): ByteArray =
        withContext(Dispatchers.IO) {
            val url =
                tileUrlTemplate
                    .replace("{z}", z.toString())
                    .replace("{x}", x.toString())
                    .replace("{y}", y.toString())
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (response.code != 200) {
                    throw IOException("Vector tile fetch failed for $z/$x/$y: HTTP ${response.code}")
                }
                response.body?.bytes() ?: throw IOException("Vector tile fetch for $z/$x/$y returned an empty body")
            }
        }
}

/**
 * Downloads OpenFreeMap vector tiles into [store], mirroring
 * [com.personaltrack.map.dem.DemDownloader] (Semaphore-bounded concurrency, per-tile retries,
 * never-throwing [downloadTiles]) plus two things specific to vector tiles:
 * - [resolveTileUrlTemplate] resolves and caches (in [store]'s `meta` table) the `{z}/{x}/{y}`
 *   tile URL template embedded in a style's TileJSON, so it is fetched at most once per style.
 * - Every fetched tile is defensively ungzipped (by gzip magic bytes `1f 8b`, not by trusting a
 *   header) before [VectorTileStoreApi.put], so bytes handed to the store are always the plain,
 *   already-decompressed protobuf the store's contract promises.
 */
class VectorTileDownloader(
    private val store: VectorTileStoreApi,
    private val fetcher: VectorTileFetcher,
    private val client: OkHttpClient,
    private val concurrency: Int = 4,
    private val maxAttemptsPerTile: Int = 3,
) {
    /**
     * Resolves the `{z}/{x}/{y}` tile URL template for [styleUrl]'s vector source, fetching and
     * parsing the style JSON then its referenced TileJSON on first call, and reading the cached
     * result from [store]'s `meta` table on every subsequent call — resolved once, never
     * reinvalidated (public, stable infra; not a TTL'd cache).
     *
     * Cached per [styleUrl] rather than under one global key: it isn't known without a real fetch
     * whether every OpenFreeMap style (light/dark/etc.) shares the same vector source, so each
     * style gets its own cache entry until that is verified against the live service.
     */
    suspend fun resolveTileUrlTemplate(styleUrl: String): String {
        val metaKey = "tile_url_template:$styleUrl"
        store.metaGet(metaKey)?.let { return String(it, Charsets.UTF_8) }
        val template = fetchTileUrlTemplate(styleUrl)
        store.metaPut(metaKey, template.toByteArray(Charsets.UTF_8))
        return template
    }

    private suspend fun fetchTileUrlTemplate(styleUrl: String): String =
        withContext(Dispatchers.IO) {
            val style = JSONObject(fetchText(styleUrl))
            val sources = style.getJSONObject("sources")
            val vectorSourceKey =
                sources.keys().asSequence().firstOrNull { sources.getJSONObject(it).optString("type") == "vector" }
                    ?: throw IOException("Style $styleUrl has no vector source")
            val tileJsonUrl = sources.getJSONObject(vectorSourceKey).getString("url")
            val tileJson = JSONObject(fetchText(tileJsonUrl))
            val tiles = tileJson.getJSONArray("tiles")
            if (tiles.length() == 0) throw IOException("TileJSON at $tileJsonUrl has an empty tiles array")
            tiles.getString(0)
        }

    private fun fetchText(url: String): String {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200) throw IOException("Fetch failed for $url: HTTP ${response.code}")
            return response.body?.string() ?: throw IOException("Fetch for $url returned an empty body")
        }
    }

    /**
     * Downloads exactly [tiles] into [store], bounded to [concurrency] simultaneous fetches.
     * Never throws: a tile that exhausts [maxAttemptsPerTile] retries is counted in
     * [TileDownloadOutcome.failed] instead of failing the whole batch — every tile is always
     * counted as "processed" so [TileDownloadOutcome.completed] reaches [TileDownloadOutcome.total]
     * regardless of individual failures. Tiles that do succeed are kept in [store] even if others
     * in the same batch fail.
     */
    fun downloadTiles(
        areaId: Long,
        tileUrlTemplate: String,
        tiles: Set<Triple<Int, Long, Long>>,
    ): Flow<TileDownloadOutcome> =
        channelFlow {
            val total = tiles.size.toLong()
            val completed = AtomicLong(0)
            val bytes = AtomicLong(0)
            val failed = AtomicLong(0)
            send(TileDownloadOutcome(0, total, 0, 0))

            val semaphore = Semaphore(concurrency)
            for ((z, x, y) in tiles) {
                launch {
                    semaphore.withPermit {
                        try {
                            downloadOneTile(areaId, z, x, y, tileUrlTemplate, bytes)
                        } catch (expected: IOException) {
                            failed.incrementAndGet()
                        }
                    }
                    val done = completed.incrementAndGet()
                    send(TileDownloadOutcome(done, total, bytes.get(), failed.get()))
                }
            }
        }

    /**
     * Shared retry helper for a single tile: skips the fetch (registering ownership only) if
     * already present in [store], otherwise retries up to [maxAttemptsPerTile] times. Always
     * throws the last [IOException] on terminal failure — [downloadTiles] catches it.
     */
    private suspend fun downloadOneTile(
        areaId: Long,
        z: Int,
        x: Long,
        y: Long,
        tileUrlTemplate: String,
        bytes: AtomicLong,
    ) {
        if (store.contains(z, x.toInt(), y.toInt())) {
            store.registerOwnership(z, x.toInt(), y.toInt(), areaId)
            return
        }

        var attempt = 0
        var lastError: IOException? = null
        while (attempt < maxAttemptsPerTile) {
            attempt++
            try {
                val data = degzipIfNeeded(fetcher.fetch(z, x, y, tileUrlTemplate))
                store.put(z, x.toInt(), y.toInt(), data, areaId)
                bytes.addAndGet(data.size.toLong())
                return
            } catch (e: IOException) {
                lastError = e
                if (attempt < maxAttemptsPerTile) delay(500L * attempt)
            }
        }
        throw lastError ?: IOException("Vector tile fetch failed for $z/$x/$y with no recorded error")
    }

    private companion object {
        /**
         * Ungzips [data] if it starts with the gzip magic bytes `1f 8b`, otherwise returns it
         * unchanged. Defensive: OkHttp already transparently ungzips a `Content-Encoding: gzip`
         * response before [OkHttpVectorTileFetcher] sees `body.bytes()`, but this guards the case
         * where the bytes are still gzipped (header stripped by a proxy, or a differently-behaved
         * [VectorTileFetcher] fake/impl) so [VectorTileStoreApi.put] always receives plain bytes.
         */
        fun degzipIfNeeded(data: ByteArray): ByteArray {
            if (data.size < 2 || data[0] != 0x1f.toByte() || data[1] != 0x8b.toByte()) return data
            return GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
        }
    }
}
