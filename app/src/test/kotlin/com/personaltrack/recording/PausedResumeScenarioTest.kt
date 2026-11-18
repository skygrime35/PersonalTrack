package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.stats.smoothing.PausedResumeScenarios
import com.personaltrack.stats.smoothing.generate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The FLP-like 3 s scenarios of the 2026-10-20 bench addition ([PausedResumeScenarios]) through the recorder:
 * indoor bursts whose speed accuracy exceeds their speed never resume a pause, while a car pulling away under
 * a rounded accuracy and a walker leaving under a large one still resume and keep their departure.
 */
class PausedResumeScenarioTest {
    private val scenarios = PausedResumeScenarios.scenarios().map { it.name to generate(it) }

    /** Seconds since the first fix of every auto-pause resume. */
    private fun resumeSeconds(name: String): List<Long> {
        val fixes = scenarios.first { name in it.first }.second.fixes
        val pipeline = FixPipeline()
        var paused = false
        val resumes = ArrayList<Long>()
        fixes.forEach { fix ->
            val outcome = pipeline.onFix(fix.toRawFix(), INTERVAL_MILLIS)
            if (paused && !outcome.autoPaused) resumes += (fix.ts - fixes.first().ts) / 1_000
            paused = outcome.autoPaused
        }
        return resumes
    }

    @Test
    fun `four uncertain indoor bursts do not resume the pause`() {
        // One resume only: the walk out after the 15 min stop, which ends at 1 100 s.
        val resumes = resumeSeconds("uncertain Doppler bursts")
        assertTrue("resumed at $resumes s", resumes.single() >= 1_100)
        val track = scenarios.first { "uncertain Doppler bursts" in it.first }.second
        assertEquals(2, replayCurrent(track.fixes, INTERVAL_MILLIS).stored.map { it.segment }.distinct().size)
    }

    @Test
    fun `a car pulling away under a rounded speed accuracy resumes within 50 s and keeps its departure`() {
        val resume = resumeSeconds("pulling away").single()
        // The 30 s confirmation (2026-11-01) after a slow start; the departure is released from the stop.
        assertTrue("resumed at $resume s", resume in 240L..290L)
        val track = scenarios.first { "pulling away" in it.first }.second
        val distance = replayCurrent(track.fixes, INTERVAL_MILLIS).finalDistanceMeters
        assertTrue("distance $distance vs truth ${track.truthLength}", abs(distance - track.truthLength) <= 0.01 * track.truthLength)
    }

    @Test
    fun `a walker leaving under a large speed accuracy resumes on the drift before the Doppler could`() {
        val resume = resumeSeconds("leaving under a large").single()
        // Its Doppler is credible from 390 s on and would confirm 30 s later; the drift confirms first.
        assertTrue("resumed at $resume s", resume < PausedResumeScenarios.WALKER_CREDIBLE_FROM_SECOND + 30)
        val track = scenarios.first { "leaving under a large" in it.first }.second
        val stored = replayCurrent(track.fixes, INTERVAL_MILLIS).stored
        // The departure is stored from the stop: the first fix of the walking segment is within 15 m of it.
        val walk = stored.filter { it.segment == stored.last().segment }
        val stop = stored.first { it.segment != stored.last().segment }
        assertTrue(Geo.haversineMeters(stop.lat, stop.lon, walk.first().lat, walk.first().lon) < 15.0)
    }

    private companion object {
        const val INTERVAL_MILLIS = 3_000L
    }
}
