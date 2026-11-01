package com.personaltrack.stats.smoothing

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class KinematicJumpsTest {
    @Test
    fun `false fast fixes at a signal loss are not drawn nor counted`() {
        val track = generate(ArrivalScenarios.scenarios().first { "signal loss" in it.name })
        val error = SmoothedTotals.of(track.fixes).distanceMeters / track.truthLength - 1.0
        assertTrue("distance error ${100 * error} %", abs(error) < 0.03)
    }

    @Test
    fun `a fast drive whose steps match its readings is untouched`() {
        val track = generate(NightScenarios.scenarios().first { "laps" in it.name })
        val inputs = RunInputs(track.fixes.size).apply { load(track.fixes, 0, track.fixes.size, TEST_PLANE) }
        assertTrue((0 until inputs.length).none { inputs.positionWeight[it] == SmoothingModel.MIN_WEIGHT })
    }
}
