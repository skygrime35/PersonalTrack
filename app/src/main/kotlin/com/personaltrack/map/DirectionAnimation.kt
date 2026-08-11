package com.personaltrack.map

import com.personaltrack.data.settings.DirectionDisplay

/**
 * Pure decisions/math for [DirectionRenderer]'s "flow" effect, kept separate so they are
 * JVM-testable without a real MapLibre engine (unlike the rest of that object — see its doc).
 */
object DirectionAnimation {
    /** True when [mode] wants the chevron symbol layer (CHEVRONS or BOTH). */
    fun showsChevrons(mode: DirectionDisplay): Boolean = mode == DirectionDisplay.CHEVRONS || mode == DirectionDisplay.BOTH

    /** True when [mode] wants the dashed "flow" line layer (ANIMATED or BOTH), moving or not. */
    fun showsAnimatedLayer(mode: DirectionDisplay): Boolean = mode == DirectionDisplay.ANIMATED || mode == DirectionDisplay.BOTH

    /**
     * True when the flow layer should actually scroll. False when the system's "remove animations"
     * setting is on (animator duration scale 0) — the dashed layer still renders, just frozen on its
     * first phase, instead of being hidden entirely.
     */
    fun shouldAnimate(
        mode: DirectionDisplay,
        reducedMotion: Boolean,
    ): Boolean = showsAnimatedLayer(mode) && !reducedMotion

    /**
     * Precomputes [steps] dasharray patterns (dash length, gap length in line-width units) that,
     * cycled through at a steady pace, read as the dash pattern sliding forward along the line.
     * Each entry either `[dash, gap]` (phase 0) or `[leadGap, dash, gap]`: a growing gap before the
     * first dash makes that dash appear to start further along the line on every successive phase.
     */
    fun dashPhases(
        steps: Int,
        dashLength: Float,
        gapLength: Float,
    ): List<List<Float>> {
        require(steps > 0) { "steps must be positive" }
        require(dashLength > 0f) { "dashLength must be positive" }
        require(gapLength > 0f) { "gapLength must be positive" }
        val period = dashLength + gapLength
        return (0 until steps).map { i ->
            val leadGap = period * i / steps
            if (leadGap <= 0f) listOf(dashLength, gapLength) else listOf(leadGap, dashLength, gapLength)
        }
    }
}
