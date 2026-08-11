package com.personaltrack.map

import com.personaltrack.data.settings.DirectionDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectionAnimationTest {
    @Test
    fun `showsChevrons is true only for CHEVRONS and BOTH`() {
        assertFalse(DirectionAnimation.showsChevrons(DirectionDisplay.OFF))
        assertTrue(DirectionAnimation.showsChevrons(DirectionDisplay.CHEVRONS))
        assertFalse(DirectionAnimation.showsChevrons(DirectionDisplay.ANIMATED))
        assertTrue(DirectionAnimation.showsChevrons(DirectionDisplay.BOTH))
    }

    @Test
    fun `showsAnimatedLayer is true only for ANIMATED and BOTH`() {
        assertFalse(DirectionAnimation.showsAnimatedLayer(DirectionDisplay.OFF))
        assertFalse(DirectionAnimation.showsAnimatedLayer(DirectionDisplay.CHEVRONS))
        assertTrue(DirectionAnimation.showsAnimatedLayer(DirectionDisplay.ANIMATED))
        assertTrue(DirectionAnimation.showsAnimatedLayer(DirectionDisplay.BOTH))
    }

    @Test
    fun `shouldAnimate is false whenever reduced motion is on, even for ANIMATED or BOTH`() {
        assertFalse(DirectionAnimation.shouldAnimate(DirectionDisplay.ANIMATED, reducedMotion = true))
        assertFalse(DirectionAnimation.shouldAnimate(DirectionDisplay.BOTH, reducedMotion = true))
    }

    @Test
    fun `shouldAnimate is true for ANIMATED or BOTH without reduced motion`() {
        assertTrue(DirectionAnimation.shouldAnimate(DirectionDisplay.ANIMATED, reducedMotion = false))
        assertTrue(DirectionAnimation.shouldAnimate(DirectionDisplay.BOTH, reducedMotion = false))
    }

    @Test
    fun `shouldAnimate is false for OFF or CHEVRONS regardless of reduced motion`() {
        assertFalse(DirectionAnimation.shouldAnimate(DirectionDisplay.OFF, reducedMotion = false))
        assertFalse(DirectionAnimation.shouldAnimate(DirectionDisplay.CHEVRONS, reducedMotion = false))
    }

    @Test
    fun `dashPhases returns the requested number of phases`() {
        val phases = DirectionAnimation.dashPhases(steps = 6, dashLength = 1.5f, gapLength = 1.5f)

        assertEquals(6, phases.size)
    }

    @Test
    fun `dashPhases first phase has no leading gap`() {
        val phases = DirectionAnimation.dashPhases(steps = 4, dashLength = 2f, gapLength = 3f)

        assertEquals(listOf(2f, 3f), phases.first())
    }

    @Test
    fun `dashPhases later phases carry a strictly growing leading gap`() {
        val phases = DirectionAnimation.dashPhases(steps = 4, dashLength = 2f, gapLength = 3f)
        val laterPhases = phases.drop(1)

        assertTrue(laterPhases.all { it.size == 3 && it.first() > 0f })
        val leadGaps = laterPhases.map { it.first() }
        assertEquals(leadGaps.sorted(), leadGaps)
    }

    @Test
    fun `dashPhases rejects non-positive inputs`() {
        assertThrows(IllegalArgumentException::class.java) { DirectionAnimation.dashPhases(0, 1f, 1f) }
        assertThrows(IllegalArgumentException::class.java) { DirectionAnimation.dashPhases(4, 0f, 1f) }
        assertThrows(IllegalArgumentException::class.java) { DirectionAnimation.dashPhases(4, 1f, 0f) }
    }
}
