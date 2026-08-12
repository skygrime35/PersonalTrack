package com.personaltrack.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

/** Exercises the pure GeoJSON payload builder behind the true-3D terrain WebView screen. */
@RunWith(RobolectricTestRunner::class)
class TerrainGeoJsonTest {
    private fun point(
        lat: Double,
        lon: Double,
        segment: Int = 0,
    ) = TrackRenderer.TrackPoint(lat, lon, segment)

    @Test
    fun `a gap between segments yields two features`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, segment = 0),
                        point(lat = 45.001, lon = 5.001, segment = 0),
                        point(lat = 45.002, lon = 5.002, segment = 1),
                        point(lat = 45.003, lon = 5.003, segment = 1),
                    ),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))

        assertEquals("FeatureCollection", json.getString("type"))
        val features = json.getJSONArray("features")
        assertEquals(2, features.length())
        assertEquals(0, features.getJSONObject(0).getJSONObject("properties").getInt("segment"))
        assertEquals(1, features.getJSONObject(1).getJSONObject("properties").getInt("segment"))
    }

    @Test
    fun `a lone point in a segment is dropped`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, segment = 0),
                        point(lat = 45.001, lon = 5.001, segment = 0),
                        // isolated single-point segment -> not enough to draw a line
                        point(lat = 46.0, lon = 6.0, segment = 1),
                    ),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))

        assertEquals(1, json.getJSONArray("features").length())
    }

    @Test
    fun `an empty map yields an empty parseable feature collection`() {
        val result = TerrainGeoJson.featureCollection(emptyMap())

        assertEquals("{\"type\":\"FeatureCollection\",\"features\":[]}", result)
        assertEquals(0, JSONObject(result).getJSONArray("features").length())
    }

    @Test
    fun `a trip with a single point yields an empty feature collection`() {
        val tracks = mapOf(1L to listOf(point(lat = 45.0, lon = 5.0)))

        val result = TerrainGeoJson.featureCollection(tracks)

        assertEquals("{\"type\":\"FeatureCollection\",\"features\":[]}", result)
    }

    @Test
    fun `coordinates are lon,lat with no altitude`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.5, lon = 5.25),
                        point(lat = 45.6, lon = 5.35),
                    ),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))
        val coordinates =
            json.getJSONArray("features").getJSONObject(0)
                .getJSONObject("geometry").getJSONArray("coordinates")

        val firstPoint = coordinates.getJSONArray(0)
        assertEquals(2, firstPoint.length())
        assertEquals(5.25, firstPoint.getDouble(0), 0.0001)
        assertEquals(45.5, firstPoint.getDouble(1), 0.0001)
    }

    @Test
    fun `properties carry the trip id and segment number`() {
        val tracks =
            mapOf(
                42L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, segment = 7),
                        point(lat = 45.001, lon = 5.001, segment = 7),
                    ),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))
        val properties = json.getJSONArray("features").getJSONObject(0).getJSONObject("properties")

        assertEquals(42, properties.getLong("trip"))
        assertEquals(7, properties.getInt("segment"))
    }

    @Test
    fun `multiple trips each contribute their own features`() {
        val tracks =
            mapOf(
                1L to listOf(point(lat = 45.0, lon = 5.0), point(lat = 45.001, lon = 5.001)),
                2L to listOf(point(lat = 10.0, lon = 5.0), point(lat = 10.001, lon = 5.001)),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))

        assertEquals(2, json.getJSONArray("features").length())
    }

    @Test
    fun `turkish locale never leaks decimal commas into the numbers`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale("tr"))
        try {
            val tracks =
                mapOf(
                    1L to
                        listOf(
                            point(lat = 45.1, lon = 5.1),
                            point(lat = 45.2, lon = 5.2),
                        ),
                )

            val result = TerrainGeoJson.featureCollection(tracks)

            assertFalse(result.contains("45,1"))
            assertTrue(result.contains("45.1"))
            assertTrue(result.contains("5.1"))
            // still parses as valid JSON despite the active locale
            JSONObject(result)
        } finally {
            Locale.setDefault(previous)
        }
    }
}
