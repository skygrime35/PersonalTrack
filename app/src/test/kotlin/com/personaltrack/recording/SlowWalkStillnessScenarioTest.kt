package com.personaltrack.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reported field case, end to end: "small jumps in the trace, often when I am slow, on foot in
 * particular" — ultra precision (1 Hz), `RAW_GPS`, auto-pause on, and an accelerometer that reads a
 * hand-steady gait as motionless. Three mechanisms compounded, none of which any single engine's own
 * tests could see:
 *  1. [StillnessDetector][com.personaltrack.recording.sensors.StillnessDetector] read the walk as
 *     still (its variance threshold sat above real gait variance);
 *  2. that reading vetoed *both* of [AutoPauseDetector]'s gradual resume paths, so the
 *     candidate-stationary state held until drift crossed the ambiguous band's upper bound — tens of
 *     seconds at a walking pace — with [AutoPauseDetector.isWithinStationaryEscapeHatch] skipping
 *     every fix in between, and
 *  3. because those fixes never reached [TrackPointProcessor.process], the examined-fix reference
 *     stayed frozen, so the fix that finally escaped measured a gap that never happened and started a
 *     new segment: a hole on the map, with the transition's distance and moving time dropped.
 *
 * [walk] mirrors `RecordingService.handleFix`'s own branch order (auto-pause, escape hatch, process)
 * over a straight-line walk, which is what makes the three engines' interaction testable at all.
 */
class SlowWalkStillnessScenarioTest {
    private val metersPerLonDegree = 78_710.0 // matches AutoPauseDetectorTest's approximation at lat 45
    private val ultraIntervalMillis = 1_000L

    private fun lonOffsetMeters(meters: Double) = meters / metersPerLonDegree

    @Test
    fun `a slow walk records normally while the accelerometer insists the phone is motionless`() {
        val walk = walk(seconds = 60, paceMps = 1.2, accuracy = 8f, reportSpeed = true)
        assertFalse("a 1 minute walk must never reach auto-pause", walk.everPaused)
        // The Doppler streak re-anchors every second fix, so the candidate-stationary state exists
        // only between them — and the escape hatch stands down on those fixes because they report a
        // speed above the resume threshold. Nothing is dropped from storage.
        assertEquals(0, walk.hatchSkips)
        assertTrue("only ${walk.storedOffsets.size} points stored over 72 m", walk.storedOffsets.size >= 11)
        assertTrue("segments were ${walk.segments}", walk.segments.all { it == 0 })
        // The anchored displacement gate coalesces the trace onto ~6 m steps; it never loses ground.
        assertEquals(walk.storedOffsets.last(), walk.distanceMeters, 1.0)
        assertTrue("credited only ${walk.distanceMeters} m of 72 m walked", walk.distanceMeters >= 60.0)
    }

    @Test
    fun `a walk with no doppler reading still latches, but the trace joins across it instead of breaking`() {
        // Residual risk, deliberately documented rather than papered over: with no speed to contradict
        // it, a false stillness reading vetoes the ambiguous drift band, and only the band's upper
        // bound (30 m at this accuracy) ends the candidate window — one stored point every 26 s at
        // this pace, a coarse trace. What must not happen any more is the segment break that turned
        // each escape into a hole with its distance and moving time dropped.
        val walk = walk(seconds = 60, paceMps = 1.2, accuracy = 8f, reportSpeed = false)
        assertFalse(walk.everPaused)
        assertTrue("the hatch swallowed only ${walk.hatchSkips} fixes", walk.hatchSkips > 20)
        assertTrue("segments were ${walk.segments}", walk.segments.all { it == 0 })
        // Stored at t=0, t=26 and t=52: the first fix past the 30 m band, each time.
        assertEquals(3, walk.storedOffsets.size)
        assertEquals(62.4, walk.storedOffsets.last(), 0.5)
        // Coarsely sampled, but every metre between two stored points is still credited.
        assertEquals(walk.storedOffsets.last(), walk.distanceMeters, 1.0)
    }

    private data class Walk(
        val storedOffsets: List<Double>,
        val segments: List<Int>,
        val hatchSkips: Int,
        val distanceMeters: Double,
        val everPaused: Boolean,
    )

    /**
     * Walks due east at [paceMps] for [seconds], one fix per second, with the accelerometer claiming
     * stillness on every one of them. [reportSpeed] false models a chipset that never reports a
     * Doppler speed, which removes both the resume streak and the escape hatch's speed exemption.
     */
    private fun walk(
        seconds: Int,
        paceMps: Double,
        accuracy: Float,
        reportSpeed: Boolean,
    ): Walk {
        val processor = TrackPointProcessor()
        val autoPause = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)
        val storedOffsets = mutableListOf<Double>()
        val segments = mutableListOf<Int>()
        var hatchSkips = 0
        var everPaused = false
        var distanceMeters = 0.0
        for (second in 0..seconds) {
            val offsetMeters = paceMps * second
            val lon = 5.0 + lonOffsetMeters(offsetMeters)
            val speedMps = if (reportSpeed) paceMps.toFloat() else null
            val fix = TrackPointProcessor.RawFix(45.0, lon, second * 1_000L, accuracy, speedMps = speedMps)
            val paused = autoPause.onFix(45.0, lon, second * 1_000L, accuracy, speedMps, imuStill = true)
            everPaused = everPaused || paused
            if (paused) {
                processor.noteSkipped(fix)
                continue
            }
            if (autoPause.isWithinStationaryEscapeHatch(45.0, lon, accuracy, speedMps)) {
                hatchSkips++
                processor.noteSkipped(fix)
                continue
            }
            val processed = processor.process(fix, ultraIntervalMillis) ?: continue
            storedOffsets += offsetMeters
            segments += processed.segment
            distanceMeters = processed.cumulativeDistanceMeters
        }
        return Walk(storedOffsets, segments, hatchSkips, distanceMeters, everPaused)
    }
}
