package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the pure recompute+ramp gate behind live gradient overlay refreshes during recording. */
class LiveGradientGateTest {
    private fun point(lat: Double = 45.0) = TrackRenderer.TrackPoint(lat = lat, lon = 5.0)

    private fun pair() = listOf(point(), point(lat = 45.1))

    @Test
    fun `the first render always computes`() {
        val gate = LiveGradientGate<String, Int>(compute = { listOf("seg") to 1 })

        val render = gate.render(pair(), nowMs = 0L)

        assertEquals(listOf("seg"), render.segments)
        assertEquals(1, render.boundsKey)
    }

    @Test
    fun `the first draw is due immediately`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 5_000L, compute = { listOf("seg") to 1 })

        assertEquals(LiveRenderGate.Decision.RenderNow, gate.timing.decide(pair(), nowMs = 0L))
    }

    @Test
    fun `a draw before the refresh interval elapses is postponed, not dropped`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 5_000L, compute = { listOf("seg") to 1 })
        gate.render(pair(), nowMs = 0L)

        // Regression: this used to return null, and the SPEED/ALTITUDE call site turned that null
        // into a bare `return` — the skipped fixes were never redrawn.
        assertEquals(LiveRenderGate.Decision.RenderAfter(1L), gate.timing.decide(pair(), nowMs = 4_999L))
    }

    @Test
    fun `a draw at or after the refresh interval is due`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 5_000L, compute = { listOf("seg") to 1 })
        gate.render(pair(), nowMs = 0L)

        assertEquals(LiveRenderGate.Decision.RenderNow, gate.timing.decide(pair(), nowMs = 5_000L))
    }

    @Test
    fun `force renders despite the window not having elapsed, and re-arms the timer`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 5_000L, compute = { listOf("seg") to 1 })
        gate.render(pair(), nowMs = 0L)

        assertEquals(LiveRenderGate.Decision.RenderNow, gate.timing.decide(pair(), nowMs = 1_000L, force = true))
        gate.render(pair(), nowMs = 1_000L)

        // Re-armed at 1_000L: 4_500L is still under 5_000ms since the forced render.
        assertEquals(LiveRenderGate.Decision.RenderAfter(1_500L), gate.timing.decide(pair(), nowMs = 4_500L))
    }

    @Test
    fun `a point set too short to draw a segment does not arm the window`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 5_000L, compute = { listOf("seg") to 1 })

        // The empty first draw every fresh subscription starts with (see LiveRenderGate's doc).
        gate.render(emptyList(), nowMs = 0L)

        assertEquals(LiveRenderGate.Decision.RenderNow, gate.timing.decide(pair(), nowMs = 1_000L))
    }

    @Test
    fun `rampChanged is true on the first render when the key is non-null`() {
        val gate = LiveGradientGate<String, Int>(compute = { listOf("seg") to 1 })

        assertTrue(gate.render(pair(), nowMs = 0L).rampChanged)
    }

    @Test
    fun `rampChanged is false on the first render when the key is null`() {
        val gate = LiveGradientGate<String, Int>(compute = { listOf("seg") to null })

        assertFalse(gate.render(pair(), nowMs = 0L).rampChanged)
    }

    @Test
    fun `rampChanged is true when the bounds key differs from the previous render`() {
        var key = 1
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 0L, compute = { listOf("seg") to key })
        gate.render(pair(), nowMs = 0L)

        key = 2

        assertTrue(gate.render(pair(), nowMs = 1L).rampChanged)
    }

    @Test
    fun `rampChanged is false when the bounds key is unchanged from the previous render`() {
        val gate = LiveGradientGate<String, Int>(minRefreshIntervalMs = 0L, compute = { listOf("seg") to 1 })
        gate.render(pair(), nowMs = 0L)

        assertFalse(gate.render(pair(), nowMs = 1L).rampChanged)
    }

    @Test
    fun `an empty point list still renders through compute`() {
        val gate =
            LiveGradientGate<String, Int>(compute = { points ->
                if (points.isEmpty()) emptyList<String>() to null else listOf("seg") to 1
            })

        val render = gate.render(emptyList(), nowMs = 0L)

        assertTrue(render.segments.isEmpty())
        assertEquals(null, render.boundsKey)
    }
}
