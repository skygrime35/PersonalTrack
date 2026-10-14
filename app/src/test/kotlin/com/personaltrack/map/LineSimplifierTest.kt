package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class LineSimplifierTest {
    /** Largest distance from a dropped vertex to the kept segment spanning it. */
    private fun maxDeviation(
        x: DoubleArray,
        y: DoubleArray,
        keep: BooleanArray,
    ): Double {
        var worst = 0.0
        var a = 0
        for (b in 1 until x.size) {
            if (!keep[b]) continue
            for (k in a + 1 until b) {
                worst = maxOf(worst, sqrt(LineSimplifier.distanceToSegmentSq(x[k], y[k], x[a], y[a], x[b], y[b])))
            }
            a = b
        }
        return worst
    }

    private fun randomWalk(
        n: Int,
        seed: Long,
    ): Pair<DoubleArray, DoubleArray> {
        val random = Random(seed)
        val x = DoubleArray(n)
        val y = DoubleArray(n)
        var heading = 0.0
        for (i in 1 until n) {
            heading += random.nextGaussian() * 0.3
            val step = 1.0 + 15.0 * random.nextDouble()
            x[i] = x[i - 1] + step * sin(heading)
            y[i] = y[i - 1] + step * cos(heading)
        }
        return x to y
    }

    @Test
    fun `every dropped vertex lies within the tolerance, the ends are kept`() {
        for (seed in 1L..20L) {
            val (x, y) = randomWalk(3_000, seed)
            for (tolerance in doubleArrayOf(0.5, 2.0, 10.0)) {
                val keep = LineSimplifier.keep(x, y, tolerance)
                assertTrue(keep.first() && keep.last())
                assertTrue(maxDeviation(x, y, keep) <= tolerance + 1e-9)
            }
        }
    }

    @Test
    fun `a straight line collapses to its two ends`() {
        val x = DoubleArray(500) { it * 2.0 }
        val y = DoubleArray(500) { it * 1.0 }

        val keep = LineSimplifier.keep(x, y, 0.5)

        assertEquals(2, keep.count { it })
    }

    @Test
    fun `forced vertices are kept and split the problem`() {
        val x = DoubleArray(100) { it.toDouble() }
        val y = DoubleArray(100)
        val forced = BooleanArray(100).also { it[40] = true }

        val keep = LineSimplifier.keep(x, y, 0.5, forced)

        assertEquals(listOf(0, 40, 99), keep.indices.filter { keep[it] })
    }

    @Test
    fun `a hairpin past the chord's ends is measured to the segment, not its line`() {
        // Out 100 m east and back to 50 m: every vertex is on the chord's supporting line.
        val x = doubleArrayOf(0.0, 50.0, 100.0, 75.0, 50.0)
        val y = DoubleArray(5)

        val keep = LineSimplifier.keep(x, y, 0.5)

        assertTrue("the turn-back vertex must stay", keep[2])
    }

    @Test
    fun `a 60k-vertex spiral stays bounded and fast (iterative, chunked)`() {
        val n = 60_000
        val x = DoubleArray(n) { (10.0 + it * 0.05) * cos(it * 0.01) }
        val y = DoubleArray(n) { (10.0 + it * 0.05) * sin(it * 0.01) }
        val started = System.nanoTime()

        val keep = LineSimplifier.keep(x, y, 0.5)

        val millis = (System.nanoTime() - started) / 1e6
        assertTrue("took $millis ms", millis < 2_000)
        assertTrue(maxDeviation(x, y, keep) <= 0.5 + 1e-9)
        assertTrue(keep.count { it } < n / 2)
    }
}
