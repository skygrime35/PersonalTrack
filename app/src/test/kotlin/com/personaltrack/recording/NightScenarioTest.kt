package com.personaltrack.recording

import com.personaltrack.stats.smoothing.NightScenarios
import com.personaltrack.stats.smoothing.generate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The FLP-like night scenarios of the 2026-11-01 bench addition ([NightScenarios]) through the recorder: indoor Doppler
 * bursts whose positions move with them, at 3 s and at 1 Hz, never resume the pause nor keep it from engaging; the walk
 * out after the night still resumes and is stored whole.
 */
class NightScenarioTest {
    private val scenarios = (NightScenarios.scenarios() + NightScenarios.scenarios3s()).map { it.name to generate(it) }

    /** Seconds since the first fix of every auto-pause resume, and of the first pause. */
    private fun replay(name: String): Pair<List<Long>, Long?> {
        val entry = scenarios.first { name in it.first }
        val fixes = entry.second.fixes
        val interval = entry.second.scenario.intervalSeconds * 1_000L
        val pipeline = FixPipeline()
        var paused = false
        var firstPause: Long? = null
        val resumes = ArrayList<Long>()
        fixes.forEach { fix ->
            val outcome = pipeline.onFix(fix.toRawFix(), interval)
            val second = (fix.ts - fixes.first().ts) / 1_000
            if (paused && !outcome.autoPaused) resumes += second
            if (!paused && outcome.autoPaused && firstPause == null) firstPause = second
            paused = outcome.autoPaused
        }
        return resumes to firstPause
    }

    @Test
    fun `coherent bursts at 3 s through a 40 min night never resume the pause`() {
        val (resumes, firstPause) = replay("coherent Doppler bursts")
        // Arrival at 201 s, paused two minutes later; the walk out starts at 2 601 s.
        assertTrue("paused at $firstPause s", firstPause != null && firstPause <= 340)
        assertTrue("resumed at $resumes s", resumes.size == 1 && resumes.single() >= 2_601)
    }

    @Test
    fun `short bursts at 1 Hz neither keep the pause from engaging nor resume it`() {
        val (resumes, firstPause) = replay("short Doppler bursts")
        assertTrue("paused at $firstPause s", firstPause != null && firstPause <= 450)
        assertTrue("resumed at $resumes s", resumes.size == 1 && resumes.single() >= 1_701)
        val track = scenarios.first { "short Doppler bursts" in it.first }.second
        assertEquals(2, replayCurrent(track.fixes, 1_000L).stored.map { it.segment }.distinct().size)
    }
}
