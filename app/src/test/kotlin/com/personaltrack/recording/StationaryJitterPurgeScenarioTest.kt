package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reproduces the real E2E data-loss bug (movement A -> long stationary candidate window that never
 * quite pauses -> movement B, landing in a NEW segment because the stationary window froze
 * [TrackPointProcessor.lastConsideredTs] -> a second long stationary window that DOES trigger
 * auto-pause) by orchestrating the same three pure engines [RecordingService.handleFix] and
 * [RecordingService.cleanUpStationaryJitter] wire together, using a plain in-memory list standing in
 * for the trip's DB rows (Room itself is not under test here).
 *
 * The scenario deliberately starves [AutoPauseDetector]'s Doppler-median window of any fresh non-null
 * sample throughout movement B (a plausible real-world case: a chip that under-reports Doppler on some
 * fixes) while the window still carries near-zero samples from the immediately preceding stationary
 * dwell. That freezes [AutoPauseDetector.anchorTimestampMillis] at movement A's last point for the
 * ENTIRE duration of movement B, even though [TrackPointProcessor] independently accepts and stores
 * every one of movement B's fixes as real, physically-plausible, forward movement in a brand new
 * segment. When the second stationary window finally confirms a pause, a purge keyed only off the
 * detector's own (stale) anchor deletes everything after it — the entirety of movement B, real data
 * along with it.
 */
class StationaryJitterPurgeScenarioTest {
    private val intervalMillis = 7_000L
    private val metersPerLonDegree = 78_710.0 // matches AutoPauseDetectorTest's own approximation at lat 45

    private fun lonOffsetMeters(meters: Double) = meters / metersPerLonDegree

    private fun point(
        offsetMeters: Double,
        ts: Long,
        segment: Int,
    ) = TrackPointEntity(tripId = 1L, ts = ts, lat = 45.0, lon = 5.0 + lonOffsetMeters(offsetMeters), segment = segment)

    /**
     * Mirrors RecordingService.handleFix + cleanUpStationaryJitter's call sequence exactly, against a
     * plain mutable list instead of Room. [useFix] toggles between today's (pre-fix) orchestration and
     * the fixed one, so the very same fixture proves both the failure and the repair.
     */
    private fun runScenario(useFix: Boolean): List<TrackPointEntity> {
        val processor = TrackPointProcessor()
        val autoPause = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)
        val db = mutableListOf<TrackPointEntity>()
        var wasAutoPaused = false
        // Segment currently "in trust mode": once a segment starts via a genuine break, every real
        // store within it keeps resyncing the detector's anchor, not just the first one -- otherwise a
        // detector heuristic that fails to reconfirm resume fix-by-fix (this fixture's Doppler-veto
        // case) leaves later same-segment points just as exposed as if the anchor were never forced at
        // all. Segment 0 (never "entered via a break") is deliberately excluded, so ordinary
        // same-segment indoor-jitter cleanup is untouched by this.
        var segmentNeedingAnchorSync = -1

        fun handleFix(
            offsetMeters: Double,
            ts: Long,
            accuracy: Float?,
            speedMps: Float?,
        ) {
            val lat = 45.0
            val lon = 5.0 + lonOffsetMeters(offsetMeters)
            val rawFix = TrackPointProcessor.RawFix(lat, lon, ts, accuracy, speedMps = speedMps)
            val paused = autoPause.onFix(lat, lon, ts, accuracy, speedMps)
            val justPaused = paused && !wasAutoPaused
            wasAutoPaused = paused

            if (justPaused) {
                val anchorTs = autoPause.anchorTimestampMillis
                val safeAfterTs = if (useFix) StationaryPurgeAnchor.computeSafeAfterTs(db, anchorTs) else anchorTs
                db.removeAll { it.ts > safeAfterTs }
                processor.seed(db)
            }
            // Both skip branches report the fix as examined-but-not-stored, exactly as handleFix does,
            // so a skip run cannot fabricate a segment break out of its own duration (noteSkipped).
            if (paused) {
                processor.noteSkipped(rawFix)
                return
            }
            if (autoPause.isWithinStationaryEscapeHatch(lat, lon, accuracy, speedMps)) {
                processor.noteSkipped(rawFix)
                return
            }

            val activeSegmentBeforeFix = processor.activeSegment
            val processed = processor.process(rawFix, intervalMillis) ?: return
            if (useFix) {
                if (processed.segment != activeSegmentBeforeFix) segmentNeedingAnchorSync = processed.segment
                if (processed.segment == segmentNeedingAnchorSync) autoPause.forceAnchor(lat, lon, ts)
            }
            db.add(point(offsetMeters, ts, processed.segment))
        }

        // --- Movement A: 6 fixes, ~817m, real sustained movement (segment 0). ---
        var offset = 0.0
        var ts = 0L
        handleFix(offset, ts, accuracy = 10f, speedMps = 20f)
        repeat(5) {
            offset += 163.4
            ts += intervalMillis
            handleFix(offset, ts, accuracy = 10f, speedMps = 20f)
        }
        val movementAEndTs = ts // 35_000
        val movementAEndOffset = offset // ~817.0

        // --- Stationary candidate window #1: ~1 minute of replayed fixes, under pauseAfterMillis, so it
        // never actually confirms a pause -- but it does starve the Doppler window down to near-zero,
        // and it freezes TrackPointProcessor.lastConsideredTs (every replay is swallowed by the escape
        // hatch before ever reaching processor.process()). ---
        repeat(8) {
            ts += intervalMillis
            handleFix(movementAEndOffset, ts, accuracy = 10f, speedMps = 0.05f)
        }
        check(ts - movementAEndTs < 120_000) { "fixture bug: period 1 must not itself cross pauseAfterMillis" }

        // --- Movement B: 4 fixes, ~330m, real sustained movement -- but landing in a NEW segment (the
        // frozen lastConsideredTs above makes the first fix's gap look like a real GPS/pause gap), and
        // reporting no speed at all, so the Doppler window never gets a fresh sample to flush the
        // near-zero readings still sitting in it from period 1. ---
        offset = movementAEndOffset + 1_200.0 // big jump away from the stale anchor
        ts += intervalMillis
        handleFix(offset, ts, accuracy = 10f, speedMps = null)
        repeat(3) {
            offset += 110.0
            ts += intervalMillis
            handleFix(offset, ts, accuracy = 10f, speedMps = null)
        }
        val movementBEndTs = ts

        // --- Stationary window #2: replay movement B's last position until auto-pause actually
        // confirms (bounded loop so a fixture regression fails loudly instead of looping forever). ---
        var iterations = 0
        while (!wasAutoPaused && iterations < 50) {
            ts += intervalMillis
            handleFix(offset, ts, accuracy = 10f, speedMps = null)
            iterations++
        }
        check(wasAutoPaused) { "fixture bug: auto-pause never confirmed within the iteration budget" }
        check(movementBEndTs > movementAEndTs)

        return db.sortedBy { it.ts }
    }

    @Test
    fun `without the fix, the stale auto-pause anchor lets the purge delete all of movement B`() {
        val points = runScenario(useFix = false)
        // Reproduces the real bug: only movement A's segment survives.
        assertTrue("expected movement B (segment 1) to have been wiped by the stale-anchor purge", points.none { it.segment == 1 })
    }

    @Test
    fun `with the fix, movement B survives the same stale-anchor scenario`() {
        val points = runScenario(useFix = true)
        val segment1Points = points.filter { it.segment == 1 }
        assertTrue("expected movement B's real points to survive the purge", segment1Points.isNotEmpty())
        // All 4 of movement B's fixes were real, physically-plausible, forward movement: none of them
        // must be sacrificed to the purge, not just "at least one".
        assertEquals(4, segment1Points.size)
        // Segment 0 (movement A) must still be intact too -- the fix must not overcorrect into never
        // purging anything.
        assertTrue(points.any { it.segment == 0 })
    }
}
