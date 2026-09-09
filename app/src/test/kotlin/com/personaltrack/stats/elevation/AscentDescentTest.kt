package com.personaltrack.stats.elevation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AscentDescentTest {
    private fun sources(
        count: Int,
        source: ElevationSource,
    ) = List(count) { source }

    @Test
    fun `flat ground yields nothing`() {
        val altitudes = List(10) { 100.0 }

        val (ascent, descent) = AscentDescent.compute(altitudes, sources(10, ElevationSource.GPS_MSL))

        assertEquals(0.0, ascent, 0.0)
        assertEquals(0.0, descent, 0.0)
    }

    @Test
    fun `GPS jitter under the GPS threshold is ignored while a barometric series counts it`() {
        val jitter = listOf(100.0, 105.0, 100.0, 104.0, 100.0)

        val gps = AscentDescent.compute(jitter, sources(jitter.size, ElevationSource.GPS_MSL))
        val barometric = AscentDescent.compute(jitter, sources(jitter.size, ElevationSource.BAROMETER))

        assertEquals(0.0, gps.first, 0.0)
        assertEquals(0.0, gps.second, 0.0)
        // The same series read as barometric data is real movement, not noise: 5 + 4 up, 5 + 4 down.
        assertEquals(9.0, barometric.first, 1e-9)
        assertEquals(9.0, barometric.second, 1e-9)
    }

    @Test
    fun `a sustained climb is credited in full once it passes the threshold`() {
        val climb = listOf(100.0, 105.0, 110.0, 115.0, 120.0)

        val (ascent, descent) = AscentDescent.compute(climb, sources(climb.size, ElevationSource.GPS_MSL))

        // Anchored hysteresis: 100 -> 110 (10 m) then 110 -> 120 (10 m); the intermediate 5 m
        // steps never move the anchor, so nothing is double counted and nothing is lost.
        assertEquals(20.0, ascent, 1e-9)
        assertEquals(0.0, descent, 0.0)
    }

    @Test
    fun `DEM series use the tight threshold`() {
        val profile = listOf(200.0, 203.0, 206.0, 203.0)

        val (ascent, descent) = AscentDescent.compute(profile, sources(profile.size, ElevationSource.DEM))

        assertEquals(6.0, ascent, 1e-9)
        assertEquals(3.0, descent, 1e-9)
    }

    @Test
    fun `a mixed comparison takes the threshold of its noisier end`() {
        val altitudes = listOf(100.0, 104.0)

        val barometric = AscentDescent.compute(altitudes, sources(2, ElevationSource.BAROMETER))
        val mixed =
            AscentDescent.compute(altitudes, listOf(ElevationSource.BAROMETER, ElevationSource.GPS_MSL))

        // 4 m is real movement between two barometric samples and indistinguishable from noise as
        // soon as one end is a GPS fix, so the pair is judged at the GPS threshold.
        assertEquals(4.0, barometric.first, 1e-9)
        assertEquals(0.0, mixed.first, 0.0)
    }

    @Test
    fun `a rejected noisy point does not poison the comparison that follows it`() {
        val altitudes = listOf(100.0, 104.0, 108.0)
        val mixed =
            listOf(ElevationSource.BAROMETER, ElevationSource.GPS_MSL, ElevationSource.BAROMETER)

        val (ascent, _) = AscentDescent.compute(altitudes, mixed)

        // The GPS point is rejected, leaving the anchor barometric; the next barometric sample is
        // then compared against it at the tight threshold and its full 8 m counts.
        assertEquals(8.0, ascent, 1e-9)
    }

    @Test
    fun `null altitudes are skipped without breaking the anchor chain`() {
        val altitudes = listOf(100.0, null, null, 110.0, null, 100.0)
        val demSources = sources(altitudes.size, ElevationSource.DEM)

        val (ascent, descent) = AscentDescent.compute(altitudes, demSources)

        assertEquals(10.0, ascent, 1e-9)
        assertEquals(10.0, descent, 1e-9)
    }

    @Test
    fun `an empty or all-null series yields zero`() {
        assertEquals(0.0 to 0.0, AscentDescent.compute(emptyList(), emptyList()))
        assertEquals(0.0 to 0.0, AscentDescent.compute(listOf(null, null), sources(2, ElevationSource.NONE)))
    }

    @Test
    fun `parallel lists are required`() {
        assertThrows(IllegalArgumentException::class.java) {
            AscentDescent.compute(listOf(1.0, 2.0), sources(1, ElevationSource.DEM))
        }
    }
}
