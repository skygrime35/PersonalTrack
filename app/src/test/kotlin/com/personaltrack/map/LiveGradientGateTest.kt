package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the pure time+ramp gate behind live gradient overlay refreshes during recording. */
class LiveGradientGateTest {
    private fun point(lat: Double = 45.0) = TrackRenderer.TrackPoint(lat = lat, lon = 5.0)

    @Test
    fun `the first call always renders`() {
        val gate = LiveGradientGate<String, Int>(compute = { listOf("seg") to 1 })

        val render = gate.onPoints(listOf(point()), nowMs = 0L)

        assertEquals(listOf("seg"), render!!.segments)
        assertEquals(1, render.boundsKey)
    }

    @Test
    fun `a call before the refresh interval elapses is skipped`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 5_000L, compute = { listOf("seg") to 1 })
        gate.onPoints(listOf(point()), nowMs = 0L)

        val render = gate.onPoints(listOf(point()), nowMs = 4_999L)

        assertNull(render)
    }

    @Test
    fun `a call at or after the refresh interval renders`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 5_000L, compute = { listOf("seg") to 1 })
        gate.onPoints(listOf(point()), nowMs = 0L)

        val render = gate.onPoints(listOf(point()), nowMs = 5_000L)

        assertTrue(render != null)
    }

    @Test
    fun `force renders despite the gate not having elapsed, and re-arms the timer`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 5_000L, compute = { listOf("seg") to 1 })
        gate.onPoints(listOf(point()), nowMs = 0L)

        val forced = gate.onPoints(listOf(point()), nowMs = 1_000L, force = true)
        assertTrue(forced != null)

        // Re-armed at 1_000L: 4_500L is still under 5_000ms since the forced render, so it's skipped.
        val skipped = gate.onPoints(listOf(point()), nowMs = 4_500L)
        assertNull(skipped)
    }

    @Test
    fun `rampChanged is true on the first render when the key is non-null`() {
        val gate = LiveGradientGate<String, Int>(compute = { listOf("seg") to 1 })

        val render = gate.onPoints(listOf(point()), nowMs = 0L)

        assertTrue(render!!.rampChanged)
    }

    @Test
    fun `rampChanged is false on the first render when the key is null`() {
        val gate = LiveGradientGate<String, Int>(compute = { listOf("seg") to null })

        val render = gate.onPoints(listOf(point()), nowMs = 0L)

        assertFalse(render!!.rampChanged)
    }

    @Test
    fun `rampChanged is true when the bounds key differs from the previous render`() {
        var key = 1
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 0L, compute = { listOf("seg") to key })
        gate.onPoints(listOf(point()), nowMs = 0L)

        key = 2
        val render = gate.onPoints(listOf(point()), nowMs = 1L)

        assertTrue(render!!.rampChanged)
    }

    @Test
    fun `rampChanged is false when the bounds key is unchanged from the previous render`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 0L, compute = { listOf("seg") to 1 })
        gate.onPoints(listOf(point()), nowMs = 0L)

        val render = gate.onPoints(listOf(point()), nowMs = 1L)

        assertFalse(render!!.rampChanged)
    }

    @Test
    fun `an empty point list still renders through compute`() {
        val gate =
            LiveGradientGate<String, Int>(compute = {
                    points ->
                if (points.isEmpty()) emptyList<String>() to null else listOf("seg") to 1
            })

        val render = gate.onPoints(emptyList(), nowMs = 0L)

        assertTrue(render!!.segments.isEmpty())
        assertNull(render.boundsKey)
    }
}
