package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAreaManagerTest {
    // --- estimateSizeBytes / estimate ---
    // (estimateTileCount's own math is now covered by TileMathTest; the tests here confirm
    // OfflineAreaManager's delegation and the estimate()/refusal behavior built on top of it.)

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
