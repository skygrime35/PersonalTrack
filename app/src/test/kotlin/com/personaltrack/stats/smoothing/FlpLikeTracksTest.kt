package com.personaltrack.stats.smoothing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.sqrt

/** The FLP-like profile reproduces the real facts it was calibrated on ([FlpProfile]). */
class FlpLikeTracksTest {
    private val stop = generate(FlpLikeScenarios.scenarios()[0])
    private val walk = generate(FlpLikeScenarios.scenarios()[2])

    @Test
    fun `still Doppler is a small bias, never 0_3 m per s, with a course only from 0_1 m per s`() {
        val still = stop.fixes.indices.filter { stop.stationary[it] }.map { stop.fixes[it] }
        val speeds = still.map { it.speedMps!!.toDouble() }.sorted()
        assertEquals(0.072, speeds[speeds.size / 2], 0.01)
        assertTrue(speeds.last() < 0.3)
        assertTrue(stop.fixes.all { (it.bearingDeg != null) == (it.speedMps!! >= 0.1f) })
    }

    @Test
    fun `indoor fixes wander slowly by metres at a constant optimistic accuracy`() {
        // The walk starts from rest outdoors: the indoor stop is the stationary fixes after it.
        val indices = stop.fixes.indices.filter { stop.stationary[it] && stop.fixes[it].ts - BASE_TS > 60_000L }
        val east = indices.map { TEST_PLANE.eastMeters(stop.fixes[it].lon) - stop.truthEast[it] }
        val north = indices.map { TEST_PLANE.northMeters(stop.fixes[it].lat) - stop.truthNorth[it] }
        val sigma = sqrt((east.sumOf { it * it } + north.sumOf { it * it }) / (2.0 * east.size))
        assertTrue("wander sigma $sigma", sigma in 3.0..10.0)
        val steps =
            (1 until indices.size).filter { stop.fixes[indices[it]].ts - stop.fixes[indices[it - 1]].ts in 900..1100 }
                .map { hypot(east[it] - east[it - 1], north[it] - north[it - 1]) }.sorted()
        assertTrue("1 s step p50 ${steps[steps.size / 2]}", steps[steps.size / 2] < 0.15)
        assertTrue(indices.all { stop.fixes[it].accuracyMeters == 3.0f })
    }

    @Test
    fun `walking Doppler dips to exactly 0 over about a tenth of the walk`() {
        val moving = walk.fixes.indices.filter { !walk.stationary[it] }
        val zero = moving.count { walk.fixes[it].speedMps == 0f }.toDouble() / moving.size
        assertTrue("zero share $zero", zero in 0.06..0.25)
    }
}
