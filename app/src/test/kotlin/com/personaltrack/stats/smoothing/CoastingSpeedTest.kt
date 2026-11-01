package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class CoastingSpeedTest {
    private fun point(
        second: Int,
        east: Double,
        north: Double,
        accuracy: Float,
        speed: Float?,
        speedAccuracy: Float?,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = BASE_TS + second * 1_000L,
        lat = TEST_PLANE.latFromNorth(north),
        lon = TEST_PLANE.lonFromEast(east),
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = speedAccuracy,
        bearingDeg = 40f,
    )

    /** Five minutes at 3 s of a confident 1.2 m/s while the fixes wander 8 m at a 35 m accuracy. */
    private fun coast(
        speed: Float = 1.2f,
        speedAccuracy: Float = 0.05f,
    ) = (0 until 100).map { i -> point(3 * i, 8.0 * sin(i * 0.7), 8.0 * cos(i * 1.3), 35f, speed, speedAccuracy) }

    @Test
    fun `a confident speed whose fixes stay within their accuracy is a coast`() {
        val marks = CoastingSpeed.of(coast())
        assertTrue(marks.all { it })
    }

    @Test
    fun `uncertain or still readings are no coast`() {
        assertTrue(CoastingSpeed.of(coast(speedAccuracy = 1.5f)).none { it })
        assertTrue(CoastingSpeed.of(coast(speed = 0.3f)).none { it })
    }

    @Test
    fun `under two minutes is no coast`() {
        assertTrue(CoastingSpeed.of(coast().take(35)).none { it })
    }

    @Test
    fun `laps of a 30 m circle at a 4 m accuracy are no coast`() {
        // 3 m/s round a 15 m radius: the fixes sweep 15 m from their mean, past max(10 m, 1.5 x 4 m).
        val laps = (0 until 300).map { s -> point(s, 15.0 * sin(s * 0.2), 15.0 * cos(s * 0.2), 4f, 3f, 0.3f) }
        assertTrue(CoastingSpeed.of(laps).none { it })
    }

    @Test
    fun `a coasting stop counts no distance and the laps keep theirs`() {
        val coasting = generate(NightScenarios.scenarios3s().first { "coasting" in it.name })
        val coastErr = SmoothedTotals.of(coasting.fixes).distanceMeters / coasting.truthLength - 1.0
        assertTrue("coasting stop distance error ${100 * coastErr} %", abs(coastErr) < 0.05)
        val laps = generate(NightScenarios.scenarios().first { "laps" in it.name })
        val lapsErr = SmoothedTotals.of(laps.fixes).distanceMeters / laps.truthLength - 1.0
        assertEquals(0.0, lapsErr, 0.02)
    }
}
