package com.personaltrack.recording

import com.personaltrack.core.Geo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What a hole in a recorded trace is allowed to mean. Two rules pull against each other here and
 * both are asserted: a run of *rejections* must never fabricate a segment break (that was the bug —
 * gate activity rendered as a tunnel), while a genuine loss of usable fixes must still produce one
 * (otherwise a real tunnel gets a straight line drawn through it and counted as travel).
 *
 * Also covers the outlier-recovery path's own ordering: recovery decides that a relocation is real,
 * it never exempts the fix describing it from the quality gates its neighbours clear.
 */
class TrackPointProcessorSegmentGapsTest {
    private val intervalMillis = 7_000L
    private val processor = TrackPointProcessor()

    // --- Rejections must not fabricate a break -------------------------------------------------

    @Test
    fun `three consecutive rejected fixes no longer fabricate a segment break`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Fixes keep arriving at the nominal cadence; the GNSS gate refuses three of them. Before the
        // fix, none of them advanced lastConsidered, so the fourth fix measured a 28 s gap against a
        // 21 s threshold and started a new segment — a hole on the map, plus the lost distance and
        // moving time a break excludes by design, out of nothing but gate activity.
        for (step in 1..3) {
            assertNull(processor.process(fix(45.0, 5.0, step * 7_000L, satellitesUsed = 3), intervalMillis))
        }
        val resumed = processor.process(fix(45.0, 5.0001, 28_000L), intervalMillis)
        requireNotNull(resumed)
        assertEquals(0, resumed.segment)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), resumed.cumulativeDistanceMeters, 0.001)
        assertEquals(28_000L, resumed.cumulativeMovingTimeMillis)
    }

    @Test
    fun `a rejection run does not fabricate a break whichever gate does the rejecting`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // One per gate that sits past the absolute ceiling: C/N0, the dynamic accuracy cap, and the
        // implausible-jump backstop (~1.6 km in 7 s).
        assertNull(processor.process(fix(45.0, 5.0, 7_000L, meanCn0DbHz = 10f), intervalMillis))
        assertNull(processor.process(fix(45.0, 5.0004, 14_000L, accuracy = 40f), intervalMillis))
        assertNull(processor.process(fix(45.0, 5.02, 21_000L), intervalMillis))
        val resumed = processor.process(fix(45.0, 5.0001, 28_000L), intervalMillis)
        requireNotNull(resumed)
        assertEquals(0, resumed.segment)
    }

    // --- Genuine discontinuities must still break ----------------------------------------------

    @Test
    fun `a real blackout still breaks the segment`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Nothing arrives for 25 s (> 3 * 7 s). Nothing advanced the examined-fix reference either,
        // which is exactly what makes this honest: the check measures fixes arriving.
        val afterGap = processor.process(fix(45.0, 5.0001, 25_000L), intervalMillis)
        requireNotNull(afterGap)
        assertEquals(1, afterGap.segment)
    }

    @Test
    fun `fixes that keep arriving but never clear a gate break the segment after a minute`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Every 3 s for just over a minute, all refused: the arrival-cadence check is blind to this by
        // construction now, so the second criterion — nothing STORED for a minute — has to catch it.
        var ts = 3_000L
        while (ts <= 63_000L) {
            assertNull(processor.process(fix(45.0, 5.0, ts, satellitesUsed = 2), intervalMillis))
            ts += 3_000L
        }
        val resumed = processor.process(fix(45.0, 5.0001, 66_000L), intervalMillis)
        requireNotNull(resumed)
        assertEquals(1, resumed.segment)
        assertEquals(0.0, resumed.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `a run just under the no-accept ceiling stays in the same segment`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        var ts = 3_000L
        while (ts <= 57_000L) {
            assertNull(processor.process(fix(45.0, 5.0, ts, satellitesUsed = 2), intervalMillis))
            ts += 3_000L
        }
        // 60 s exactly: the criterion is strictly greater, so this is still the same segment.
        val resumed = processor.process(fix(45.0, 5.0001, 60_000L), intervalMillis)
        requireNotNull(resumed)
        assertEquals(0, resumed.segment)
    }

    @Test
    fun `fixes above the absolute ceiling do not hide a loss of signal`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // 60 m accuracy is not a position, it is a cell tower: such a fix is indistinguishable from no
        // fix at all, so it is the one rejection that leaves the examined-fix reference frozen and lets
        // the ordinary arrival-cadence check see the blackout for what it is.
        for (step in 1..3) {
            assertNull(processor.process(fix(45.0, 5.0, step * 7_000L, accuracy = 60f), intervalMillis))
        }
        val resumed = processor.process(fix(45.0, 5.0001, 28_000L), intervalMillis)
        requireNotNull(resumed)
        assertEquals(1, resumed.segment)
    }

    // --- Caller-side skips are not rejections either ---------------------------------------------

    @Test
    fun `a run of skipped fixes no longer fabricates a segment break`() {
        // Ultra precision: 1 Hz requested, fixes examined every 3 s here.
        val ultraInterval = 3_000L
        processor.process(fix(45.0, 5.0, 0L), ultraInterval)
        // 20 s of fixes the caller never submitted at all — auto-pause's stationary escape hatch
        // swallowed them, which at a walking pace it did for tens of seconds at a time. They arrived
        // like any others, so they must not read as "fixes stopped arriving": that is the 0.18.1
        // defect one layer up, where no process() call runs to advance anything.
        var ts = 3_000L
        while (ts <= 21_000L) {
            processor.noteSkipped(fix(45.0, 5.0, ts))
            ts += 3_000L
        }
        val stored = processor.process(fix(45.0, 5.0001, 24_000L), ultraInterval)
        requireNotNull(stored)
        assertEquals(0, stored.segment)
        // And the transition keeps its distance and moving time, which a break would have dropped.
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), stored.cumulativeDistanceMeters, 0.001)
        assertEquals(24_000L, stored.cumulativeMovingTimeMillis)
    }

    @Test
    fun `a real auto-pause still breaks the segment through the no-accept criterion`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Auto-pause engages two minutes after its anchor, so by the time anything is stored again the
        // time since the last STORED point necessarily exceeds the no-accept ceiling: reporting every
        // skipped fix can hide a sub-minute stationary window, never a genuine pause.
        var ts = 3_000L
        while (ts <= 120_000L) {
            processor.noteSkipped(fix(45.0, 5.0, ts))
            ts += 3_000L
        }
        val resumed = processor.process(fix(45.0, 5.0001, 123_000L), intervalMillis)
        requireNotNull(resumed)
        assertEquals(1, resumed.segment)
        assertEquals(0.0, resumed.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `a skipped fix above the absolute ceiling does not hide a loss of signal either`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Same exception process() makes for the hard ceiling: a 60 m fix is a cell tower, not a
        // position, so it must not advance the examined-fix reference and mask the blackout.
        for (step in 1..3) processor.noteSkipped(fix(45.0, 5.0, step * 7_000L, accuracy = 60f))
        val resumed = processor.process(fix(45.0, 5.0001, 28_000L), intervalMillis)
        requireNotNull(resumed)
        assertEquals(1, resumed.segment)
    }

    // --- Outlier recovery runs the accuracy cap like everything else ----------------------------

    @Test
    fun `a recovered outlier still has to clear the dynamic accuracy cap`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.02, 7_000L, accuracy = 5f), intervalMillis))
        // The streak reaches two, so the relocation is confirmed — but this fix's own accuracy (40 m)
        // fails the moving cap (35 m), which every one of its neighbours has to clear. Recovery is a
        // statement about the jump being real, not about the fix describing it being good.
        assertNull(processor.process(fix(45.0, 5.020005, 14_000L, accuracy = 40f), intervalMillis))
        // And the filter was not re-seeded on the fix that got rejected: it still sits on the track it
        // was following, so the next fix is judged against the same reference as before.
        val filtered = requireNotNull(processor.filteredPosition)
        assertEquals(0.0, Geo.haversineMeters(45.0, 5.0, filtered.lat, filtered.lon), 1.0)
    }

    @Test
    fun `a recovered outlier within the cap is accepted exactly as before`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.02, 7_000L, accuracy = 5f), intervalMillis))
        val recovered = processor.process(fix(45.0, 5.020005, 14_000L, accuracy = 5f), intervalMillis)
        assertNotNull(recovered)
    }

    private fun fix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracy: Float? = null,
        speedMps: Float? = null,
        bearingDeg: Float? = null,
        satellitesUsed: Int? = null,
        meanCn0DbHz: Float? = null,
    ) = TrackPointProcessor.RawFix(
        lat = lat,
        lon = lon,
        ts = ts,
        accuracyMeters = accuracy,
        speedMps = speedMps,
        bearingDeg = bearingDeg,
        satellitesUsed = satellitesUsed,
        meanCn0DbHz = meanCn0DbHz,
    )
}
