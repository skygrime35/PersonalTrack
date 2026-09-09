package com.personaltrack.stats.elevation

/**
 * Terrain elevation at an arbitrary coordinate, read from whatever DEM data is available offline.
 *
 * Kept in `stats/` as a pure interface so [ElevationPipeline] never sees the tile store, the PNG
 * decoding or anything Android; the real implementation is
 * `com.personaltrack.map.dem.TerrariumSampler`, and tests substitute a lambda.
 */
fun interface DemSampler {
    /**
     * Terrain elevation at ([lat], [lon]) in metres above mean sea level — the same datum
     * [Geoid.mslFromEllipsoid] produces, so the two are directly comparable — or null when no DEM
     * tile covers the point (outside every downloaded offline area).
     *
     * Callers may invoke this once per track point, so implementations are expected to cache; it
     * is not required to be cheap enough for a UI frame callback.
     */
    fun elevationMslAt(
        lat: Double,
        lon: Double,
    ): Double?
}
