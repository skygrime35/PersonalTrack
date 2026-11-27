package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FixPipelineTest {
    private val pipeline = FixPipeline()
    private val metersPerLonDegree = 78_710.0

    private fun fix(
        eastMeters: Double,
        ts: Long,
        accuracy: Float? = 8f,
        speed: Float? = null,
    ) = TrackPointProcessor.RawFix(
        lat = 45.0,
        lon = 5.0 + eastMeters / metersPerLonDegree,
        ts = ts,
        accuracyMeters = accuracy,
        speedMps = speed,
    )

    @Test
    fun `the live dot follows a moving fix past the accuracy ceiling, which is not stored`() {
        pipeline.onFix(fix(0.0, 0L, speed = 15f), 1_000L)
        val outcome = pipeline.onFix(fix(15.0, 1_000L, accuracy = 150f, speed = 15f), 1_000L)
        assertTrue(outcome.stored.isEmpty())
        assertEquals(5.0 + 15.0 / metersPerLonDegree, outcome.display.lon, 1e-12)
    }

    @Test
    fun `a still fix past the ceiling leaves the dot on its anchor`() {
        pipeline.onFix(fix(0.0, 0L, speed = 0f), 1_000L)
        val outcome = pipeline.onFix(fix(60.0, 1_000L, accuracy = 150f, speed = 0f), 1_000L)
        assertEquals(5.0, outcome.display.lon, 1e-12)
    }

    @Test
    fun `every fix under the ceiling is stored while not paused, stationary or not`() {
        val stored = (0 until 10).count { pipeline.onFix(fix(0.3 * it, it * 7_000L, speed = 0.1f), 7_000L).stored.isNotEmpty() }
        assertEquals(10, stored)
    }

    @Test
    fun `auto-pause holds fixes back and reports its anchor once, on the pause edge`() {
        val outcomes = (0..20).map { pipeline.onFix(fix(0.0, it * 7_000L, speed = 0.05f), 7_000L) }
        val edges = outcomes.filter { it.pauseAnchorTs != null }
        assertEquals(1, edges.size)
        assertEquals(0L, edges.single().pauseAnchorTs)
        val firstPaused = outcomes.indexOfFirst { it.autoPaused }
        assertTrue(outcomes.drop(firstPaused).all { it.autoPaused && it.stored.isEmpty() })
    }

    @Test
    fun `with auto-pause off nothing ever pauses`() {
        pipeline.autoPauseEnabled = false
        val outcomes = (0..30).map { pipeline.onFix(fix(0.0, it * 7_000L, speed = 0.05f), 7_000L) }
        assertTrue(outcomes.none { it.autoPaused || it.pauseAnchorTs != null })
        assertTrue(outcomes.all { it.stored.isNotEmpty() })
    }

    @Test
    fun `a stop right after a hole is stored, then paused, and the walk before the hole survives the purge`() {
        val db = ArrayList<TrackPointEntity>()

        fun feed(fix: TrackPointProcessor.RawFix): FixPipeline.Outcome {
            val outcome = pipeline.onFix(fix, 7_000L)
            outcome.pauseAnchorTs?.let { anchorTs ->
                val safeAfterTs = pipeline.safePurgeAfterTs(db.toList(), anchorTs)
                db.removeAll { it.ts > safeAfterTs }
                pipeline.onPurged(db.toList())
            }
            outcome.stored.forEach { db += it.point }
            return outcome
        }
        val walk = (0 until 10).map { fix(1.4 * 7 * it, it * 7_000L, speed = 1.4f) }
        walk.forEach { feed(it) }
        // A 60 s hole, then the walker stands still.
        val afterHole = (0 until 25).map { feed(fix(1.4 * 7 * 9, 123_000L + it * 7_000L, speed = 0.05f)) }

        assertEquals(1, afterHole.first().stored.single().segment)
        assertTrue(afterHole.any { it.pauseAnchorTs != null })
        assertEquals(walk.size, db.count { it.segment == 0 })
    }

    @Test
    fun `on resume the departure held back while paused is stored first, from the last fix still at the stop`() {
        val db = ArrayList<TrackPointEntity>()
        (0..20).forEach { i -> pipeline.onFix(fix(0.0, i * 7_000L, speed = 0.05f), 7_000L).stored.forEach { db += it.point } }
        // Paused by now. One more jitter fix at the stop, then a brisk walk away: 17.5 m per fix, so the
        // first one is already past the 15 m drift radius.
        pipeline.onFix(fix(1.0, 147_000L, speed = 0.05f), 7_000L)
        val departure = (1..7).map { pipeline.onFix(fix(17.5 * it, 147_000L + it * 7_000L, speed = 2.5f), 7_000L) }

        assertTrue(departure.take(5).all { it.autoPaused && it.stored.isEmpty() })
        // Six Doppler fixes over 35 s confirm the departure (30 s at least while paused).
        val resumed = departure[5]
        assertTrue(!resumed.autoPaused)
        // The last fix at the stop (1 m), then the walking fixes, then the resuming one.
        assertEquals((0..6).map { 147_000L + it * 7_000L }, resumed.stored.map { it.point.ts })
        assertEquals(1, resumed.stored.map { it.segment }.distinct().size)
        assertTrue(resumed.stored.first().segment > db.last().segment)
        assertEquals(1, departure[6].stored.size)
    }

    @Test
    fun `the held fixes are bounded, and all of them are released when none is still at the stop`() {
        (0..20).forEach { pipeline.onFix(fix(0.0, it * 7_000L, speed = 0.05f), 7_000L) }
        // The stop's quiet Doppler median vetoes a drift resume: a long creep away without any speed stays
        // paused, every fix off the stop and none reading still.
        val creep = FixPipeline.MAX_HELD_FIXES + 30
        (1..creep).forEach { pipeline.onFix(fix(20.0 + it, (20 + it) * 7_000L, speed = null), 7_000L) }
        val resumed = (1..6).map { pipeline.onFix(fix(20.0 + creep + 10.0 * it, (20 + creep + it) * 7_000L, speed = 1.4f), 7_000L) }.last()

        assertTrue(!resumed.autoPaused)
        assertEquals(FixPipeline.MAX_HELD_FIXES + 1, resumed.stored.size)
    }

    @Test
    fun `a departure never starts at a fix still at the stop before a hole`() {
        (0..60).forEach { pipeline.onFix(fix(0.0, it * 3_000L, speed = 0.05f), 3_000L) }
        // Paused; the provider then falls silent for 5 minutes (a phone left still overnight), and the departure follows
        // the hole at once: the last paused fix before it, still at the stop, must not be stored as a segment of its own.
        val afterHole = 180_000L + 300_000L
        val outcomes = (0 until 12).map { pipeline.onFix(fix(4.0 * it, afterHole + it * 3_000L, speed = 1.3f), 3_000L) }
        val resumed = outcomes.first { it.stored.isNotEmpty() }
        assertEquals(afterHole, resumed.stored.first().point.ts)
        assertEquals(1, resumed.stored.map { it.segment }.distinct().size)
    }

    @Test
    fun `a fix refused at the ceiling is a delivery, not a hole the departure stops at`() {
        // Paused at a stop at 12 s, then a car pulls away: still at 0 m, 6 m/s at 69 m, one cell-grade fix refused at the
        // ceiling, then 12 m/s at 780 m: 38 s between the two held fixes around it, over the 36 s hole limit at 12 s
        // (owner's 2026-11-09 departure, which lost about 600 m). The delivered stream has no hole: the release starts at
        // the still fix and stays one segment.
        (0..20).forEach { pipeline.onFix(fix(0.0, it * 12_000L, speed = 0.05f), 12_000L) }
        val still = 21 * 12_000L
        pipeline.onFix(fix(0.0, still, accuracy = 6f, speed = 0f), 12_000L)
        pipeline.onFix(fix(69.0, still + 15_000L, accuracy = 6f, speed = 6.25f), 12_000L)
        pipeline.onFix(fix(500.0, still + 37_000L, accuracy = 135f), 12_000L)
        val drive =
            (0 until 6).map {
                pipeline.onFix(fix(780.0 + 160.0 * it, still + 53_000L + it * 13_000L, accuracy = 7f, speed = 12f), 12_000L)
            }
        val resumed = drive.first { it.stored.isNotEmpty() }
        assertEquals(still, resumed.stored.first().point.ts)
        assertEquals(1, resumed.stored.map { it.segment }.distinct().size)
    }

    @Test
    fun `the departure starts at the last fix at the stop before the streak that confirmed the resume`() {
        (0..45).forEach { pipeline.onFix(fix(0.0, it * 3_000L, speed = 0.05f), 3_000L) }
        // A slow start round a bend: out to 16 m, back within the radius at 12 m, then away; the Doppler
        // streak that confirms the resume starts at the 16 m fix, after which the walker is back at 12 m.
        val east = listOf(5.0, 16.0, 12.0) + (0 until 9).map { 20.0 + 5.0 * it }
        val outcomes = east.mapIndexed { i, e -> pipeline.onFix(fix(e, 138_000L + i * 3_000L, speed = if (i == 0) 0.4f else 1.3f), 3_000L) }

        // Resumed on the 11th fast fix (30 s after the streak began); the release starts at the 5 m fix,
        // not at the 12 m one inside the streak.
        val resumed = outcomes.first { it.stored.isNotEmpty() }
        assertEquals((0 until 12).map { 138_000L + it * 3_000L }, resumed.stored.map { it.point.ts })
    }

    // --- Service restart on a recording trip (probable restart on the 2026-10-19 field trip) -------------

    private val lastStored = fix(0.0, 1_000_000L, speed = 0f).toPoint(4).copy(tripId = 1L)

    private fun restarted(): FixPipeline =
        FixPipeline().apply {
            adoptSeeded(TrackPointProcessor().apply { seed(listOf(lastStored)) })
            resumeAfterRestart(lastStored)
        }

    @Test
    fun `a restart at a stop long after the last point starts paused and stores no phantom segment`() {
        val restarted = restarted()
        // 40 min later, 3 minutes of still fixes jittering round the stop at 3 s.
        val outcomes = (0 until 60).map { restarted.onFix(fix(3.0 * (it % 3), 3_400_000L + it * 3_000L, speed = 0f), 3_000L) }
        assertTrue(outcomes.all { it.autoPaused && it.stored.isEmpty() && it.pauseAnchorTs == null })
    }

    @Test
    fun `without the restart seed the same stop stores fixes before pausing`() {
        val fresh = FixPipeline().apply { adoptSeeded(TrackPointProcessor().apply { seed(listOf(lastStored)) }) }
        val outcomes = (0 until 60).map { fresh.onFix(fix(3.0 * (it % 3), 3_400_000L + it * 3_000L, speed = 0f), 3_000L) }
        assertTrue(outcomes.count { it.stored.isNotEmpty() } >= 40)
        assertEquals(1, outcomes.count { it.pauseAnchorTs != null })
    }

    @Test
    fun `a restarted recorder resumes on a departure, stored from the stop in a new segment`() {
        val restarted = restarted()
        restarted.onFix(fix(2.0, 3_400_000L, speed = 0f), 3_000L)
        val walk = (1..12).map { restarted.onFix(fix(4.0 * it, 3_400_000L + it * 3_000L, speed = 1.3f), 3_000L) }
        val resumed = walk.first { !it.autoPaused }
        // From the first walking fix (4 m, still within the stop's radius, where the confirming streak began).
        assertEquals(3_403_000L, resumed.stored.first().point.ts)
        assertTrue(resumed.stored.all { it.segment == 5 })
    }

    @Test
    fun `a restart within the pause delay, or with auto-pause off, records at once`() {
        val soon = restarted()
        assertTrue(soon.onFix(fix(1.0, 1_000_000L + 60_000L, speed = 0f), 3_000L).stored.isNotEmpty())
        val off = restarted().apply { autoPauseEnabled = false }
        assertTrue(off.onFix(fix(1.0, 3_400_000L, speed = 0f), 3_000L).stored.isNotEmpty())
    }

    @Test
    fun `onPurged re-seeds the processor from what the purge left`() {
        (0 until 5).forEach { pipeline.onFix(fix(10.0 * it, it * 7_000L, speed = 1.4f), 7_000L) }
        val kept = (0 until 3).map { fix(10.0 * it, it * 7_000L, speed = 1.4f).toPoint(0).copy(tripId = 1L) }
        pipeline.onPurged(kept)
        assertEquals(0, pipeline.processor.storedSinceSeed)
        assertTrue(pipeline.processor.currentDistanceMeters < 25.0)
    }

    @Test
    fun `adoptSeeded swaps in a processor seeded elsewhere`() {
        val seeded = TrackPointProcessor().apply { seed(listOf(fix(0.0, 0L).toPoint(3).copy(tripId = 1L))) }
        pipeline.adoptSeeded(seeded)
        assertEquals(3, pipeline.processor.activeSegment)
    }
}
