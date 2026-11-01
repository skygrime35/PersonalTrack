package com.personaltrack.recording

import org.junit.Assert.assertEquals
import org.junit.Test

class DepartureStartTest {
    private val metersPerLonDegree = 78_710.0

    private fun fix(
        eastMeters: Double,
        ts: Long,
        speed: Float?,
        accuracy: Float = 3f,
        speedAccuracy: Float? = 0.3f,
    ) = TrackPointProcessor.RawFix(
        lat = 45.0,
        lon = 5.0 + eastMeters / metersPerLonDegree,
        ts = ts,
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = speedAccuracy,
    )

    /** 20 still fixes at 1 s, east 0, from [fromTs]. */
    private fun stop(fromTs: Long = 0L) = (0 until 20).map { fix(0.0, fromTs + it * 1_000L, 0.05f) }

    @Test
    fun `a car curving out of its space before its streak is released from its last still fix`() {
        // Still, then 12 s accelerating 0.3 -> 3.6 m/s (inside the stop's radius), then the streak's first fix.
        val pullOut = (1..12).map { fix(0.15 * it * it, 19_000L + it * 1_000L, 0.3f * it) }
        val fixes = stop() + pullOut + fix(25.0, 32_000L, 4f)
        // The first pull-out fix still reads under 0.5 m/s: the release starts there.
        assertEquals(20, DepartureStart.extend(fixes, fixes.size - 1, 0))
    }

    @Test
    fun `fixes that do not move under a moving Doppler are not released`() {
        // A frozen position under walking readings (the held-out 1 Hz walk whose positions stick).
        val frozen = (1..12).map { fix(0.3 * (it % 2), 19_000L + it * 1_000L, 1.3f) }
        val fixes = stop() + frozen + fix(1.0, 32_000L, 1.3f)
        assertEquals(fixes.size - 1, DepartureStart.extend(fixes, fixes.size - 1, 0))
    }

    @Test
    fun `the walk to the car before a short wait is released with the drive`() {
        // Still, a 20 s walk of 26 m, a 60 s wait at the car, then the drive's own start (a still fix, index 100).
        val walk = (1..20).map { fix(1.3 * it, 19_000L + it * 1_000L, 1.3f) }
        val wait = (1..60).map { fix(26.0, 39_000L + it * 1_000L, 0.05f) }
        val fixes = stop() + walk + wait + fix(26.0, 100_000L, 0.05f)
        assertEquals(19, DepartureStart.extend(fixes, fixes.size - 1, 0))
    }

    @Test
    fun `a move before a wait longer than the pause delay is not released`() {
        val walk = (1..20).map { fix(1.3 * it, 19_000L + it * 1_000L, 1.3f) }
        val wait = (1..130).map { fix(26.0, 39_000L + it * 1_000L, 0.05f) }
        val fixes = stop() + walk + wait + fix(26.0, 170_000L, 0.05f)
        assertEquals(fixes.size - 1, DepartureStart.extend(fixes, fixes.size - 1, 0))
    }

    @Test
    fun `noisy readings at a stop or a move at indoor accuracy are not released`() {
        // Isolated readings over 0.5 m/s among still ones, positions jittering 20 m: no three in a row.
        val noisy = (1..40).map { fix(if (it % 2 == 0) 20.0 else 0.0, 19_000L + it * 1_000L, if (it % 3 == 0) 0.8f else 0.1f) }
        val first = stop() + noisy + fix(0.0, 60_000L, 0.05f)
        assertEquals(first.size - 1, DepartureStart.extend(first, first.size - 1, 0))
        // A night burst: readings of 2 m/s moving the fixes 40 m at a 30 m accuracy.
        val burst = (1..15).map { fix(2.7 * it, 19_000L + it * 1_000L, 2f, accuracy = 30f) }
        val second = stop() + burst + (1..30).map { fix(40.0, 34_000L + it * 1_000L, 0.05f) }
        assertEquals(second.size - 1, DepartureStart.extend(second, second.size - 1, 0))
    }

    @Test
    fun `the release never goes back past the floor`() {
        val walk = (1..20).map { fix(3.0 * it, 19_000L + it * 1_000L, 3f) }
        val fixes = stop() + walk + (1..30).map { fix(60.0, 39_000L + it * 1_000L, 0.05f) }
        assertEquals(30, DepartureStart.extend(fixes, fixes.size - 1, 30))
    }
}
