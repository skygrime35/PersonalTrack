package com.personaltrack.map

import com.personaltrack.core.LocalPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class ColoredRunsTest {
    private val plane = LocalPlane(45.0, 5.0)

    /** Pairs along a 50 m circle, one every 5 degrees, valued by [value] of their index. */
    private fun circlePairs(
        count: Int,
        value: (Int) -> Double,
    ): List<ColoredPair> {
        fun at(k: Int) = Math.toRadians(k * 5.0).let { plane.latFromNorth(50.0 * cos(it)) to plane.lonFromEast(50.0 * sin(it)) }
        return (0 until count).map { k ->
            val (fromLat, fromLon) = at(k)
            val (toLat, toLon) = at(k + 1)
            ColoredPair(fromLat, fromLon, toLat, toLon, value(k), dashed = false, via = emptyList())
        }
    }

    @Test
    fun `under the cap nothing changes`() {
        val pairs = circlePairs(10) { it.toDouble() }

        val out = ColoredRuns.bounded(listOf(pairs), maxPairs = 10, initialBand = 0.5)

        assertEquals(pairs, out)
    }

    @Test
    fun `merged runs keep their bend within the tolerance and their colour within the band`() {
        val pairs = circlePairs(144) { if (it < 72) 10.0 + (it % 3) * 0.1 else 20.0 }

        val out = ColoredRuns.bounded(listOf(pairs), maxPairs = 10, initialBand = 0.5)

        assertEquals(2, out.size)
        assertEquals(10.1, out[0].value, 0.05)
        assertEquals(20.0, out[1].value, 1e-9)
        // Every original vertex within the tolerance of its run's drawn line.
        out.zip(listOf(pairs.subList(0, 72), pairs.subList(72, 144))).forEach { (run, members) ->
            val drawn = listOf(run.fromLat to run.fromLon) + run.via.map { it.lat to it.lon } + listOf(run.toLat to run.toLon)
            val x = drawn.map { plane.eastMeters(it.second) }
            val y = drawn.map { plane.northMeters(it.first) }
            members.forEach { pair ->
                val px = plane.eastMeters(pair.toLon)
                val py = plane.northMeters(pair.toLat)
                val best = (0 until drawn.size - 1).minOf { LineSimplifier.distanceToSegmentSq(px, py, x[it], y[it], x[it + 1], y[it + 1]) }
                assertTrue(Math.sqrt(best) <= ColoredRuns.TOLERANCE_METERS + 1e-6)
            }
        }
    }

    @Test
    fun `the band doubles until the pieces fit the cap`() {
        val pairs = circlePairs(100) { it.toDouble() }

        val out = ColoredRuns.bounded(listOf(pairs), maxPairs = 10, initialBand = 0.5)

        assertTrue("${out.size} pieces", out.size <= 10)
        assertEquals(pairs.first().fromLat, out.first().fromLat, 0.0)
        assertEquals(pairs.last().toLat, out.last().toLat, 0.0)
    }

    @Test
    fun `dashed joins and pairs that do not touch never merge`() {
        val pairs = circlePairs(6) { 5.0 }.toMutableList()
        pairs[2] = pairs[2].let { ColoredPair(it.fromLat, it.fromLon, it.toLat, it.toLon, it.value, dashed = true, via = it.via) }
        pairs.removeAt(4)

        val out = ColoredRuns.merge(pairs, band = 100.0)

        assertEquals(4, out.size)
        assertSame(pairs[2], out[1])
    }
}
