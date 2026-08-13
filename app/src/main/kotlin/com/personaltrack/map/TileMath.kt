package com.personaltrack.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/**
 * The XYZ tile range covering a bbox at a single zoom level: `x` in `[minX, maxX]`, `y` in
 * `[minY, maxY]` (inclusive both ends), standard slippy-map indexing (origin top-left).
 */
data class TileRange(val z: Int, val minX: Long, val maxX: Long, val minY: Long, val maxY: Long) {
    val count: Long get() = (maxX - minX + 1) * (maxY - minY + 1)
}

/**
 * Pure slippy-map tile math (standard XYZ/Web-Mercator tiling): converting a [GeoBounds] into the
 * tile range it covers at a given zoom, counting tiles across a zoom range, and enumerating them.
 * No Android/MapLibre types involved — safe to call from anywhere, including before any map
 * surface exists.
 *
 * Latitude is clamped to [MAX_WEB_MERCATOR_LAT] (Web Mercator cannot represent the poles).
 * Longitude wraps the usual `[-180, 180]` range via `floor`, so a bbox with `minLon > maxLon`
 * (i.e. crossing the antimeridian) is NOT unwrapped into two ranges — it is treated as an
 * (empty or inverted) span between the two clamped tile columns, same as the code this was
 * extracted from. Callers must not pass antimeridian-crossing bboxes and expect wrap-around.
 */
object TileMath {
    /** Web Mercator's latitude limit — tiles cannot represent the poles; inputs are clamped to it. */
    const val MAX_WEB_MERCATOR_LAT = 85.05112877980659

    /** XYZ tile column for [lon] at zoom [z], clamped to the valid `[0, 2^z - 1]` range. */
    fun lonToTileX(
        lon: Double,
        z: Int,
    ): Long {
        val n = 1L shl z
        val x = floor((lon + 180.0) / 360.0 * n).toLong()
        return x.coerceIn(0, n - 1)
    }

    /** XYZ tile row for [lat] at zoom [z], clamped to the valid `[0, 2^z - 1]` range. */
    fun latToTileY(
        lat: Double,
        z: Int,
    ): Long {
        val n = 1L shl z
        val clampedLat = lat.coerceIn(-MAX_WEB_MERCATOR_LAT, MAX_WEB_MERCATOR_LAT)
        val latRad = Math.toRadians(clampedLat)
        val y = floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).toLong()
        return y.coerceIn(0, n - 1)
    }

    /** Inverse Web Mercator latitude for XYZ tile row [y] at zoom [z] (top edge of the tile). */
    private fun tileYToLat(
        y: Long,
        z: Int,
    ): Double {
        val n = 1L shl z
        val yFrac = y.toDouble() / n
        return Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * yFrac))))
    }

    /**
     * The [GeoBounds] covered by a single XYZ tile ([z], [x], [y]) — the inverse of [tileRange]
     * for a single-tile range. Needed to reconstruct a chunk's geographic extent from its stored
     * `gridZ/gridX/gridY` without persisting the bounds themselves.
     *
     * The returned bounds are HALF-OPEN made explicit: the right and bottom edges mathematically
     * belong to the neighboring tiles (floor-based [lonToTileX]/[latToTileY] would map them to
     * x+1 / y+1), so they are nudged inward by [TILE_EDGE_EPSILON_DEGREES]. That keeps
     * `tileRange(tileBounds(z, x, y), z)` an exact single-tile round trip and keeps a chunk's
     * content-tile enumeration from bleeding one extra row/column into adjacent chunks.
     */
    fun tileBounds(
        z: Int,
        x: Long,
        y: Long,
    ): GeoBounds {
        val n = 1L shl z
        val minLon = x.toDouble() / n * 360.0 - 180.0
        val maxLon = (x + 1).toDouble() / n * 360.0 - 180.0 - TILE_EDGE_EPSILON_DEGREES
        val maxLat = tileYToLat(y, z) // smaller row -> larger (top) latitude
        val minLat = tileYToLat(y + 1, z) + TILE_EDGE_EPSILON_DEGREES
        return GeoBounds(minLat = minLat, minLon = minLon, maxLat = maxLat, maxLon = maxLon)
    }

    /** Far below any tile size this app handles (a z22 tile is ~1e-4 degrees wide). */
    private const val TILE_EDGE_EPSILON_DEGREES = 1e-9

    /** The [TileRange] of XYZ tiles covering [bounds] at zoom [z]. */
    fun tileRange(
        bounds: GeoBounds,
        z: Int,
    ): TileRange {
        val minX = lonToTileX(bounds.minLon, z)
        val maxX = lonToTileX(bounds.maxLon, z)
        val minY = latToTileY(bounds.maxLat, z) // max latitude -> smaller (top) row
        val maxY = latToTileY(bounds.minLat, z) // min latitude -> larger (bottom) row
        return TileRange(z, minX, maxX, minY, maxY)
    }

    /** Number of XYZ tiles covering [bounds] at zoom [z]. Equivalent to `tileRange(bounds, z).count`. */
    fun tilesAtZoom(
        bounds: GeoBounds,
        z: Int,
    ): Long = tileRange(bounds, z).count

    /**
     * Exact count of XYZ tiles covering [bounds] for every zoom level in [minZoom]..[maxZoom]
     * (inclusive).
     */
    fun countTiles(
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
    ): Long {
        require(minZoom in 0..22) { "minZoom out of range: $minZoom" }
        require(maxZoom in 0..22) { "maxZoom out of range: $maxZoom" }
        require(minZoom <= maxZoom) { "minZoom ($minZoom) must be <= maxZoom ($maxZoom)" }
        var total = 0L
        for (z in minZoom..maxZoom) {
            total += tilesAtZoom(bounds, z)
        }
        return total
    }

    /**
     * Lazily enumerates every `(z, x, y)` tile coordinate covering [bounds] across [minZoom]..[maxZoom]
     * (inclusive). Nothing is materialized until the sequence is consumed, so callers can `take` a
     * prefix of an arbitrarily large enumeration without paying for the rest.
     */
    fun enumerateTiles(
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
    ): Sequence<Triple<Int, Long, Long>> {
        require(minZoom in 0..22) { "minZoom out of range: $minZoom" }
        require(maxZoom in 0..22) { "maxZoom out of range: $maxZoom" }
        require(minZoom <= maxZoom) { "minZoom ($minZoom) must be <= maxZoom ($maxZoom)" }
        return sequence {
            for (z in minZoom..maxZoom) {
                val range = tileRange(bounds, z)
                for (x in range.minX..range.maxX) {
                    for (y in range.minY..range.maxY) {
                        yield(Triple(z, x, y))
                    }
                }
            }
        }
    }
}
