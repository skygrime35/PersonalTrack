package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** [CoherentWalks]: a short walk under uncertain readings that the Doppler's direction confirms, against indoor drift. */
class CoherentWalksTest {
    private class Fix(
        val east: Double,
        val north: Double = 0.0,
        val speed: Float? = 0f,
        val speedAccuracy: Float? = 2.3f,
        val bearing: Float? = null,
        val accuracy: Float = 3f,
    )

    private fun points(fixes: List<Fix>) =
        fixes.mapIndexed { k, f ->
            TrackPointEntity(
                tripId = 1L,
                ts = BASE_TS + k * 1_000L,
                lat = TEST_PLANE.latFromNorth(f.north),
                lon = TEST_PLANE.lonFromEast(f.east),
                accuracyMeters = f.accuracy,
                speedMps = f.speed,
                speedAccuracyMps = f.speedAccuracy,
                bearingDeg = f.bearing,
            )
        }

    /** [seconds] at [east] with a 0.3 m jitter, readings exactly 0 under a 2.4 m/s accuracy (an asserted standstill). */
    private fun still(
        seconds: Int,
        east: Double,
    ) = (0 until seconds).map { Fix(east + 0.3 * sin(it * 1.7), 0.3 * cos(it * 2.3), speedAccuracy = 2.4f) }

    /** A walk from [from] to [to] (east) at 1.3 m/s; [readings] picks each fix's reading (the provider's view). */
    private fun walk(
        from: Double,
        to: Double,
        readings: (Double) -> Fix.(Double) -> Fix = { _ -> { this } },
    ): List<Fix> {
        val steps = (kotlin.math.abs(to - from) / 1.3).toInt()
        // Not within half a degree of 90: an eastward chain opening there is the provider's placeholder ([FakeBearing]).
        val bearing = if (to > from) 91.5f else 271.5f
        return (1..steps).map { k ->
            val east = from + (to - from) * k / steps
            val fix = Fix(east, 0.4 * sin(k * 0.8))
            readings(east)(fix, bearing.toDouble())
        }
    }

    /** The provider's velocity sees the walk: 0.6-0.9 m/s within a 2 m/s accuracy, along the walk. */
    private val seen: (Double) -> Fix.(Double) -> Fix = { east ->
        { bearing -> Fix(this.east, north, (0.6 + 0.3 * sin(east)).toFloat(), 2.0f, bearing.toFloat()) }
    }

    /** 2026-11-15: still during a long indoor stay, a 20 m walk out to the car (the provider's velocity sees it), 40 s at the car, the walk
     *  back under exact zeros, still during a long indoor stay again. */
    private fun backAndForth(readingsOut: (Double) -> Fix.(Double) -> Fix = seen) =
        points(still(90, 0.0) + walk(0.0, 20.0, readingsOut) + still(40, 20.0) + walk(20.0, 0.0) + still(90, 0.0))

    @Test
    fun `a back-and-forth walk the Doppler direction confirms is kept, both ways`() {
        val track = backAndForth()
        val marks = PositionWalks.of(track)
        assertTrue("walk out", (93..103).all { marks[it] })
        assertTrue("walk back", (147..152).all { marks[it] })
        assertFalse("before the walk", marks[40])
        assertFalse("after the walk", marks[track.size - 20])
        val totals = SmoothedTotals.of(track)
        assertTrue("distance ${totals.distanceMeters}", totals.distanceMeters in 30.0..50.0)
    }

    @Test
    fun `the same walk under exact zeros throughout is indoor drift to the positions, and rests`() {
        val track = backAndForth(readingsOut = { _ -> { this } })
        assertFalse(PositionWalks.of(track).any { it })
        assertEquals(0.0, SmoothedTotals.of(track).distanceMeters, 1.0)
    }

    @Test
    fun `a night burst whose readings follow it under a poor speed accuracy rests`() {
        // 2026-11-02 during a stationary night: 1.4-1.5 m/s along the fixes' own displacement, but at a 2.9-3.3 m/s accuracy.
        val burst: (Double) -> Fix.(Double) -> Fix = { _ -> { bearing -> Fix(east, north, 1.45f, 3.1f, bearing.toFloat(), 4f) } }
        val track = backAndForth(readingsOut = burst)
        assertFalse(PositionWalks.of(track).any { it })
        assertEquals(0.0, SmoothedTotals.of(track).distanceMeters, 1.0)
    }

    @Test
    fun `indoor drift of the same extent with readings in random directions rests`() {
        val random = Random(7)
        var east = 0.0
        var north = 0.0
        val fixes =
            (0 until 600).map {
                east = (east + random.nextDouble(-1.5, 1.5)).coerceIn(-12.0, 12.0)
                north = (north + random.nextDouble(-1.5, 1.5)).coerceIn(-12.0, 12.0)
                val moving = random.nextInt(3) == 0
                Fix(east, north, if (moving) 0.8f else 0f, 2.6f, if (moving) random.nextInt(360).toFloat() else null, 3.5f)
            }
        val track = points(fixes)
        assertFalse(PositionWalks.of(track).any { it })
        assertEquals(0.0, SmoothedTotals.of(track).distanceMeters, 1.0)
    }

    @Test
    fun `a night jump out and back under exact zeros rests`() {
        val track = points(still(120, 0.0) + (0 until 30).map { Fix(150.0 + it % 3, 60.0, accuracy = 8f) } + still(120, 0.0))
        assertFalse(PositionWalks.of(track).any { it })
    }

    @Test
    fun `a slow walk the Doppler reads within its accuracy is kept`() {
        // 0.8 m/s: 8 m in a 10 s seed window, past twice the combined 2.5 m accuracy of its ends (7.1 m).
        val slow =
            (1..40).map { k -> Fix(0.8 * k, 0.3 * sin(k * 0.9), (0.55 + 0.1 * sin(k * 0.5)).toFloat(), 1.5f, 88f, 2.5f) }
        val track = points(still(60, 0.0) + slow + still(60, 32.0))
        val marks = PositionWalks.of(track)
        assertTrue((65..95).all { marks[it] })
        assertTrue(SmoothedTotals.of(track).distanceMeters > 20.0)
    }

    @Test
    fun `a walk read through the placeholder bearing is not confirmed`() {
        val placeholder: (Double) -> Fix.(Double) -> Fix = { _ -> { Fix(east, north, 0.8f, 2.0f, FakeBearing.PLACEHOLDER_DEGREES) } }
        val fixes = still(90, 0.0) + walk(0.0, 20.0, placeholder) + still(90, 20.0)
        // The placeholder chain starts at a fix without speed, as the fused provider writes it.
        val opener = Fix(fixes[90].east, fixes[90].north, null, null, FakeBearing.PLACEHOLDER_DEGREES)
        val track = points(fixes.mapIndexed { k, f -> if (k == 90) opener else f })
        assertFalse(PositionWalks.of(track).any { it })
    }
}
