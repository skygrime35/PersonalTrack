package com.personaltrack.ui.terrain3d

import com.personaltrack.data.db.CorridorChunkEntity
import com.personaltrack.data.db.CorridorChunkState
import com.personaltrack.data.settings.Terrain3dDownloadMode
import com.personaltrack.map.TileMath
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Exercises the pure `/data/chunks.geojson` builder and its key parser — see [com.personaltrack.map.TerrainGeoJsonTest] for the same `org.json` + Robolectric precedent. */
@RunWith(RobolectricTestRunner::class)
class ChunkManifestGeoJsonTest {
    private fun chunk(
        z: Int,
        x: Long,
        y: Long,
        state: CorridorChunkState = CorridorChunkState.QUEUED,
    ) = CorridorChunkEntity(
        id = 1,
        chunkKey = "c/$z/$x/$y",
        gridZ = z,
        gridX = x,
        gridY = y,
        state = state,
        lastTraversedTs = 0L,
        createdTs = 0L,
    )

    @Test
    fun `an empty chunk list yields an empty FeatureCollection`() {
        val bytes = ChunkManifestGeoJson.build(emptyList(), currentGridZ = 12, mode = Terrain3dDownloadMode.AUTO)

        val json = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals("FeatureCollection", json.getString("type"))
        assertEquals(0, json.getJSONArray("features").length())
    }

    @Test
    fun `a chunk on the current grid becomes one Polygon feature with its key and state`() {
        val bytes =
            ChunkManifestGeoJson.build(
                listOf(chunk(12, 5, 7, CorridorChunkState.READY)),
                currentGridZ = 12,
                mode = Terrain3dDownloadMode.AUTO,
            )

        val features = JSONObject(String(bytes, Charsets.UTF_8)).getJSONArray("features")
        assertEquals(1, features.length())
        val feature = features.getJSONObject(0)
        assertEquals("Feature", feature.getString("type"))
        assertEquals("c/12/5/7", feature.getJSONObject("properties").getString("key"))
        assertEquals("READY", feature.getJSONObject("properties").getString("state"))
        assertEquals("Polygon", feature.getJSONObject("geometry").getString("type"))
        val ring = feature.getJSONObject("geometry").getJSONArray("coordinates").getJSONArray(0)
        assertEquals(5, ring.length())
        // Closed ring: first and last point identical.
        assertEquals(ring.getJSONArray(0).getDouble(0), ring.getJSONArray(4).getDouble(0), 1e-9)
        assertEquals(ring.getJSONArray(0).getDouble(1), ring.getJSONArray(4).getDouble(1), 1e-9)
        // The ring matches TileMath.tileBounds for that exact tile.
        val bounds = TileMath.tileBounds(12, 5, 7)
        assertEquals(bounds.minLon, ring.getJSONArray(0).getDouble(0), 1e-9)
        assertEquals(bounds.minLat, ring.getJSONArray(0).getDouble(1), 1e-9)
        assertEquals(bounds.maxLon, ring.getJSONArray(2).getDouble(0), 1e-9)
        assertEquals(bounds.maxLat, ring.getJSONArray(2).getDouble(1), 1e-9)
    }

    @Test
    fun `chunks from a stale grid zoom are excluded`() {
        val bytes =
            ChunkManifestGeoJson.build(
                listOf(chunk(14, 1, 1), chunk(12, 5, 7)),
                currentGridZ = 12,
                mode = Terrain3dDownloadMode.AUTO,
            )

        val features = JSONObject(String(bytes, Charsets.UTF_8)).getJSONArray("features")
        assertEquals(1, features.length())
        assertEquals("c/12/5/7", features.getJSONObject(0).getJSONObject("properties").getString("key"))
    }

    @Test
    fun `missing chunks are rendered only in MANUAL mode`() {
        val missing = setOf(Triple(12, 9L, 9L))

        val autoBytes = ChunkManifestGeoJson.build(emptyList(), 12, Terrain3dDownloadMode.AUTO, missing)
        val manualBytes = ChunkManifestGeoJson.build(emptyList(), 12, Terrain3dDownloadMode.MANUAL, missing)

        assertEquals(0, JSONObject(String(autoBytes, Charsets.UTF_8)).getJSONArray("features").length())
        val manualFeatures = JSONObject(String(manualBytes, Charsets.UTF_8)).getJSONArray("features")
        assertEquals(1, manualFeatures.length())
        val properties = manualFeatures.getJSONObject(0).getJSONObject("properties")
        assertEquals("c/12/9/9", properties.getString("key"))
        assertEquals("MISSING", properties.getString("state"))
    }

    @Test
    fun `a missing chunk already present as a real row is not duplicated`() {
        val missing = setOf(Triple(12, 5L, 7L))

        val bytes =
            ChunkManifestGeoJson.build(
                listOf(chunk(12, 5, 7, CorridorChunkState.QUEUED)),
                currentGridZ = 12,
                mode = Terrain3dDownloadMode.MANUAL,
                missingChunks = missing,
            )

        val features = JSONObject(String(bytes, Charsets.UTF_8)).getJSONArray("features")
        assertEquals(1, features.length())
        assertEquals("QUEUED", features.getJSONObject(0).getJSONObject("properties").getString("state"))
    }

    @Test
    fun `a missing chunk outside the current grid zoom is skipped`() {
        val missing = setOf(Triple(14, 9L, 9L))

        val bytes = ChunkManifestGeoJson.build(emptyList(), currentGridZ = 12, mode = Terrain3dDownloadMode.MANUAL, missingChunks = missing)

        assertEquals(0, JSONObject(String(bytes, Charsets.UTF_8)).getJSONArray("features").length())
    }

    @Test
    fun `parseChunkKey round-trips a well-formed key`() {
        assertEquals(Triple(12, 5L, 7L), ChunkManifestGeoJson.parseChunkKey("c/12/5/7"))
    }

    @Test
    fun `parseChunkKey tolerates a key without its leading c segment`() {
        assertEquals(Triple(12, 5L, 7L), ChunkManifestGeoJson.parseChunkKey("12/5/7"))
    }

    @Test
    fun `parseChunkKey rejects a malformed key`() {
        assertNull(ChunkManifestGeoJson.parseChunkKey("not-a-key"))
        assertNull(ChunkManifestGeoJson.parseChunkKey("c/12/abc/7"))
    }

    @Test
    fun `EMPTY is a well-formed empty FeatureCollection`() {
        val json = JSONObject(String(ChunkManifestGeoJson.EMPTY, Charsets.UTF_8))
        assertTrue(json.getJSONArray("features").length() == 0)
    }
}
