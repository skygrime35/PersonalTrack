package com.personaltrack.map.vector

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class VectorTileStoreTest {
    private fun newStore() = VectorTileStore(RuntimeEnvironment.getApplication())

    @Test
    fun `put then tileBytes round-trips the exact bytes`() {
        val store = newStore()
        val bytes = byteArrayOf(1, 2, 3, 4, 5)

        store.put(z = 5, x = 10, y = 20, data = bytes, areaId = 1L)

        assertArrayEquals(bytes, store.tileBytes(5, 10, 20))
    }

    @Test
    fun `tileBytes is null when the tile was never stored`() {
        val store = newStore()

        assertNull(store.tileBytes(5, 10, 20))
    }

    @Test
    fun `contains reflects presence without needing the bytes`() {
        val store = newStore()

        assertFalse(store.contains(5, 10, 20))

        store.put(z = 5, x = 10, y = 20, data = byteArrayOf(9), areaId = 1L)

        assertTrue(store.contains(5, 10, 20))
    }

    @Test
    fun `a tile shared by two areas survives deletion of one owner`() {
        val store = newStore()
        val bytes = byteArrayOf(7, 7, 7)

        store.put(z = 5, x = 10, y = 20, data = bytes, areaId = 1L)
        store.registerOwnership(z = 5, x = 10, y = 20, areaId = 2L)

        store.deleteArea(1L)
        assertArrayEquals(bytes, store.tileBytes(5, 10, 20))

        store.deleteArea(2L)
        assertNull(store.tileBytes(5, 10, 20))
    }

    @Test
    fun `deleteArea removes exclusive tiles but keeps tiles shared with another area`() {
        val store = newStore()
        // Exclusive to area 1.
        store.put(z = 5, x = 10, y = 20, data = byteArrayOf(1), areaId = 1L)
        // Shared between area 1 and area 2.
        store.put(z = 5, x = 11, y = 20, data = byteArrayOf(2), areaId = 1L)
        store.registerOwnership(z = 5, x = 11, y = 20, areaId = 2L)

        store.deleteArea(1L)

        assertNull(store.tileBytes(5, 10, 20))
        assertArrayEquals(byteArrayOf(2), store.tileBytes(5, 11, 20))
    }

    @Test
    fun `areaSizeBytes sums the real stored size of owned tiles`() {
        val store = newStore()
        store.put(z = 5, x = 10, y = 20, data = ByteArray(100), areaId = 1L)
        store.put(z = 5, x = 11, y = 20, data = ByteArray(250), areaId = 1L)
        store.put(z = 5, x = 12, y = 20, data = ByteArray(999), areaId = 2L)

        assertEquals(350L, store.areaSizeBytes(1L))
        assertEquals(999L, store.areaSizeBytes(2L))
        assertEquals(0L, store.areaSizeBytes(3L))
    }

    @Test
    fun `ownedTileCount counts tiles per area independently`() {
        val store = newStore()
        store.put(z = 5, x = 10, y = 20, data = byteArrayOf(1), areaId = 1L)
        store.put(z = 5, x = 11, y = 20, data = byteArrayOf(2), areaId = 1L)
        store.registerOwnership(z = 5, x = 11, y = 20, areaId = 2L)

        assertEquals(2L, store.ownedTileCount(1L))
        assertEquals(1L, store.ownedTileCount(2L))
        assertEquals(0L, store.ownedTileCount(3L))
    }

    @Test
    fun `ownedAreaIds reflects current ownership before and after deletion`() {
        val store = newStore()
        store.put(z = 5, x = 10, y = 20, data = byteArrayOf(1), areaId = 1L)
        store.put(z = 5, x = 11, y = 20, data = byteArrayOf(2), areaId = 2L)

        assertEquals(setOf(1L, 2L), store.ownedAreaIds())

        store.deleteArea(1L)

        assertEquals(setOf(2L), store.ownedAreaIds())
    }

    @Test
    fun `put is idempotent for the same tile`() {
        val store = newStore()
        val bytes = byteArrayOf(1, 2, 3)

        store.put(z = 5, x = 10, y = 20, data = bytes, areaId = 1L)
        store.put(z = 5, x = 10, y = 20, data = bytes, areaId = 1L)

        assertEquals(1L, store.ownedTileCount(1L))
        assertEquals(3L, store.areaSizeBytes(1L))
        assertArrayEquals(bytes, store.tileBytes(5, 10, 20))
    }

    @Test
    fun `registerOwnership does not duplicate an existing ownership row`() {
        val store = newStore()
        store.put(z = 5, x = 10, y = 20, data = byteArrayOf(1), areaId = 1L)

        store.registerOwnership(z = 5, x = 10, y = 20, areaId = 1L)

        assertEquals(1L, store.ownedTileCount(1L))
    }

    @Test
    fun `metaGet is null for a key that was never put`() {
        val store = newStore()

        assertNull(store.metaGet("tile_url_template:https://example.org/style.json"))
    }

    @Test
    fun `metaPut then metaGet round-trips the exact bytes`() {
        val store = newStore()
        val value = "https://tiles.example.org/{z}/{x}/{y}.pbf".toByteArray(Charsets.UTF_8)

        store.metaPut("tile_url_template:https://example.org/style.json", value)

        assertArrayEquals(value, store.metaGet("tile_url_template:https://example.org/style.json"))
    }

    @Test
    fun `metaPut overwrites a previous value for the same key`() {
        val store = newStore()
        val key = "tile_url_template:https://example.org/style.json"

        store.metaPut(key, "first".toByteArray(Charsets.UTF_8))
        store.metaPut(key, "second".toByteArray(Charsets.UTF_8))

        assertArrayEquals("second".toByteArray(Charsets.UTF_8), store.metaGet(key))
    }

    @Test
    fun `meta keys are independent of the tiles table`() {
        val store = newStore()

        store.metaPut("some_key", byteArrayOf(1, 2, 3))

        assertNull(store.tileBytes(5, 10, 20))
        assertFalse(store.contains(5, 10, 20))
    }
}
