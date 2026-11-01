package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PositionWalks]: a walk the positions show under a still Doppler, and the drift and jumps that are none. */
class PositionWalksTest {
    /** A fix every [intervalMillis] for [seconds] s, east at [east] m after each second, reading [speed]. */
    private fun track(
        seconds: Int,
        intervalMillis: Long = 1_000L,
        speed: (Int) -> Float? = { 0.1f },
        accuracy: Float = 3f,
        segment: (Int) -> Int = { 0 },
        east: (Double) -> Double,
    ): List<TrackPointEntity> =
        (0 until (seconds * 1_000L / intervalMillis).toInt()).map { k ->
            val t = k * intervalMillis / 1_000.0
            TrackPointEntity(
                tripId = 1L,
                ts = BASE_TS + k * intervalMillis,
                lat = TEST_PLANE.latFromNorth(0.0),
                lon = TEST_PLANE.lonFromEast(east(t)),
                accuracyMeters = accuracy,
                speedMps = speed(k),
                segment = segment(k),
            )
        }

    @Test
    fun `a walk at 1 m s under a Doppler reading 0 1 m s is a walk, at 1 s and 3 s`() {
        for (interval in listOf(1_000L, 3_000L)) {
            val marks = PositionWalks.of(track(60, interval) { it })
            assertTrue("every fix at $interval ms", marks.all { it })
        }
    }

    @Test
    fun `indoor drift at 0 1 m s is no walk`() {
        assertFalse(PositionWalks.of(track(120) { 0.1 * it }).any { it })
    }

    @Test
    fun `a walk whose Doppler reads exactly 0 is the provider's standstill, not a walk`() {
        assertFalse(PositionWalks.of(track(60, speed = { 0f }) { it }).any { it })
        // A sprinkled zero among nonzero readings changes nothing.
        assertTrue(PositionWalks.of(track(60, speed = { if (it % 10 == 0) 0f else 0.1f }) { it }).all { it })
    }

    @Test
    fun `a walk the Doppler already reads is left to the Doppler`() {
        assertFalse(PositionWalks.of(track(60, speed = { 1.0f }) { it }).any { it })
    }

    @Test
    fun `jumps between clusters, a fast sweep and a noisy walk are no walk`() {
        // 3 s cadence, 10 m jumps every third fix: 1.1 m/s on average, steps of 3.3 m/s.
        assertFalse(PositionWalks.of(track(90, 3_000L) { 10.0 * (it / 9.0).toInt() }).any { it })
        // 3 m/s, past the walking ceiling.
        assertFalse(PositionWalks.of(track(60) { 3.0 * it }).any { it })
        // A 1 m/s walk reported at 8 m: its 20 m are not twice its combined accuracy past noise.
        assertFalse(PositionWalks.of(track(60, accuracy = 8f) { it }).any { it })
    }

    @Test
    fun `a walk is judged within one segment`() {
        val marks = PositionWalks.of(track(30, segment = { if (it < 15) 0 else 1 }) { it })
        assertFalse(marks.any { it })
    }

    @Test
    fun `only the windows of the walk are marked`() {
        // Still for 60 s, a 30 s walk, still again.
        val marks = PositionWalks.of(track(150) { (it - 60.0).coerceIn(0.0, 30.0) })
        assertEquals(false, marks[10])
        assertTrue(marks[75])
        assertEquals(false, marks[140])
    }

    @Test
    fun `a drive away at 6 m s under a frozen still Doppler is marked, a slow drift under a poor accuracy is not`() {
        // 30 s at rest, then 18 m every 3 s for 15 s at a 4 m accuracy, the Doppler still reading 0.07 m/s.
        val drive = track(45, 3_000L, speed = { 0.07f }, accuracy = 4f) { t -> if (t < 30.0) 0.0 else 6.0 * (t - 30.0) }
        val marks = PositionWalks.of(drive)
        assertTrue((10 until 15).all { marks[it] })
        assertFalse(marks[3])
        // The same steps at a 7 m accuracy: noise could draw them, nothing is marked.
        assertTrue(
            PositionWalks.of(
                track(45, 3_000L, speed = {
                    0.07f
                }, accuracy = 7f) { t -> if (t < 30.0) 0.0 else 6.0 * (t - 30.0) },
            ).none { it },
        )
    }
}
