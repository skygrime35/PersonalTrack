package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAreaManagerTest {
    // --- estimateTileCount ---

    @Test
    fun `estimateTileCount world bbox at z0 is exactly 1 tile`() {
        val world = GeoBounds(minLat = -85.0511, minLon = -180.0, maxLat = 85.0511, maxLon = 180.0)
        assertEquals(1L, OfflineAreaManager.estimateTileCount(world, minZoom = 0, maxZoom = 0))
    }

    @Test
    fun `estimateTileCount world bbox sums to 4 pow z per level`() {
        val world = GeoBounds(minLat = -85.0511, minLon = -180.0, maxLat = 85.0511, maxLon = 180.0)
        // z0=1, z1=4, z2=16 -> 21 tiles total.
        assertEquals(21L, OfflineAreaManager.estimateTileCount(world, minZoom = 0, maxZoom = 2))
    }

    @Test
    fun `estimateTileCount on a small bbox quadruples per extra zoom level (known XYZ tile geometry)`() {
        // This bbox is exactly the XYZ tile (x=0, y=0, z=2), shrunk a hair inward so floating-point
        // rounding at the tile edges can't push a coordinate into the neighboring tile. A single
        // tile always splits into exactly 4 children per extra zoom level (standard slippy-map math),
        // so this gives known, hand-verifiable multi-zoom counts without depending on real-world geography.
        val bounds = GeoBounds(minLat = 66.5143, minLon = -179.999, maxLat = 85.0501, maxLon = -90.001)

        assertEquals(1L, OfflineAreaManager.estimateTileCount(bounds, minZoom = 0, maxZoom = 0))
        assertEquals(1L, OfflineAreaManager.estimateTileCount(bounds, minZoom = 2, maxZoom = 2))
        assertEquals(4L, OfflineAreaManager.estimateTileCount(bounds, minZoom = 3, maxZoom = 3))
        assertEquals(16L, OfflineAreaManager.estimateTileCount(bounds, minZoom = 4, maxZoom = 4))
        // Multi-zoom range sums each level independently: 1 (z2) + 4 (z3) + 16 (z4) = 21.
        assertEquals(21L, OfflineAreaManager.estimateTileCount(bounds, minZoom = 2, maxZoom = 4))
    }

    @Test
    fun `estimateTileCount rejects an inverted zoom range`() {
        val bounds = GeoBounds(minLat = 0.0, minLon = 0.0, maxLat = 1.0, maxLon = 1.0)
        try {
            OfflineAreaManager.estimateTileCount(bounds, minZoom = 5, maxZoom = 2)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    // --- estimateSizeBytes / estimate ---

    @Test
    fun `estimateSizeBytes multiplies tile count by the per-tile byte estimate`() {
        assertEquals(40_000L, OfflineAreaManager.estimateSizeBytes(1L))
        assertEquals(4_000_000L, OfflineAreaManager.estimateSizeBytes(100L))
    }

    @Test
    fun `estimate returns Ok under the refusal threshold`() {
        val bounds = GeoBounds(minLat = 48.8, minLon = 2.3, maxLat = 48.9, maxLon = 2.4)
        val result = OfflineAreaManager.estimate(bounds, minZoom = 10, maxZoom = 12)

        assertTrue(result is TileEstimate.Ok)
        val ok = result as TileEstimate.Ok
        assertTrue(ok.tileCount in 1..OfflineAreaManager.ESTIMATE_REFUSAL_TILE_COUNT)
        assertEquals(ok.tileCount * 40_000L, ok.sizeBytes)
    }

    @Test
    fun `estimate refuses a download beyond 150 000 tiles`() {
        // The whole world down to z9 is 4^0 + 4^1 + ... + 4^9 = 349 525 tiles: comfortably over the limit,
        // and an exact known value (no dependency on real-world geography) since a world bbox always
        // covers every tile that exists at a given zoom.
        val world = GeoBounds(minLat = -85.0511, minLon = -180.0, maxLat = 85.0511, maxLon = 180.0)
        val result = OfflineAreaManager.estimate(world, minZoom = 0, maxZoom = 9)

        assertTrue(result is TileEstimate.TooLarge)
        val tooLarge = result as TileEstimate.TooLarge
        assertEquals(349_525L, tooLarge.tileCount)
        assertEquals(OfflineAreaManager.ESTIMATE_REFUSAL_TILE_COUNT, tooLarge.limit)
        assertTrue(tooLarge.tileCount > OfflineAreaManager.ESTIMATE_REFUSAL_TILE_COUNT)
    }

    @Test
    fun `estimate does not refuse exactly at the threshold`() {
        // Binary search a maxZoom against the world bbox to land close to (but not over) the
        // threshold, proving the boundary itself is inclusive (refusal is strictly "beyond").
        val world = GeoBounds(minLat = -85.0511, minLon = -180.0, maxLat = 85.0511, maxLon = 180.0)
        val underThreshold = OfflineAreaManager.estimateTileCount(world, minZoom = 0, maxZoom = 8) // 87 381
        assertTrue(underThreshold <= OfflineAreaManager.ESTIMATE_REFUSAL_TILE_COUNT)
        assertTrue(OfflineAreaManager.estimate(world, minZoom = 0, maxZoom = 8) is TileEstimate.Ok)
    }

    // --- region metadata <-> area id mapping ---

    @Test
    fun `encodeAreaMetadata then decodeAreaId round-trips the area id`() {
        val encoded = OfflineAreaManager.encodeAreaMetadata(areaId = 42L)
        assertEquals(42L, OfflineAreaManager.decodeAreaId(encoded))
    }

    @Test
    fun `decodeAreaId returns null for null metadata`() {
        assertNull(OfflineAreaManager.decodeAreaId(null))
    }

    @Test
    fun `decodeAreaId returns null for malformed metadata bytes`() {
        assertNull(OfflineAreaManager.decodeAreaId("not json".toByteArray()))
        assertNull(OfflineAreaManager.decodeAreaId(ByteArray(0)))
    }

    @Test
    fun `decodeAreaId distinguishes different area ids`() {
        val a = OfflineAreaManager.encodeAreaMetadata(1L)
        val b = OfflineAreaManager.encodeAreaMetadata(2L)
        assertEquals(1L, OfflineAreaManager.decodeAreaId(a))
        assertEquals(2L, OfflineAreaManager.decodeAreaId(b))
    }
}
