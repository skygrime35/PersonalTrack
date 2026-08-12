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
        altitude: Double? = null,
    ) = TrackRenderer.TrackPoint(lat = lat, lon = lon, segment = segment, altitude = altitude)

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

    @Test
    fun `a track spanning 100 to 500 meters is colored by altitude`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, altitude = 100.0),
                        point(lat = 45.001, lon = 5.001, altitude = 200.0),
                        point(lat = 45.002, lon = 5.002, altitude = 300.0),
                        point(lat = 45.003, lon = 5.003, altitude = 400.0),
                        point(lat = 45.004, lon = 5.004, altitude = 500.0),
                    ),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))
        val altScale = json.getJSONObject("altScale")

        assertEquals(100.0, altScale.getDouble("min"), 0.0001)
        assertEquals(500.0, altScale.getDouble("max"), 0.0001)
        val stops = altScale.getJSONArray("stops")
        assertEquals(AltitudeColorScale.STOPS.size, stops.length())
        AltitudeColorScale.STOPS.forEachIndexed { index, stop ->
            val stopArray = stops.getJSONArray(index)
            assertEquals(stop.fraction, stopArray.getDouble(0), 0.0001)
            assertEquals(stop.colorHex, stopArray.getString(1))
        }

        val features = json.getJSONArray("features")
        // 5 points in one segment -> 4 consecutive-pair features, one per (i-1, i).
        assertEquals(4, features.length())
        assertEquals(150.0, features.getJSONObject(0).getJSONObject("properties").getDouble("alt"), 0.0001)
        assertEquals(450.0, features.getJSONObject(3).getJSONObject("properties").getDouble("alt"), 0.0001)
    }

    @Test
    fun `partial nulls fall back to the single non-null endpoint, or omit alt when both are null`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, altitude = null),
                        point(lat = 45.001, lon = 5.001, altitude = 100.0),
                        point(lat = 45.002, lon = 5.002, altitude = null),
                        point(lat = 45.003, lon = 5.003, altitude = null),
                        point(lat = 45.004, lon = 5.004, altitude = 500.0),
                    ),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))
        assertTrue(json.has("altScale"))
        val features = json.getJSONArray("features")
        assertEquals(4, features.length())

        val firstProps = features.getJSONObject(0).getJSONObject("properties")
        assertEquals(100.0, firstProps.getDouble("alt"), 0.0001)
        val secondProps = features.getJSONObject(1).getJSONObject("properties")
        assertEquals(100.0, secondProps.getDouble("alt"), 0.0001)
        val thirdProps = features.getJSONObject(2).getJSONObject("properties")
        assertFalse(thirdProps.has("alt"))
        val fourthProps = features.getJSONObject(3).getJSONObject("properties")
        assertEquals(500.0, fourthProps.getDouble("alt"), 0.0001)
    }

    @Test
    fun `a flat track under the minimum span falls back to the legacy uncolored shape`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, altitude = 100.0),
                        point(lat = 45.001, lon = 5.001, altitude = 100.0),
                        point(lat = 45.002, lon = 5.002, altitude = 105.0),
                    ),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))

        assertFalse(json.has("altScale"))
        val features = json.getJSONArray("features")
        assertEquals(1, features.length())
        assertFalse(features.getJSONObject(0).getJSONObject("properties").has("alt"))
        assertEquals(3, features.getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates").length())
    }

    @Test
    fun `tracks with no altitude data at all fall back to the legacy uncolored shape`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0),
                        point(lat = 45.001, lon = 5.001),
                    ),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))

        assertFalse(json.has("altScale"))
        assertEquals(1, json.getJSONArray("features").length())
    }

    @Test
    fun `colored pairs never cross a segment boundary`() {
        val tracks =
            mapOf(
                1L to
                    listOf(
                        point(lat = 45.0, lon = 5.0, segment = 0, altitude = 100.0),
                        point(lat = 45.001, lon = 5.001, segment = 0, altitude = 200.0),
                        point(lat = 45.002, lon = 5.002, segment = 0, altitude = 300.0),
                        point(lat = 45.003, lon = 5.003, segment = 1, altitude = 400.0),
                        point(lat = 45.004, lon = 5.004, segment = 1, altitude = 500.0),
                    ),
            )

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks))
        val features = json.getJSONArray("features")

        // 2 pairs within segment 0, 1 pair within segment 1 -> 3, never (segment0-last, segment1-first).
        assertEquals(3, features.length())
        for (i in 0 until features.length()) {
            val alt = features.getJSONObject(i).getJSONObject("properties").optDouble("alt", -1.0)
            assertFalse(alt == 350.0)
        }
    }

    @Test
    fun `an injected low pair threshold thins the colored track while keeping its endpoints`() {
        val points =
            (0 until 10).map { i ->
                point(lat = 45.0 + i * 0.001, lon = 5.0 + i * 0.001, altitude = 100.0 + i * 50.0)
            }
        val tracks = mapOf(1L to points)

        val json = JSONObject(TerrainGeoJson.featureCollection(tracks, pairThreshold = 2))
        val features = json.getJSONArray("features")

        // Thinned well below the raw 9 pairs, but the run's first/last fix must survive.
        assertTrue(features.length() < 9)
        val firstCoord =
            features.getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates").getJSONArray(0)
        assertEquals(5.0, firstCoord.getDouble(0), 0.0001)
        assertEquals(45.0, firstCoord.getDouble(1), 0.0001)
        val lastFeature = features.getJSONObject(features.length() - 1)
        val lastCoords = lastFeature.getJSONObject("geometry").getJSONArray("coordinates")
        val lastCoord = lastCoords.getJSONArray(lastCoords.length() - 1)
        assertEquals(5.009, lastCoord.getDouble(0), 0.0001)
        assertEquals(45.009, lastCoord.getDouble(1), 0.0001)
    }

    @Test
    fun `turkish locale never leaks decimal commas into the colored output`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale("tr"))
        try {
            val tracks =
                mapOf(
                    1L to
                        listOf(
                            point(lat = 45.1, lon = 5.1, altitude = 100.0),
                            point(lat = 45.2, lon = 5.2, altitude = 500.0),
                        ),
                )

            val result = TerrainGeoJson.featureCollection(tracks)

            assertFalse(result.contains("45,1"))
            assertFalse(result.contains("100,0"))
            assertTrue(result.contains("altScale"))
            JSONObject(result)
        } finally {
            Locale.setDefault(previous)
        }
    }
}
