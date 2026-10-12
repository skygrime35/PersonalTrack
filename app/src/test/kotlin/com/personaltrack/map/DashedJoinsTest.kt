package com.personaltrack.map

import com.personaltrack.core.Geo
import com.personaltrack.core.LocalPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString

/** Which joins of the continuous line are drawn dashed ([DashedJoins], [tripFeaturesOf]). */
class DashedJoinsTest {
    private val plane = LocalPlane(45.0, 5.0)

    private fun point(
        east: Double,
        second: Int?,
        segment: Int,
        bearing: Float? = null,
        north: Double = 0.0,
    ) = TrackRenderer.TrackPoint(
        lat = plane.latFromNorth(north),
        lon = plane.lonFromEast(east),
        segment = segment,
        ts = second?.let { it * 1_000L },
        speedMps = 15f,
        bearingDeg = bearing,
    )

    private fun Feature.isDashed() = getBooleanProperty(DashedJoins.PROPERTY)

    private fun Feature.coordinates() =
        when (val geometry = geometry()) {
            is LineString -> geometry.coordinates()
            is MultiLineString -> geometry.coordinates().flatten()
            else -> error("unexpected geometry $geometry")
        }.map { it.longitude() to it.latitude() }

    private fun TrackRenderer.TrackPoint.lonLat() = lon to lat

    @Test
    fun `a short break stays a solid join of one line`() {
        // 10 s and 150 m: a tunnel or a delivery hiccup.
        val points = listOf(point(0.0, 0, 0), point(15.0, 1, 0), point(165.0, 11, 1), point(180.0, 12, 1))
        val features = tripFeaturesOf(points)
        assertEquals(1, features.size)
        assertFalse(features.single().isDashed())
        assertEquals(continuousLineOf(points)?.coordinates()?.size, features.single().coordinates().size)
    }

    @Test
    fun `a break over 60 s or over 300 m is a dashed join between two solid parts that meet it end to end`() {
        val longGap = listOf(point(0.0, 0, 0), point(15.0, 1, 0), point(40.0, 62, 1), point(55.0, 63, 1))
        val farChord = listOf(point(0.0, 0, 0), point(15.0, 1, 0), point(400.0, 20, 1), point(415.0, 21, 1))
        for (points in listOf(longGap, farChord)) {
            val features = tripFeaturesOf(points)
            assertEquals(listOf(false, true, false), features.map { it.isDashed() })
            assertTrue(features[1].geometry() is MultiLineString)
            assertEquals(points[1].lonLat(), features[1].coordinates().first())
            assertEquals(points[2].lonLat(), features[1].coordinates().last())
            assertEquals(features[0].coordinates().last(), features[1].coordinates().first())
            assertEquals(features[1].coordinates().last(), features[2].coordinates().first())
        }
    }

    @Test
    fun `without timestamps only the chord decides, and a segment kept is never dashed`() {
        assertFalse(DashedJoins.isDashed(point(0.0, null, 0), point(250.0, null, 1)))
        assertTrue(DashedJoins.isDashed(point(0.0, null, 0), point(350.0, null, 1)))
        assertFalse(DashedJoins.isDashed(point(0.0, 0, 3), point(5_000.0, 900, 3)))
    }

    @Test
    fun `a lone point between two dashed joins still draws, and every point is on the line`() {
        val points = listOf(point(0.0, 0, 0), point(500.0, 100, 1), point(1_000.0, 200, 2))
        val features = tripFeaturesOf(points)
        assertEquals(listOf(false, true, false, true, false), features.map { it.isDashed() })
        val drawn = features.flatMap { it.coordinates() }.toSet()
        points.forEach { assertTrue(it.lonLat() in drawn) }
    }

    @Test
    fun `curves inside a solid part are kept as continuousLineOf draws them`() {
        // A quarter of a 100 m circle (curved), then a 2 min hole.
        val turn = listOf(point(0.0, 0, 0, 90f, north = 100.0), point(100.0, 10, 0, 180f, north = 0.0))
        val points = turn + point(100.0, 130, 1, north = -50.0)
        val features = tripFeaturesOf(points)
        assertEquals(continuousLineOf(turn)?.coordinates()?.map { it.longitude() to it.latitude() }, features[0].coordinates())
        assertTrue(features[0].coordinates().size > 2)
    }

    @Test
    fun `different trips are never joined, and each feature carries its trip`() {
        val tracks = mapOf(1L to listOf(point(0.0, 0, 0), point(10.0, 1, 0)), 2L to listOf(point(5_000.0, 2, 0), point(5_010.0, 3, 0)))
        val collection = tripsFeatureCollection(tracks) { feature, tripId -> feature.addNumberProperty("trip", tripId) }
        val features = collection.features().orEmpty()
        assertEquals(2, features.size)
        assertEquals(listOf(1L, 2L), features.map { it.getNumberProperty("trip").toLong() })
        assertFalse(features.any { it.isDashed() })
    }

    @Test
    fun `speed and altitude pairs carry the dashed flag of their join`() {
        val points = listOf(point(0.0, 0, 0), point(15.0, 1, 0), point(40.0, 62, 1)).map { it.copy(altitude = 100.0) }
        assertEquals(listOf(false, true), SpeedTrackCalculator.speedSegments(mapOf(1L to points)).map { it.dashedJoin })
        assertEquals(listOf(false, true), AltitudeTrackCalculator.altitudeSegments(mapOf(1L to points)).map { it.dashedJoin })
    }

    @Test
    fun `a dashed join is drawn as real dashes with gaps, not left to a line-dasharray`() {
        // 750 m: the emulator defect, where the join came out as empty space.
        val a = point(0.0, 0, 0)
        val b = point(750.0, 96, 1)
        val dashes = DashedJoins.dashesOf(a.lon, a.lat, b.lon, b.lat).lineStrings()
        assertTrue(dashes.size in 10..30)
        assertEquals(a.lonLat(), dashes.first().coordinates().first().let { it.longitude() to it.latitude() })
        assertEquals(b.lonLat(), dashes.last().coordinates().last().let { it.longitude() to it.latitude() })

        fun lengthOf(line: LineString) =
            line.coordinates().let { (p, q) -> Geo.haversineMeters(p.latitude(), p.longitude(), q.latitude(), q.longitude()) }
        val drawn = dashes.sumOf { lengthOf(it) }
        assertTrue("dashes cover ${drawn / 750.0} of the join", drawn / 750.0 in 0.55..0.70)
        dashes.zipWithNext().forEach { (d1, d2) ->
            val gap = LineString.fromLngLats(listOf(d1.coordinates().last(), d2.coordinates().first()))
            assertTrue(lengthOf(gap) > 5.0)
        }
    }

    @Test
    fun `a dashed join over no distance (a pause in place) is one dash, and a very long one is capped`() {
        val here = point(0.0, 0, 0)
        assertEquals(1, DashedJoins.dashesOf(here.lon, here.lat, here.lon, here.lat).lineStrings().size)
        val far = point(100_000.0, 3_600, 1)
        assertEquals(60, DashedJoins.dashesOf(here.lon, here.lat, far.lon, far.lat).lineStrings().size)
    }

    @Test
    fun `the flag is a JSON boolean and the layer filters compare it to booleans`() {
        val points = listOf(point(0.0, 0, 0), point(15.0, 1, 0), point(400.0, 20, 1), point(415.0, 21, 1))
        val properties = tripFeaturesOf(points).map { it.getProperty(DashedJoins.PROPERTY) }
        assertTrue(properties.all { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean })
        assertEquals("[==, [get, dashedJoin], false]", DashedJoinLayers.solidFilter().toArray().contentDeepToString())
        assertEquals("[==, [get, dashedJoin], true]", DashedJoinLayers.joinFilter().toArray().contentDeepToString())
    }
}
