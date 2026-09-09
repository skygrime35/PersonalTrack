package com.personaltrack.map.dem

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.personaltrack.map.TileMath
import com.personaltrack.stats.elevation.DemSampler
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * [DemSampler] backed by the Terrarium elevation tiles already downloaded for the 3D relief
 * ([DemTileStore]) — the app's only offline source of ground truth for altitude, and far steadier
 * than a single GNSS fix (~3-6 m RMSE against tens of metres of vertical GPS noise).
 *
 * Terrarium encodes elevation in the pixel itself: `metres = R * 256 + G + B / 256 - 32768`, which
 * makes a tile a plain 256x256 height raster once decoded. Sampling bilinearly between the four
 * texels around the point (crossing into the neighbouring tile when the point sits near an edge)
 * keeps the elevation profile continuous instead of stepping by whole DEM cells.
 *
 * Not a general-purpose elevation service: it answers only inside downloaded offline areas, and
 * returns null everywhere else rather than guessing.
 */
class TerrariumSampler(
    private val store: DemTileStoreApi,
    private val zoom: Int = DemSpec.DEM_MAX_ZOOM_CAP,
) : DemSampler {
    /**
     * Decoded tiles, most-recently-used last. Four tiles bound the memory at ~1 MB while still
     * covering the 2x2 neighbourhood a point near a tile corner needs; a track walks tiles in
     * spatial order, so a larger cache buys almost nothing. Bitmaps are decoded, copied out and
     * recycled immediately — none is kept alive. A null value is a negative entry (tile absent or
     * undecodable), cached so a coverage edge does not cost one SQLite lookup per point.
     */
    private val decodedTiles =
        object : LinkedHashMap<Long, IntArray?>(TILE_CACHE_SIZE, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, IntArray?>): Boolean = size > TILE_CACHE_SIZE
        }

    /** Resolved zoom per top-zoom tile, or [NO_COVERAGE]; the probe below is the expensive part. */
    private val resolvedZooms = HashMap<Long, Int>()

    /**
     * Serialized: the caches are plain maps and a sampler is shared between the recording service
     * and whatever screen recomputes a profile. Contention is irrelevant — a sample is a memory
     * read plus, at worst, one primary-key SQLite lookup and one PNG decode.
     */
    @Synchronized
    override fun elevationMslAt(
        lat: Double,
        lon: Double,
    ): Double? {
        val z = resolveZoom(lat, lon)
        if (z == NO_COVERAGE) return null
        val worldSizePx = (1L shl z) * TILE_SIZE
        val worldX = mercatorFractionX(lon) * worldSizePx
        val worldY = mercatorFractionY(lat) * worldSizePx
        val ownTileX = Math.floorMod(floor(worldX).toLong(), worldSizePx) / TILE_SIZE
        val ownTileY = floor(worldY).toLong().coerceIn(0, worldSizePx - 1) / TILE_SIZE
        // -0.5 shifts to texel-centre coordinates: a point at the exact centre of a texel must
        // return that texel's value, not a blend with its right/bottom neighbours.
        val px = worldX - 0.5
        val py = worldY - 0.5
        val x0 = floor(px).toLong()
        val y0 = floor(py).toLong()
        val fx = px - x0
        val fy = py - y0
        val h00 = heightAt(z, x0, y0, ownTileX, ownTileY) ?: return null
        val h10 = heightAt(z, x0 + 1, y0, ownTileX, ownTileY) ?: h00
        val h01 = heightAt(z, x0, y0 + 1, ownTileX, ownTileY) ?: h00
        val h11 = heightAt(z, x0 + 1, y0 + 1, ownTileX, ownTileY) ?: h10
        val top = h00 * (1.0 - fx) + h10 * fx
        val bottom = h01 * (1.0 - fx) + h11 * fx
        return top * (1.0 - fy) + bottom * fy
    }

    /**
     * Highest zoom in `[floorZoom, zoom]` whose tile covering ([lat], [lon]) is stored, or
     * [NO_COVERAGE]. Probing stops at [MIN_SAMPLE_ZOOM] because every offline area downloads the
     * whole `z0..zN` pyramid: a z0-z9 tile covers an entire continent, so accepting one would hand
     * back a wildly generalized elevation for a point hundreds of kilometres outside any
     * downloaded area. The result is cached per top-zoom tile — a whole track usually resolves in
     * a handful of probes.
     */
    private fun resolveZoom(
        lat: Double,
        lon: Double,
    ): Int {
        val topX = TileMath.lonToTileX(lon, zoom)
        val topY = TileMath.latToTileY(lat, zoom)
        return resolvedZooms.getOrPut(tileKey(zoom, topX, topY)) {
            val floorZoom = minOf(MIN_SAMPLE_ZOOM, zoom)
            (zoom downTo floorZoom).firstOrNull { z ->
                val shift = zoom - z
                store.contains(z, (topX shr shift).toInt(), (topY shr shift).toInt())
            } ?: NO_COVERAGE
        }
    }

    /**
     * Terrarium height at global texel ([gx], [gy]) of zoom [z]. When that texel falls in a tile
     * that is not stored, it is clamped into ([ownTileX], [ownTileY]) — the point's own tile,
     * which [resolveZoom] guarantees exists. Clamping costs at most one DEM cell of horizontal
     * error at a coverage edge, which beats dropping the sample entirely.
     */
    private fun heightAt(
        z: Int,
        gx: Long,
        gy: Long,
        ownTileX: Long,
        ownTileY: Long,
    ): Double? {
        val worldSizePx = (1L shl z) * TILE_SIZE
        val wrappedX = Math.floorMod(gx, worldSizePx)
        val clampedY = gy.coerceIn(0, worldSizePx - 1)
        var tileX = wrappedX / TILE_SIZE
        var tileY = clampedY / TILE_SIZE
        var inTileX = (wrappedX % TILE_SIZE).toInt()
        var inTileY = (clampedY % TILE_SIZE).toInt()
        var pixels = tilePixels(z, tileX, tileY)
        if (pixels == null && (tileX != ownTileX || tileY != ownTileY)) {
            inTileX = (wrappedX - ownTileX * TILE_SIZE).coerceIn(0, TILE_SIZE - 1L).toInt()
            inTileY = (clampedY - ownTileY * TILE_SIZE).coerceIn(0, TILE_SIZE - 1L).toInt()
            tileX = ownTileX
            tileY = ownTileY
            pixels = tilePixels(z, tileX, tileY)
        }
        val argb = pixels?.get(inTileY * TILE_SIZE + inTileX) ?: return null
        val red = (argb shr 16) and 0xFF
        val green = (argb shr 8) and 0xFF
        val blue = argb and 0xFF
        return red * 256.0 + green + blue / 256.0 - TERRARIUM_OFFSET_METERS
    }

    /** Decoded ARGB pixels of tile ([z], [tileX], [tileY]), from the cache or from the store. */
    private fun tilePixels(
        z: Int,
        tileX: Long,
        tileY: Long,
    ): IntArray? {
        val key = tileKey(z, tileX, tileY)
        if (decodedTiles.containsKey(key)) return decodedTiles[key]
        val bytes = store.tileBytes(z, tileX.toInt(), tileY.toInt())
        val pixels = bytes?.let(::decodePixels)
        decodedTiles[key] = pixels
        return pixels
    }

    private fun decodePixels(bytes: ByteArray): IntArray? {
        val options =
            BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                // Terrarium payload is data, not artwork: a density rescale would resample the
                // heights, and premultiplication would scale the RGB channels carrying them.
                inScaled = false
                inPremultiplied = false
            }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        return try {
            if (bitmap.width != TILE_SIZE || bitmap.height != TILE_SIZE) {
                null
            } else {
                IntArray(TILE_SIZE * TILE_SIZE).also { bitmap.getPixels(it, 0, TILE_SIZE, 0, 0, TILE_SIZE, TILE_SIZE) }
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** Web Mercator X as a `[0, 1)` fraction of the world — [TileMath] only exposes whole tiles. */
    private fun mercatorFractionX(lon: Double): Double = (lon + HALF_TURN_DEGREES) / FULL_TURN_DEGREES

    /** Web Mercator Y as a `[0, 1)` fraction of the world, same projection as [TileMath.latToTileY]. */
    private fun mercatorFractionY(lat: Double): Double {
        val latRad = Math.toRadians(lat.coerceIn(-TileMath.MAX_WEB_MERCATOR_LAT, TileMath.MAX_WEB_MERCATOR_LAT))
        return (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0
    }

    private fun tileKey(
        z: Int,
        x: Long,
        y: Long,
    ): Long = (z.toLong() shl 56) or (x shl 28) or y

    companion object {
        /** Terrarium tiles are 256x256 by definition; anything else is treated as undecodable. */
        const val TILE_SIZE = 256

        /**
         * Below this zoom a texel spans more than ~110 m on the ground, coarser than the ~30 m
         * source data the tiles are built from, and low-zoom tiles cover far more than the
         * downloaded area (see [resolveZoom]).
         */
        const val MIN_SAMPLE_ZOOM = 10

        /** Terrarium's fixed bias, letting the format hold below-sea-level terrain unsigned. */
        private const val TERRARIUM_OFFSET_METERS = 32768.0

        private const val TILE_CACHE_SIZE = 4
        private const val LOAD_FACTOR = 0.75f
        private const val NO_COVERAGE = -1
        private const val HALF_TURN_DEGREES = 180.0
        private const val FULL_TURN_DEGREES = 360.0
    }
}
