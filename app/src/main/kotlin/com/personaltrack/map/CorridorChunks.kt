package com.personaltrack.map

import com.personaltrack.core.Geo

/**
 * Pure conversion from GPS trip points to the set of "grid chunks" (XYZ tiles at a fixed
 * `chunkGridZoom`, distinct from the DEM/vector zooms downloaded inside each chunk's extent) that
 * a corridor of radius [radiusMeters] around those points touches. No Android import — same pure
 * family as [TileMath]/[com.personaltrack.core.Geo].
 *
 * Chunk identity reuses the `Triple<Int, Long, Long>` (`z`, `x`, `y`) convention already
 * established by [TileMath.enumerateTiles] — no new parallel coordinate type. Conversion to the
 * string `chunkKey` (`"c/{gridZ}/{gridX}/{gridY}"`) only happens at the Room persistence boundary,
 * not here.
 *
 * **Antimeridian**: inherits [TileMath]'s documented limitation — [Geo.boundsAround] does not
 * unwrap a bbox that crosses ±180°, so a corridor point near the antimeridian silently yields an
 * incomplete (never crashing) set of chunks. Not fixed here, same posture as the rest of the tile
 * math in this codebase.
 */
object CorridorChunks {
    /**
     * The set of grid chunks at zoom [gridZ] covering the disk of radius [radiusMeters] around a
     * single point ([lat], [lon]). Called once per incoming GPS fix, so kept cheap: one bbox
     * computation and one small tile-range enumeration, no allocation beyond the result set.
     */
    fun chunksForPoint(
        lat: Double,
        lon: Double,
        gridZ: Int,
        radiusMeters: Double,
    ): Set<Triple<Int, Long, Long>> {
        val bounds = Geo.boundsAround(lat, lon, radiusMeters)
        val range = TileMath.tileRange(bounds, gridZ)
        val chunks = mutableSetOf<Triple<Int, Long, Long>>()
        for (x in range.minX..range.maxX) {
            for (y in range.minY..range.maxY) {
                chunks.add(Triple(gridZ, x, y))
            }
        }
        return chunks
    }

    /**
     * The union of [chunksForPoint] over every point of a full trip. Callers needing incremental
     * (point-by-point, e.g. live tracking) behavior should call [chunksForPoint] directly per fix
     * instead of re-deriving the whole trip's set each time; this entry point is for the one-shot
     * backfill/end-of-trip case where the full point list is already available. Deduplication
     * across points (e.g. a stationary or slow-moving stretch touching the same chunk repeatedly)
     * is free via the `Set` union.
     */
    fun chunksForTrip(
        points: List<Pair<Double, Double>>,
        gridZ: Int,
        radiusMeters: Double,
    ): Set<Triple<Int, Long, Long>> {
        val chunks = mutableSetOf<Triple<Int, Long, Long>>()
        for ((lat, lon) in points) {
            chunks.addAll(chunksForPoint(lat, lon, gridZ, radiusMeters))
        }
        return chunks
    }
}
