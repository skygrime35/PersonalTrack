package com.personaltrack.map.dem

import com.personaltrack.map.DownloadProgress
import com.personaltrack.map.GeoBounds
import com.personaltrack.map.Map3dSpec
import com.personaltrack.map.TileMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** The one thing that touches the network. Throws IOException on failure. */
fun interface DemTileFetcher {
    suspend fun fetch(
        z: Int,
        x: Long,
        y: Long,
    ): ByteArray
}

/** Fetches one Terrarium tile over [client], built from [Map3dSpec.TERRARIUM_TILE_URL]'s `{z}/{x}/{y}` placeholders. */
class OkHttpDemTileFetcher(private val client: OkHttpClient) : DemTileFetcher {
    override suspend fun fetch(
        z: Int,
        x: Long,
        y: Long,
    ): ByteArray =
        withContext(Dispatchers.IO) {
            val url =
                Map3dSpec.TERRARIUM_TILE_URL
                    .replace("{z}", z.toString())
                    .replace("{x}", x.toString())
                    .replace("{y}", y.toString())
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (response.code != 200) {
                    throw IOException("DEM tile fetch failed for $z/$x/$y: HTTP ${response.code}")
                }
                response.body?.bytes() ?: throw IOException("DEM tile fetch for $z/$x/$y returned an empty body")
            }
        }
}

/**
 * Downloads every Terrarium DEM tile covering an offline area's bounds/zoom range into
 * [store], bounded to [concurrency] simultaneous fetches. Idempotent: a tile already present in
 * [store] is not re-fetched — only its ownership by [areaId] is (re-)registered — so re-running a
 * failed or partial download picks up where it left off instead of re-downloading everything.
 */
class DemDownloader(
    private val store: DemTileStoreApi,
    private val fetcher: DemTileFetcher,
    private val concurrency: Int = 4,
    private val maxAttemptsPerTile: Int = 3,
) {
    /**
     * Emits a cumulative [DownloadProgress] per tile processed (the first emission is `(0, total,
     * 0)`). Throws the [IOException] of the first tile that exhausts [maxAttemptsPerTile] retries
     * — the flow terminates in failure rather than silently completing partial.
     */
    fun download(
        areaId: Long,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
    ): Flow<DownloadProgress> =
        channelFlow {
            val total = TileMath.countTiles(bounds, minZoom, maxZoom)
            val completed = AtomicLong(0)
            val bytes = AtomicLong(0)
            send(DownloadProgress(0, total, 0))

            val semaphore = Semaphore(concurrency)
            val jobs =
                TileMath.enumerateTiles(bounds, minZoom, maxZoom).map { (z, x, y) ->
                    async {
                        semaphore.withPermit {
                            downloadOneTile(areaId, z, x, y, bytes)
                        }
                        val done = completed.incrementAndGet()
                        send(DownloadProgress(done, total, bytes.get()))
                    }
                }.toList()

            jobs.awaitAll()
        }

    private suspend fun downloadOneTile(
        areaId: Long,
        z: Int,
        x: Long,
        y: Long,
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
                val data = fetcher.fetch(z, x, y)
                store.put(z, x.toInt(), y.toInt(), data, areaId)
                bytes.addAndGet(data.size.toLong())
                return
            } catch (e: IOException) {
                lastError = e
                if (attempt < maxAttemptsPerTile) delay(500L * attempt)
            }
        }
        throw lastError ?: IOException("DEM tile fetch failed for $z/$x/$y with no recorded error")
    }
}
