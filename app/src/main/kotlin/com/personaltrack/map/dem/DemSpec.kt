package com.personaltrack.map.dem

import com.personaltrack.map.GeoBounds
import com.personaltrack.map.TileEstimate
import com.personaltrack.map.TileMath

/**
 * Pure constants/derivations for sizing a DEM (Terrarium elevation) download, mirroring
 * [com.personaltrack.map.OfflineAreaManager]'s vector-tile estimate but with its own zoom cap
 * and per-tile byte size. No Android/network types involved — safe to call before any download
 * starts, same split as [com.personaltrack.map.Map3dSpec].
 */
object DemSpec {
    /** Terrarium tiles exist from zoom 0; nothing lower is meaningful for elevation data. */
    const val DEM_MIN_ZOOM = 0

    /**
     * DEM zoom never goes past this, regardless of the offline area's own vector max zoom.
     * MapLibre GL JS's `setTerrain` upsamples the raster-dem source itself when the camera is
     * closer than the source's own max zoom — visually, z13+ terrain tiles buy nothing over
     * upsampled z12 ones, while each extra level roughly quadruples the tile count (and thus the
     * download). Capping at z12 keeps DEM downloads proportionate to what the renderer can
     * actually use.
     */
    const val DEM_MAX_ZOOM_CAP = 12

    /**
     * Average size of one Terrarium tile, calibrated against real downloaded PNGs: a 256px
     * terrarium tile (elevation encoded in RGB, one value per pixel) typically runs 30-60 KB
     * depending on terrain complexity. Deliberately separate from
     * [com.personaltrack.map.OfflineAreaManager]'s `BYTES_PER_TILE` (40 KB), which calibrates
     * vector/raster basemap tiles, not elevation rasters.
     */
    const val BYTES_PER_DEM_TILE = 45_000L

    /** [estimate] refuses outright past this many tiles — same refusal shape as the vector-tile estimate. */
    const val DEM_TILE_REFUSAL_COUNT = 30_000L

    /** The effective DEM max zoom for an area whose own (vector) max zoom is [areaMaxZoom] — never past [DEM_MAX_ZOOM_CAP]. */
    fun demMaxZoom(areaMaxZoom: Int): Int = minOf(areaMaxZoom, DEM_MAX_ZOOM_CAP)

    /**
     * Tile count/size estimate for the DEM download backing an offline area of [bounds] and
     * [areaMaxZoom], refusing past [DEM_TILE_REFUSAL_COUNT] tiles (must-have #4's estimate-before-
     * download, applied to the DEM side of an area).
     */
    fun estimate(
        bounds: GeoBounds,
        areaMaxZoom: Int,
    ): TileEstimate {
        val count = TileMath.countTiles(bounds, DEM_MIN_ZOOM, demMaxZoom(areaMaxZoom))
        return if (count > DEM_TILE_REFUSAL_COUNT) {
            TileEstimate.TooLarge(count, DEM_TILE_REFUSAL_COUNT)
        } else {
            TileEstimate.Ok(count, count * BYTES_PER_DEM_TILE)
        }
    }
}
