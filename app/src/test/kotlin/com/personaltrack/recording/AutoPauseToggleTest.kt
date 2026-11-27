package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The auto-pause setting switched during a recording ([FixPipeline.autoPauseEnabled]): off while paused records from the
 * current fix and releases nothing held, and every switch restarts the detector from the next fix (owner's 2026-11 field
 * logs, trip 14: 10-70 min of stillness released per switch, and an instant pause on a 31 h old anchor mid-walk).
 */
class AutoPauseToggleTest {
    private val metersPerLonDegree = 78_710.0
    private val db = ArrayList<TrackPointEntity>()

    private fun fix(
        eastMeters: Double,
        ts: Long,
        speed: Float? = 0.05f,
        accuracy: Float = 5f,
    ) = TrackPointProcessor.RawFix(
        lat = 45.0,
        lon = 5.0 + eastMeters / metersPerLonDegree,
        ts = ts,
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = 0.3f,
    )

    /** One fix through [pipeline] the way the service drives it: purge on the pause edge, then store. */
    private fun FixPipeline.feed(
        fix: TrackPointProcessor.RawFix,
        intervalMillis: Long,
    ): FixPipeline.Outcome {
        val outcome = onFix(fix, intervalMillis)
        outcome.pauseAnchorTs?.let { anchor ->
            val safe = safePurgeAfterTs(db.toList(), anchor)
            db.removeAll { it.ts > safe }
            onPurged(db.toList())
        }
        outcome.stored.forEach { db += it.point }
        return outcome
    }

    /** Still at the stop at 7 s from 0 to [untilTs]: paused 2 minutes in, the fixes after that held. */
    private fun FixPipeline.stillUntil(untilTs: Long) {
        var ts = 0L
        while (ts <= untilTs) {
            feed(fix(ts % 3 * 1.0, ts), 7_000L)
            ts += 7_000L
        }
    }

    @Test
    fun `off while paused releases nothing held and opens the new segment at the current fix`() {
        val pipeline = FixPipeline()
        pipeline.stillUntil(1_400_000L)
        val segmentBefore = db.last().segment
        val storedBefore = db.size
        pipeline.autoPauseEnabled = false
        val off = pipeline.feed(fix(1.0, 1_407_000L), 7_000L)

        assertFalse(off.autoPaused)
        assertEquals(listOf(1_407_000L), off.stored.map { it.point.ts })
        assertTrue(off.stored.single().segment > segmentBefore)
        assertEquals(storedBefore + 1, db.size)
        val next = pipeline.feed(fix(2.0, 1_414_000L), 7_000L)
        assertEquals(off.stored.single().segment, next.stored.single().segment)
    }

    @Test
    fun `off while moving changes nothing`() {
        val toggled = FixPipeline()
        val plain = FixPipeline()
        val walk = (0 until 40).map { fix(9.8 * it, it * 7_000L, speed = 1.4f) }
        val a =
            walk.mapIndexed { i, f ->
                if (i == 20) toggled.autoPauseEnabled = false
                toggled.onFix(f, 7_000L).stored.map { it.point }
            }
        val b = walk.map { plain.onFix(it, 7_000L).stored.map { p -> p.point } }
        assertEquals(b, a)
        assertTrue(a.all { it.size == 1 })
    }

    @Test
    fun `on after off never pauses at once, restarts the pause delay and never purges back to the trip start`() {
        val pipeline = FixPipeline()
        // Auto-pause on at the trip start (the detector anchors there), off a minute later, 30 minutes still within the
        // drift radius, then on again.
        (0 until 9).forEach { pipeline.feed(fix(it % 3 * 1.0, it * 7_000L), 7_000L) }
        pipeline.autoPauseEnabled = false
        var ts = 63_000L
        while (ts < 1_863_000L) {
            assertTrue(pipeline.feed(fix(ts / 7_000 % 3 * 1.0, ts), 7_000L).stored.isNotEmpty())
            ts += 7_000L
        }
        val storedBeforeOn = db.size
        pipeline.autoPauseEnabled = true
        val enabledAt = ts
        val outcomes = (0 until 30).map { pipeline.feed(fix(it % 3 * 1.0, enabledAt + it * 7_000L), 7_000L) }

        val firstPaused = outcomes.indexOfFirst { it.autoPaused }
        assertEquals("pauses one pause delay after the switch, not at once", 18, firstPaused)
        assertEquals(enabledAt, outcomes[firstPaused].pauseAnchorTs)
        assertTrue("nothing before the switch purged", db.size >= storedBeforeOn + 1)
        assertTrue(db.take(storedBeforeOn).first().ts == 0L)
    }

    @Test
    fun `on during a walk back towards a stale stop stores the walk, off stores no held fix`() {
        val pipeline = FixPipeline()
        // Paused during a long indoor stay, then auto-pause off: recorded from the next fix only.
        pipeline.stillUntil(1_400_000L)
        pipeline.autoPauseEnabled = false
        assertEquals(1, pipeline.feed(fix(1.0, 1_403_000L), 3_000L).stored.size)
        // A 100 m walk out at 3 s with auto-pause off.
        var ts = 1_403_000L
        var east = 1.0
        repeat(35) {
            ts += 3_000L
            east += 2.9
            pipeline.feed(fix(east, ts, speed = 1.0f), 3_000L)
        }
        // On during the walk back, 42 m out, at 1.2 m/s by the positions while the Doppler reads 0.4 m/s, towards the old
        // stop, then back again. (A walk back at under 0.5 m/s by the positions too is purged at the next pause like any
        // such creep: the detector's own limit, not the switch's.)
        val back = ArrayList<Long>()
        east = 42.0
        pipeline.autoPauseEnabled = true
        ts += 3_000L
        val enabled = pipeline.feed(fix(east, ts, speed = 0.4f), 3_000L)
        assertFalse("no instant pause on the stale anchor", enabled.autoPaused)
        assertNull(enabled.pauseAnchorTs)
        back += ts
        repeat(11) {
            ts += 3_000L
            east -= 3.6
            back += ts
            assertFalse(pipeline.feed(fix(east, ts, speed = 0.4f), 3_000L).autoPaused)
        }
        val stay = (1..80).map { pipeline.feed(fix(east + it % 3, ts + it * 3_000L, speed = 0.05f), 3_000L) }
        assertTrue("the stop during a long indoor stay pauses", stay.any { it.pauseAnchorTs != null })
        val stored = db.map { it.ts }.toSet()
        assertTrue("the walk back is stored and survives the purge", back.all { it in stored })
    }

    @Test
    fun `a restarted recorder seeded paused, switched off, records from the current fix`() {
        val lastStored = fix(0.0, 1_000_000L, speed = 0f).toPoint(4).copy(tripId = 1L)
        val restarted =
            FixPipeline().apply {
                adoptSeeded(TrackPointProcessor().apply { seed(listOf(lastStored)) })
                resumeAfterRestart(lastStored)
            }
        (0 until 20).forEach { assertTrue(restarted.onFix(fix(1.0, 3_400_000L + it * 3_000L), 3_000L).autoPaused) }
        restarted.autoPauseEnabled = false
        val off = restarted.onFix(fix(1.0, 3_460_000L), 3_000L)
        assertEquals(listOf(3_460_000L), off.stored.map { it.point.ts })
        assertEquals(5, off.stored.single().segment)
    }
}
