package com.personaltrack.map.dem

import com.personaltrack.map.GeoBounds
import com.personaltrack.map.TileEstimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemSpecTest {
    @Test
    fun `demMaxZoom caps at DEM_MAX_ZOOM_CAP`() {
        assertEquals(DemSpec.DEM_MAX_ZOOM_CAP, DemSpec.demMaxZoom(16))
    }

    @Test
    fun `demMaxZoom passes through an area max zoom below the cap`() {
        assertEquals(10, DemSpec.demMaxZoom(10))
    }

    @Test
    fun `estimate is Ok with size equal to count times BYTES_PER_DEM_TILE for a small bbox`() {
        val bounds = GeoBounds(minLat = 48.85, minLon = 2.34, maxLat = 48.86, maxLon = 2.35)

        val result = DemSpec.estimate(bounds, areaMaxZoom = 10)

        require(result is TileEstimate.Ok)
        assertEquals(result.tileCount * DemSpec.BYTES_PER_DEM_TILE, result.sizeBytes)
        assertTrue(result.tileCount > 0)
    }

    @Test
    fun `estimate refuses past DEM_TILE_REFUSAL_COUNT for the whole world`() {
        val worldBounds = GeoBounds(minLat = -85.0, minLon = -180.0, maxLat = 85.0, maxLon = 180.0)

        val result = DemSpec.estimate(worldBounds, areaMaxZoom = DemSpec.DEM_MAX_ZOOM_CAP)

        require(result is TileEstimate.TooLarge)
        assertEquals(DemSpec.DEM_TILE_REFUSAL_COUNT, result.limit)
        assertTrue(result.tileCount > DemSpec.DEM_TILE_REFUSAL_COUNT)
    }

    @Test
    fun `estimate never counts tiles below DEM_MIN_ZOOM`() {
        val bounds = GeoBounds(minLat = 48.85, minLon = 2.34, maxLat = 48.86, maxLon = 2.35)

        val result = DemSpec.estimate(bounds, areaMaxZoom = 0)

        require(result is TileEstimate.Ok)
        // At areaMaxZoom 0, only zoom level 0 (DEM_MIN_ZOOM..0) contributes: exactly 1 tile.
        assertEquals(1L, result.tileCount)
    }
}
