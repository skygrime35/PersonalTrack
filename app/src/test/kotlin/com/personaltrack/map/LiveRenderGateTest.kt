package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Exercises the pure timing gate behind every live overlay upload on the Record screen.
 *
 * The first three tests are the regression net for "the live track doesn't show up on the Record
 * tab until you leave the tab and come back": the map style is ready before `tripPoints`' first
 * sampled emission, so the screen's first draw is always an empty one, and the effect restarts on
 * every GPS fix.
 */
class LiveRenderGateTest {
    private fun gate(minIntervalMs: Long = 5_000L) = LiveRenderGate<List<String>>(minIntervalMs) { it.size < 2 }

    private val empty = emptyList<String>()

    @Test
    fun `a draw that put nothing on screen does not arm the throttle window`() {
        val gate = gate()
        // Style ready at t=0, before the first sampled point set: the screen draws an empty track.
        assertEquals(LiveRenderGate.Decision.RenderNow, gate.decide(empty, nowMs = 0L, force = true))
        gate.commit(empty, nowMs = 0L)

        // 1s later the first real point set lands. It must be drawn straight away — arming the
        // window on the empty draw is what used to hide the track for a whole window.
        assertEquals(LiveRenderGate.Decision.RenderNow, gate.decide(listOf("a", "b"), nowMs = 1_000L))
    }

    @Test
    fun `a throttled change is postponed by the window's remaining time, not dropped`() {
        val gate = gate()
        val first = listOf("a", "b")
        gate.commit(first, nowMs = 0L)

        assertEquals(LiveRenderGate.Decision.RenderAfter(4_000L), gate.decide(listOf("a", "b", "c"), nowMs = 1_000L))
    }

    @Test
    fun `restarting on every fix converges on the end of the window instead of restarting it`() {
        val gate = gate()
        gate.commit(listOf("a", "b"), nowMs = 0L)

        // One restart per sampled fix, each with a fresh (longer) point list. The wait shrinks every
        // time: a caller cancelled mid-wait can never be pushed past the window it is already in.
        assertEquals(LiveRenderGate.Decision.RenderAfter(4_000L), gate.decide(listOf("a", "b", "c"), nowMs = 1_000L))
        assertEquals(LiveRenderGate.Decision.RenderAfter(3_000L), gate.decide(listOf("a", "b", "c", "d"), nowMs = 2_000L))
        assertEquals(LiveRenderGate.Decision.RenderAfter(1_000L), gate.decide(listOf("a", "b", "c", "d", "e"), nowMs = 4_000L))
        assertEquals(LiveRenderGate.Decision.RenderNow, gate.decide(listOf("a", "b", "c", "d", "e", "f"), nowMs = 5_000L))
    }

    @Test
    fun `unchanged content needs no redraw`() {
        val gate = gate()
        val points = listOf("a", "b")
        gate.commit(points, nowMs = 0L)

        assertEquals(LiveRenderGate.Decision.UpToDate, gate.decide(points, nowMs = 9_000L))
    }

    @Test
    fun `an equal but distinct list is treated as a change`() {
        val gate = gate()
        gate.commit(listOf("a", "b"), nowMs = 0L)

        // Identity, not equality: a redundant upload is cheap, a skipped one is a blank map.
        assertEquals(LiveRenderGate.Decision.RenderNow, gate.decide(listOf("a", "b"), nowMs = 5_000L))
    }

    @Test
    fun `a draw the caller never confirmed leaves the gate open`() {
        val gate = gate()
        val points = listOf("a", "b")

        // decide() alone changes nothing: a caller cancelled before it drew must be redecided, not
        // credited with a draw it never made.
        gate.decide(points, nowMs = 0L)
        gate.decide(points, nowMs = 1_000L)

        assertEquals(LiveRenderGate.Decision.RenderNow, gate.decide(points, nowMs = 2_000L))
    }

    @Test
    fun `force draws inside the window and rearms it on commit`() {
        val gate = gate()
        gate.commit(listOf("a", "b"), nowMs = 0L)

        assertEquals(LiveRenderGate.Decision.RenderNow, gate.decide(listOf("a", "b", "c"), nowMs = 1_000L, force = true))
        gate.commit(listOf("a", "b", "c"), nowMs = 1_000L)

        assertEquals(LiveRenderGate.Decision.RenderAfter(4_500L), gate.decide(listOf("a", "b", "c", "d"), nowMs = 1_500L))
    }

    @Test
    fun `the first draw is never delayed`() {
        assertEquals(LiveRenderGate.Decision.RenderNow, gate().decide(listOf("a", "b"), nowMs = 1_000_000L))
    }

    @Test
    fun `a draw exactly at the window's end is due`() {
        val gate = gate()
        gate.commit(listOf("a", "b"), nowMs = 0L)

        assertEquals(LiveRenderGate.Decision.RenderNow, gate.decide(listOf("a", "b", "c"), nowMs = 5_000L))
    }

    @Test
    fun `a backwards clock jump draws instead of stalling`() {
        val gate = gate()
        gate.commit(listOf("a", "b"), nowMs = 10_000L)

        assertEquals(LiveRenderGate.Decision.RenderNow, gate.decide(listOf("a", "b", "c"), nowMs = 1_000L))
    }

    @Test
    fun `without a drawsNothing predicate every committed draw arms the window`() {
        val gate = LiveRenderGate<List<String>>(minIntervalMs = 5_000L)
        gate.commit(empty, nowMs = 0L)

        assertEquals(LiveRenderGate.Decision.RenderAfter(4_000L), gate.decide(listOf("a"), nowMs = 1_000L))
    }
}
