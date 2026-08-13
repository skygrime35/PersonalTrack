package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TileMathTest {
    // --- countTiles ---

    @Test
    fun `countTiles world bbox at z0 is exactly 1 tile`() {
        val world = GeoBounds(minLat = -85.0511, minLon = -180.0, maxLat = 85.0511, maxLon = 180.0)
        assertEquals(1L, TileMath.countTiles(world, minZoom = 0, maxZoom = 0))
    }

    @Test
    fun `countTiles world bbox sums to 4 pow z per level`() {
        val world = GeoBounds(minLat = -85.0511, minLon = -180.0, maxLat = 85.0511, maxLon = 180.0)
        // z0=1, z1=4, z2=16 -> 21 tiles total.
        assertEquals(21L, TileMath.countTiles(world, minZoom = 0, maxZoom = 2))
    }

    @Test
    fun `countTiles on a small bbox quadruples per extra zoom level (known XYZ tile geometry)`() {
        // This bbox is exactly the XYZ tile (x=0, y=0, z=2), shrunk a hair inward so floating-point
        // rounding at the tile edges can't push a coordinate into the neighboring tile. A single
        // tile always splits into exactly 4 children per extra zoom level (standard slippy-map math),
        // so this gives known, hand-verifiable multi-zoom counts without depending on real-world geography.
        val bounds = GeoBounds(minLat = 66.5143, minLon = -179.999, maxLat = 85.0501, maxLon = -90.001)

        assertEquals(1L, TileMath.countTiles(bounds, minZoom = 0, maxZoom = 0))
        assertEquals(1L, TileMath.countTiles(bounds, minZoom = 2, maxZoom = 2))
        assertEquals(4L, TileMath.countTiles(bounds, minZoom = 3, maxZoom = 3))
        assertEquals(16L, TileMath.countTiles(bounds, minZoom = 4, maxZoom = 4))
        // Multi-zoom range sums each level independently: 1 (z2) + 4 (z3) + 16 (z4) = 21.
        assertEquals(21L, TileMath.countTiles(bounds, minZoom = 2, maxZoom = 4))
    }

    @Test
    fun `countTiles rejects an inverted zoom range`() {
        val bounds = GeoBounds(minLat = 0.0, minLon = 0.0, maxLat = 1.0, maxLon = 1.0)
        try {
            TileMath.countTiles(bounds, minZoom = 5, maxZoom = 2)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    // --- enumerateTiles ---

    @Test
    fun `enumerateTiles cardinality matches countTiles`() {
        val cases =
            listOf(
                GeoBounds(minLat = -85.0511, minLon = -180.0, maxLat = 85.0511, maxLon = 180.0) to (0 to 2),
                GeoBounds(minLat = 48.8, minLon = 2.3, maxLat = 48.9, maxLon = 2.4) to (10 to 12),
                GeoBounds(minLat = 40.0, minLon = -5.0, maxLat = 45.0, maxLon = 5.0) to (3 to 6),
            )
        for ((bounds, zoomRange) in cases) {
            val (minZoom, maxZoom) = zoomRange
            val expected = TileMath.countTiles(bounds, minZoom, maxZoom)
            val actual = TileMath.enumerateTiles(bounds, minZoom, maxZoom).count().toLong()
            assertEquals(expected, actual)
        }
    }

    @Test
    fun `enumerateTiles exact bounds of a known bbox at a given zoom`() {
        // Same tile-aligned bbox as the quadrupling test above, at z3: known to split into
        // exactly the 4 children of tile (x=0, y=0, z=2), i.e. x in [0,1], y in [0,1].
        val bounds = GeoBounds(minLat = 66.5143, minLon = -179.999, maxLat = 85.0501, maxLon = -90.001)
        val tiles = TileMath.enumerateTiles(bounds, minZoom = 3, maxZoom = 3).toSet()
        assertEquals(setOf(Triple(3, 0L, 0L), Triple(3, 1L, 0L), Triple(3, 0L, 1L), Triple(3, 1L, 1L)), tiles)
    }

    @Test
    fun `enumerateTiles is lazy - taking a prefix of a huge bbox does not materialize everything`() {
        val world = GeoBounds(minLat = -85.0511, minLon = -180.0, maxLat = 85.0511, maxLon = 180.0)
        // z0..z20 would be billions of tiles; take(1) must return immediately without OOM/timeout.
        val first = TileMath.enumerateTiles(world, minZoom = 0, maxZoom = 20).take(1).toList()
        assertEquals(1, first.size)
    }

    // --- clamping / edge cases ---

    @Test
    fun `latToTileY clamps latitudes near the poles`() {
        val z = 10
        val nearPoleY = TileMath.latToTileY(89.0, z)
        val clampedMaxY = TileMath.latToTileY(TileMath.MAX_WEB_MERCATOR_LAT, z)
        assertEquals(clampedMaxY, nearPoleY)
        assertTrue(nearPoleY in 0 until (1L shl z))
    }

    @Test
    fun `lonToTileX at plus and minus 180 degrees stays within valid tile column range`() {
        val z = 8
        val n = 1L shl z
        assertTrue(TileMath.lonToTileX(180.0, z) in 0 until n)
        assertTrue(TileMath.lonToTileX(-180.0, z) in 0 until n)
    }

    @Test
    fun `degenerate point bbox covers exactly one tile per zoom level`() {
        val point = GeoBounds(minLat = 45.0, minLon = 5.0, maxLat = 45.0, maxLon = 5.0)
        for (z in 0..10) {
            assertEquals(1L, TileMath.tilesAtZoom(point, z))
        }
    }

    // --- tileBounds ---

    @Test
    fun `tileBounds round-trips through tileRange for a point at the center of a tile`() {
        // Take a known tile, compute its bounds, then verify a point at the center of that bbox
        // maps back to the exact same tile via lonToTileX/latToTileY.
        val z = 10
        val x = 512L
        val y = 300L
        val bounds = TileMath.tileBounds(z, x, y)

        val centerLat = (bounds.minLat + bounds.maxLat) / 2.0
        val centerLon = (bounds.minLon + bounds.maxLon) / 2.0

        assertEquals(x, TileMath.lonToTileX(centerLon, z))
        assertEquals(y, TileMath.latToTileY(centerLat, z))
    }

    @Test
    fun `tileBounds of the z0 world tile spans the full mercator extent`() {
        val bounds = TileMath.tileBounds(z = 0, x = 0L, y = 0L)
        assertEquals(-180.0, bounds.minLon, 1e-9)
        assertEquals(180.0, bounds.maxLon, 1e-9)
        assertEquals(TileMath.MAX_WEB_MERCATOR_LAT, bounds.maxLat, 1e-6)
        assertEquals(-TileMath.MAX_WEB_MERCATOR_LAT, bounds.minLat, 1e-6)
    }

    @Test
    fun `tileBounds feeding back into tileRange yields exactly the source tile`() {
        val z = 8
        val x = 40L
        val y = 90L
        val bounds = TileMath.tileBounds(z, x, y)
        val range = TileMath.tileRange(bounds, z)
        assertEquals(TileRange(z, x, x, y, y), range)
    }

    @Test
    fun `tileBounds is well-ordered - minLat less than maxLat, minLon less than maxLon`() {
        val cases = listOf(Triple(5, 1L, 1L), Triple(12, 2050L, 1500L), Triple(0, 0L, 0L))
        for ((z, x, y) in cases) {
            val bounds = TileMath.tileBounds(z, x, y)
            assertTrue(bounds.minLat < bounds.maxLat)
            assertTrue(bounds.minLon < bounds.maxLon)
        }
    }
}
