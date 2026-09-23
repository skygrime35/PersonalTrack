package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertNull(outcome.stored)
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
        val stored = (0 until 10).count { pipeline.onFix(fix(0.3 * it, it * 7_000L, speed = 0.1f), 7_000L).stored != null }
        assertEquals(10, stored)
    }

    @Test
    fun `auto-pause holds fixes back and reports its anchor once, on the pause edge`() {
        val outcomes = (0..20).map { pipeline.onFix(fix(0.0, it * 7_000L, speed = 0.05f), 7_000L) }
        val edges = outcomes.filter { it.pauseAnchorTs != null }
        assertEquals(1, edges.size)
        assertEquals(0L, edges.single().pauseAnchorTs)
        val firstPaused = outcomes.indexOfFirst { it.autoPaused }
        assertTrue(outcomes.drop(firstPaused).all { it.autoPaused && it.stored == null })
    }

    @Test
    fun `with auto-pause off nothing ever pauses`() {
        pipeline.autoPauseEnabled = false
        val outcomes = (0..30).map { pipeline.onFix(fix(0.0, it * 7_000L, speed = 0.05f), 7_000L) }
        assertTrue(outcomes.none { it.autoPaused || it.pauseAnchorTs != null })
        assertTrue(outcomes.all { it.stored != null })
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
            outcome.stored?.let { db += it.point }
            return outcome
        }
        val walk = (0 until 10).map { fix(1.4 * 7 * it, it * 7_000L, speed = 1.4f) }
        walk.forEach { feed(it) }
        // A 60 s hole, then the walker stands still.
        val afterHole = (0 until 25).map { feed(fix(1.4 * 7 * 9, 123_000L + it * 7_000L, speed = 0.05f)) }

        assertEquals(1, afterHole.first().stored!!.segment)
        assertTrue(afterHole.any { it.pauseAnchorTs != null })
        assertEquals(walk.size, db.count { it.segment == 0 })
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
