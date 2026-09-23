package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrackPointProcessorTest {
    private val intervalMillis = 7_000L
    private val processor = TrackPointProcessor()

    // --- Basic accept/segment/distance behaviour, unaffected by the new gates when accuracy is unknown ---

    @Test
    fun `first fix within warmup accuracy is accepted with segment zero and no distance`() {
        val processed = processor.process(fix(45.0, 5.0, 0L, accuracy = 20f), intervalMillis)
        requireNotNull(processed)
        assertEquals(0, processed.segment)
        assertEquals(0.0, processed.cumulativeDistanceMeters, 0.0)
        assertEquals(0L, processed.cumulativeMovingTimeMillis)
    }

    @Test
    fun `first fix with no accuracy reading is accepted regardless of warmup`() {
        assertNotNull(processor.process(fix(45.0, 5.0, 0L), intervalMillis))
    }

    @Test
    fun `fix accuracy above the hard ceiling is always rejected`() {
        assertNull(processor.process(fix(45.0, 5.0, 0L, accuracy = 51f), intervalMillis))
    }

    @Test
    fun `consecutive fixes within interval accumulate distance and moving time in the same segment`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        val second = processor.process(fix(45.0, 5.0001, 7_000L), intervalMillis)
        requireNotNull(second)
        val expectedDistance = Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001)
        assertEquals(0, second.segment)
        assertEquals(expectedDistance, second.cumulativeDistanceMeters, 0.001)
        assertEquals(7_000L, second.cumulativeMovingTimeMillis)
    }

    @Test
    fun `a gap over 3x the interval increments the segment and does not count as moving time or gap distance`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // 25s gap > 3 * 7s: new segment, no moving-time credit and no distance credit for the gap itself.
        val afterGap = processor.process(fix(45.0, 5.0001, 25_000L), intervalMillis)
        requireNotNull(afterGap)
        assertEquals(1, afterGap.segment)
        assertEquals(0L, afterGap.cumulativeMovingTimeMillis)
        assertEquals(0.0, afterGap.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `segment break does not add the gap distance, but tracking resumes normally afterwards`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // A long pause between fixes (e.g. a resumed trip's old-session-to-new-session gap) but only a
        // small, physically plausible displacement — a large one would instead trip the implausible-jump
        // rejection tested separately above, which is not what this case is about. ~11min gap (> 3*7s)
        // triggers a new segment; the ~7.9m displacement itself must not be counted as distance.
        val afterGap = processor.process(fix(45.0, 5.0001, 660_000L), intervalMillis)
        requireNotNull(afterGap)
        assertEquals(1, afterGap.segment)
        assertEquals(0.0, afterGap.cumulativeDistanceMeters, 0.001)

        // Next fix, still within the same (new) segment: distance accrues normally from the new anchor,
        // i.e. (45.0, 5.0001) — the afterGap fix above, not the original (45.0, 5.0) point.
        val next = processor.process(fix(45.0002, 5.0002, 667_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(1, next.segment)
        assertEquals(Geo.haversineMeters(45.0, 5.0001, 45.0002, 5.0002), next.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `seed restores segment, distance and moving time from persisted points, excluding the inter-segment gap`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 7_000L, lat = 45.0, lon = 5.0001, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 40_000L, lat = 45.0, lon = 5.0002, segment = 1),
            )
        processor.seed(points)
        val next = processor.process(fix(45.0, 5.0003, 47_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(1, next.segment)
        // Seeded distance only sums the same-segment pair (points 0->1); the segment-1 boundary (points
        // 1->2) is excluded — same segment-scoped semantics as TripFinalizer.finalize and the live
        // process() path, so a resumed trip's old-session-to-new-session gap is never double-counted.
        val seededDistance = Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001)
        assertEquals(seededDistance + Geo.haversineMeters(45.0, 5.0002, 45.0, 5.0003), next.cumulativeDistanceMeters, 0.001)
        // Seeded moving time (7s, same-segment pair) + the 7s delta to the new fix (still segment 1).
        assertEquals(14_000L, next.cumulativeMovingTimeMillis)
    }

    @Test
    fun `seed does not count inter-segment gap distance`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 7_000L, lat = 45.0001, lon = 5.0001, segment = 0),
                // Large jump into a new segment — e.g. a trip resumed after sitting COMPLETED for a
                // while: this jump itself must never be counted as re-seeded distance.
                TrackPointEntity(tripId = 1L, ts = 400_000L, lat = 46.0, lon = 6.0, segment = 1),
                TrackPointEntity(tripId = 1L, ts = 407_000L, lat = 46.0001, lon = 6.0001, segment = 1),
            )
        processor.seed(points)
        val expected =
            Geo.haversineMeters(45.0, 5.0, 45.0001, 5.0001) + Geo.haversineMeters(46.0, 6.0, 46.0001, 6.0001)
        assertEquals(expected, processor.currentDistanceMeters, 0.001)
    }

    @Test
    fun `seed excludes a teleported intra-segment pair, healthy pairs around it still count`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                // ~1000 km away in 10 s: implied speed is absurdly above the plausibility cap — e.g. a
                // service restart re-seeding from a persisted point corrupted before the gate existed.
                // Must contribute zero distance, not the raw haversine.
                TrackPointEntity(tripId = 1L, ts = 10_000L, lat = 45.0, lon = 16.0, segment = 0),
                // Healthy pair right after the corrupted one: still counts normally.
                TrackPointEntity(tripId = 1L, ts = 20_000L, lat = 45.0001, lon = 16.0001, segment = 0),
            )
        processor.seed(points)
        val expected = Geo.haversineMeters(45.0, 16.0, 45.0001, 16.0001)
        assertEquals(expected, processor.currentDistanceMeters, 0.001)
    }

    @Test
    fun `seed recovers a decimated same-segment pair a few hundred metres apart instead of zeroing it`() {
        // Same real E2E fixture as TripFinalizerTest's equivalent case, exercised through seed() this
        // time -- the path RecordingService actually uses to resync the LIVE running total after a
        // service restart or a stationary-jitter purge, so this bug hit the on-screen counter too, not
        // just the value persisted at Stop.
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.100, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 6_000L, lat = 45.102, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 12_000L, lat = 45.105, lon = 5.0, segment = 0),
                // Segment break (zone A -> zone B): its own gap distance is correctly excluded either way.
                TrackPointEntity(tripId = 1L, ts = 93_000L, lat = 45.112, lon = 5.0, segment = 1),
                // ~220.9m from the point above but only 3s later: an intermediate raw fix was dropped in
                // between (provider throttling / the min-displacement gate), stretching distance without
                // stretching ts. ~73.6 m/s, just over the 70 m/s cap -- must still count, not be zeroed.
                TrackPointEntity(tripId = 1L, ts = 96_000L, lat = 45.1139846, lon = 5.0, segment = 1),
            )
        processor.seed(points)
        val zoneAIntra = Geo.pathLengthMeters(points.take(3).map { it.lat to it.lon })
        val zoneBIntra = Geo.haversineMeters(45.112, 5.0, 45.1139846, 5.0)
        assertEquals(zoneAIntra + zoneBIntra, processor.currentDistanceMeters, 0.001)
    }

    @Test
    fun `seeding with existing points skips the warmup gate entirely`() {
        val points = listOf(TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0))
        processor.seed(points)
        // ~31.4m would fail the 25m warmup gate if it wrongly applied; with a seeded reference point the
        // moving-cap (35m) applies instead, comfortably passing. Also clears the min-store-displacement
        // gate (max(6, 0.7*30)=21m) with margin, so the fix actually reaches that decision.
        val next = processor.process(fix(45.0, 5.0004, 7_000L, accuracy = 30f), intervalMillis)
        assertNotNull(next)
    }

    // --- Warm-up gate --------------------------------------------------------------------------------

    @Test
    fun `first fix over the warmup accuracy cap is rejected while still within the warmup window`() {
        assertNull(processor.process(fix(45.0, 5.0, 0L, accuracy = 30f), intervalMillis))
    }

    @Test
    fun `warmup accepts the first fix at or under its accuracy cap`() {
        assertNotNull(processor.process(fix(45.0, 5.0, 0L, accuracy = 25f), intervalMillis))
    }

    @Test
    fun `warmup keeps rejecting poor fixes until the bounded window elapses, then falls back to the hard ceiling`() {
        assertNull(processor.process(fix(45.0, 5.0, 0L, accuracy = 40f), intervalMillis))
        assertNull(processor.process(fix(45.0, 5.0, 10_000L, accuracy = 40f), intervalMillis))
        // Still (just) within the 30s window: still rejected.
        assertNull(processor.process(fix(45.0, 5.0, 29_999L, accuracy = 40f), intervalMillis))
        // Past the 30s window measured from the very first fix seen (t=0): accept up to the hard ceiling.
        val accepted = processor.process(fix(45.0, 5.0, 30_000L, accuracy = 40f), intervalMillis)
        requireNotNull(accepted)
        assertEquals(0, accepted.segment)
    }

    @Test
    fun `warmup window is anchored on the first fix ever seen, not the latest rejected one`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 40f), intervalMillis) // anchors the window at t=0
        // At t=31_000 the window (from t=0) has elapsed even though this is only the 2nd fix seen; a
        // window that wrongly restarted on every rejected fix would still be rejecting here.
        assertNotNull(processor.process(fix(45.0, 5.0, 31_000L, accuracy = 40f), intervalMillis))
    }

    // --- Dynamic accuracy cap (moving vs stationary) --------------------------------------------------

    @Test
    fun `moving fix is accepted up to the moving accuracy cap, falling back to implied position speed`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // ~33m over 7s => ~4.7 m/s, above the stationary threshold => moving cap (35m) applies. Also
        // clears the min-store-displacement gate (max(6, 0.7*35)=24.5m) with margin.
        assertNotNull(processor.process(fix(45.0, 5.00042, 7_000L, accuracy = 35f), intervalMillis))
    }

    @Test
    fun `moving fix beyond the moving accuracy cap is rejected even though under the hard ceiling`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.0001, 7_000L, accuracy = 40f), intervalMillis))
    }

    @Test
    fun `near-stationary fix beyond the stationary accuracy cap is rejected even though under the moving cap`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Same spot: implied speed is 0 => stationary cap (20m) applies, 25m fails it.
        assertNull(processor.process(fix(45.0, 5.0, 7_000L, accuracy = 25f), intervalMillis))
    }

    @Test
    fun `near-stationary fix within the stationary accuracy cap is accepted`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // ~19.7m clears the min-store-displacement gate (max(6, 0.7*20)=14m) with margin. Position alone
        // would imply ~2.8 m/s (moving cap), but an explicit near-zero device speed forces the stricter
        // stationary cap (20m), which this fix's accuracy (20m) still clears.
        assertNotNull(processor.process(fix(45.0, 5.00025, 7_000L, accuracy = 20f, speedMps = 0.1f), intervalMillis))
    }

    @Test
    fun `device-reported speed takes priority over noisy implied position speed for the accuracy tier`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // ~23.6m clears the min-store-displacement gate (max(6, 0.7*25)=17.5m), so this fix actually
        // reaches the cap decision. Position implies ~3.4 m/s (would pick the lenient moving cap), but
        // the GPS chip's own Doppler-derived reading says the device is not moving: trust it and apply
        // the stricter stationary cap (20m), which 25m fails.
        val rejected =
            processor.process(
                fix(45.0, 5.0003, 7_000L, accuracy = 25f, speedMps = 0f),
                intervalMillis,
            )
        assertNull(rejected)
    }

    // --- Implausible-jump rejection & recovery ---------------------------------------------------------

    @Test
    fun `a single fix implying a physically impossible speed is rejected`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // ~1.6km in 7s, over 200 m/s: rejected outright.
        assertNull(processor.process(fix(45.0, 5.02, 7_000L), intervalMillis))
    }

    @Test
    fun `rejected jump does not move the reference point or fabricate a segment`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        processor.process(fix(45.0, 5.02, 7_000L), intervalMillis) // rejected outlier
        // Computed against the ORIGINAL point (45.0, 5.0), not the rejected one; well within the
        // 3x-interval segment threshold from t=0.
        val next = processor.process(fix(45.0, 5.0001, 14_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(0, next.segment)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), next.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `a lone spike that snaps back near the original track is rejected and never counted`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.02, 7_000L), intervalMillis)) // spike out
        // ~7.9m clears the min-store-displacement gate (6m, no accuracy given).
        val back = processor.process(fix(45.0, 5.0001, 14_000L), intervalMillis)
        requireNotNull(back)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), back.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `two consecutive mutually consistent implausible fixes recover instead of rejecting forever`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.02, 7_000L), intervalMillis)) // 1st outlier candidate
        // Tiny drift from the previous rejected fix (plausible speed relative to it): the streak
        // reaches 2 and this fix recovers, accepted against the still-frozen original point.
        val recovered = processor.process(fix(45.0, 5.020005, 14_000L), intervalMillis)
        requireNotNull(recovered)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.020005), recovered.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `recovery resumes normal tracking from the recovered point afterwards`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        processor.process(fix(45.0, 5.02, 7_000L), intervalMillis)
        val recovered = processor.process(fix(45.0, 5.020005, 14_000L), intervalMillis)
        requireNotNull(recovered)
        // Ordinary step from the now-current point (~7.9m, clears the 6m min-store-displacement floor):
        // tracked normally, no further rejection.
        val after = processor.process(fix(45.0, 5.020105, 21_000L), intervalMillis)
        requireNotNull(after)
        assertEquals(
            recovered.cumulativeDistanceMeters + Geo.haversineMeters(45.0, 5.020005, 45.0, 5.020105),
            after.cumulativeDistanceMeters,
            0.001,
        )
    }

    @Test
    fun `two mutually inconsistent implausible fixes do not chain into a false recovery`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.02, 7_000L), intervalMillis)) // outlier A
        // Outlier B is itself implausibly far from outlier A: streak resets to 1, still rejected.
        assertNull(processor.process(fix(45.0, 5.05, 14_000L), intervalMillis))
    }

    // --- Anchored minimum-displacement gate --------------------------------------------------------

    @Test
    fun `a fix that barely moves is not stored and does not shift the anchor`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // ~3.9m, no accuracy => threshold is the flat 6m floor: below it, gated.
        assertNull(processor.process(fix(45.0, 5.00005, 7_000L), intervalMillis))
        // The anchor is still the ORIGINAL point (45.0, 5.0), not the ignored fix: distance is computed
        // from there, proving the ignored fix never became the reference.
        val next = processor.process(fix(45.0, 5.0001, 14_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), next.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `repeated below-threshold fixes never accumulate distance even though genuinely different positions`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Five fixes, each a few meters from the anchor but in different directions (realistic GPS
        // jitter, not a simple back-and-forth) — every one of them stays under the 6m floor.
        assertNull(processor.process(fix(45.0, 5.00004, 7_000L), intervalMillis))
        assertNull(processor.process(fix(45.0, 4.99997, 14_000L), intervalMillis))
        assertNull(processor.process(fix(45.00003, 5.0, 21_000L), intervalMillis))
        assertNull(processor.process(fix(44.99996, 5.00002, 28_000L), intervalMillis))
        assertNull(processor.process(fix(45.00002, 4.99998, 35_000L), intervalMillis))
        // None of them ever moved the anchor or accrued distance: the fix-to-fix random walk the gate
        // exists to prevent (reproduces the stationary-drift bug scenario directly).
        assertEquals(0.0, processor.currentDistanceMeters, 0.0)
    }

    @Test
    fun `a below-threshold gap does not fabricate a segment break when movement resumes`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Three below-threshold fixes, one per interval tick: each is gated (anchor unchanged), but each
        // still updates lastConsideredTs, so gapSinceLastConsidered never exceeds a single interval.
        assertNull(processor.process(fix(45.0, 5.00004, 7_000L), intervalMillis))
        assertNull(processor.process(fix(45.0, 5.00004, 14_000L), intervalMillis))
        assertNull(processor.process(fix(45.0, 5.00004, 21_000L), intervalMillis))
        // This fix clears the displacement gate (~7.9m > 6m). Its gap from the ANCHOR (28_000 - 0 =
        // 28_000ms) would exceed 3 * 7_000 = 21_000ms and wrongly fabricate a segment break if gapMillis
        // were used for isNewSegment; its gap from lastConsideredTs (28_000 - 21_000 = 7_000ms) does not.
        val resumed = processor.process(fix(45.0, 5.0001, 28_000L), intervalMillis)
        requireNotNull(resumed)
        assertEquals(0, resumed.segment)
    }

    // --- Ultra-precision mode (PrecisionMode) --------------------------------------------------------
    // Warm-up (25m/30s) and the implausible-jump speed limit (70 m/s) are mode-independent by design;
    // only the hard ceiling and the moving/stationary dynamic caps change with PrecisionMode.

    @Test
    fun `ultra mode applies its own, tighter hard ceiling instead of the standard one`() {
        val ultra = TrackPointProcessor(TrackPointProcessor.PrecisionMode.ULTRA)
        ultra.process(fix(45.0, 5.0, 0L, accuracy = 25f), intervalMillis)
        // 32m clears the standard hard ceiling (50m) but not ultra's (30m).
        assertNull(ultra.process(fix(45.0, 5.0001, 7_000L, accuracy = 32f), intervalMillis))
    }

    @Test
    fun `ultra mode applies its own moving accuracy cap`() {
        val ultra = TrackPointProcessor(TrackPointProcessor.PrecisionMode.ULTRA)
        ultra.process(fix(45.0, 5.0, 0L), intervalMillis)
        // ~23.6m clears the min-store-displacement gate (max(6, 0.7*25)=17.5m); 25m accuracy is exactly
        // the ultra moving cap, accepted.
        assertNotNull(ultra.process(fix(45.0, 5.0003, 7_000L, accuracy = 25f), intervalMillis))
    }

    @Test
    fun `ultra mode rejects a moving fix beyond its moving cap even though under its own hard ceiling`() {
        val ultra = TrackPointProcessor(TrackPointProcessor.PrecisionMode.ULTRA)
        ultra.process(fix(45.0, 5.0, 0L), intervalMillis)
        // 30m clears ultra's hard ceiling (30m, boundary) but fails its moving cap (25m).
        assertNull(ultra.process(fix(45.0, 5.0001, 7_000L, accuracy = 30f), intervalMillis))
    }

    @Test
    fun `ultra mode applies its own, tighter stationary accuracy cap`() {
        val ultra = TrackPointProcessor(TrackPointProcessor.PrecisionMode.ULTRA)
        ultra.process(fix(45.0, 5.0, 0L), intervalMillis)
        // ~15.7m clears the min-store-displacement gate (max(6, 0.7*15)=10.5m). An explicit near-zero
        // device speed forces the stationary cap: 15m accepted, 20m would be rejected even though it
        // would pass standard's 20m cap.
        assertNotNull(ultra.process(fix(45.0, 5.0002, 7_000L, accuracy = 15f, speedMps = 0.1f), intervalMillis))
    }

    @Test
    fun `ultra mode rejects a near-stationary fix beyond its stationary cap`() {
        val ultra = TrackPointProcessor(TrackPointProcessor.PrecisionMode.ULTRA)
        ultra.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNull(ultra.process(fix(45.0, 5.0, 7_000L, accuracy = 20f), intervalMillis))
    }

    @Test
    fun `switching to ultra mid-session tightens caps without resetting lastPoint or the segment`() {
        val first = processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        requireNotNull(first)
        // ~31.4m clears the min-store-displacement gate (max(6, 0.7*35)=24.5m) and the standard moving cap.
        val second = processor.process(fix(45.0, 5.0004, 7_000L, accuracy = 35f), intervalMillis)
        requireNotNull(second)

        processor.precisionMode = TrackPointProcessor.PrecisionMode.ULTRA
        // Same 30m accuracy that standard's moving cap (35m) would accept fails ultra's (25m) — rejected
        // at the accuracy-cap check, before this fix ever reaches the displacement gate.
        assertNull(processor.process(fix(45.0, 5.0005, 14_000L, accuracy = 30f), intervalMillis))

        // The reference point is still `second` (the rejection above didn't move it or touch the
        // segment): a plain fix with no accuracy reading tracks normally from there.
        val afterSwitch = processor.process(fix(45.0, 5.0006, 21_000L), intervalMillis)
        requireNotNull(afterSwitch)
        assertEquals(0, afterSwitch.segment)
        assertEquals(
            second.cumulativeDistanceMeters + Geo.haversineMeters(45.0, 5.0004, 45.0, 5.0006),
            afterSwitch.cumulativeDistanceMeters,
            0.001,
        )
    }

    @Test
    fun `switching back to standard relaxes the caps again without resetting state`() {
        val ultra = TrackPointProcessor(TrackPointProcessor.PrecisionMode.ULTRA)
        val first = ultra.process(fix(45.0, 5.0, 0L), intervalMillis)
        requireNotNull(first)
        // ~31.4m clears the min-store-displacement gate (max(6, 0.7*30)=21m) but fails ultra's moving cap (25m).
        assertNull(ultra.process(fix(45.0, 5.0004, 7_000L, accuracy = 30f), intervalMillis))

        ultra.precisionMode = TrackPointProcessor.PrecisionMode.STANDARD
        // Same fix now clears standard's moving cap (35m); still measured from the original `first`.
        val accepted = ultra.process(fix(45.0, 5.0004, 7_000L, accuracy = 30f), intervalMillis)
        requireNotNull(accepted)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0004), accepted.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `warmup gate is unaffected by precision mode`() {
        val ultra = TrackPointProcessor(TrackPointProcessor.PrecisionMode.ULTRA)
        // 28m clears ultra's hard ceiling (30m) but fails the mode-independent warmup cap (25m).
        assertNull(ultra.process(fix(45.0, 5.0, 0L, accuracy = 28f), intervalMillis))
    }

    // --- Forced segment break (RecordingControllerImpl.resumeInternal via seed's forceSegmentBreakOnNextFix) ---

    @Test
    fun `forced segment break applies on next accepted fix and skips gap distance`() {
        val points = listOf(TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0))
        processor.seed(points, forceSegmentBreakOnNextFix = true)

        // Ordinary same-segment gap by the time-based check alone (7s, well under 3*7s): the forced
        // flag is the only thing making this a new segment.
        val afterResume = processor.process(fix(45.0001, 5.0001, 7_000L), intervalMillis)
        requireNotNull(afterResume)
        assertEquals(1, afterResume.segment)
        assertEquals(0.0, afterResume.cumulativeDistanceMeters, 0.001)
        assertEquals(0L, afterResume.cumulativeMovingTimeMillis)

        // Flag consumed: the next fix resumes normal same-segment accumulation from the new anchor.
        val next = processor.process(fix(45.0002, 5.0002, 14_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(1, next.segment)
        assertEquals(Geo.haversineMeters(45.0001, 5.0001, 45.0002, 5.0002), next.cumulativeDistanceMeters, 0.001)
        assertEquals(7_000L, next.cumulativeMovingTimeMillis)
    }

    @Test
    fun `forced break survives a rejected near-duplicate fix first`() {
        val points = listOf(TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0))
        processor.seed(points, forceSegmentBreakOnNextFix = true)

        // Provider-replayed fix, virtually identical to the seeded anchor (~0.08m, far under the 6m
        // floor): rejected by the anchored minimum-displacement gate before ever reaching the
        // segment-break decision, so it must not consume the forced-break flag. It still advances
        // lastConsideredTs though (see the class doc) — exactly the masking this flag exists to survive.
        assertNull(processor.process(fix(45.0, 5.000001, 5_000L), intervalMillis))

        // The next, genuinely-moved fix still carries the forced break, even though its own gap since
        // lastConsideredTs (2s) is far under the ordinary 3x-interval threshold on its own.
        val afterResume = processor.process(fix(45.0001, 5.0001, 7_000L), intervalMillis)
        requireNotNull(afterResume)
        assertEquals(1, afterResume.segment)
        assertEquals(0.0, afterResume.cumulativeDistanceMeters, 0.001)
    }

    // --- currentTopSpeedMps -----------------------------------------------------------------------

    @Test
    fun `currentTopSpeedMps tracks the max device-reported speed among accepted fixes`() {
        processor.process(fix(45.0, 5.0, 0L, speedMps = 3f), intervalMillis)
        assertEquals(3.0, processor.currentTopSpeedMps, 0.0001)

        processor.process(fix(45.0, 5.0001, 7_000L, speedMps = 12.5f), intervalMillis)
        assertEquals(12.5, processor.currentTopSpeedMps, 0.0001)

        // A slower accepted fix afterwards must not lower the running max.
        processor.process(fix(45.0, 5.0002, 14_000L, speedMps = 5f), intervalMillis)
        assertEquals(12.5, processor.currentTopSpeedMps, 0.0001)
    }

    @Test
    fun `currentTopSpeedMps ignores a fix with no reported speed`() {
        processor.process(fix(45.0, 5.0, 0L, speedMps = 8f), intervalMillis)
        // No speedMps at all: must not reset the running max to some implicit zero/null.
        processor.process(fix(45.0, 5.0001, 7_000L), intervalMillis)
        assertEquals(8.0, processor.currentTopSpeedMps, 0.0001)
    }

    @Test
    fun `currentTopSpeedMps ignores a rejected fix`() {
        processor.process(fix(45.0, 5.0, 0L, speedMps = 3f), intervalMillis)
        // Implausible jump: rejected outright, its speedMps must not count.
        assertNull(processor.process(fix(45.0, 5.02, 7_000L, speedMps = 50f), intervalMillis))
        assertEquals(3.0, processor.currentTopSpeedMps, 0.0001)
    }

    @Test
    fun `seed initializes currentTopSpeedMps from the max non-null speedMps among persisted points`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0, speedMps = 4f),
                TrackPointEntity(tripId = 1L, ts = 7_000L, lat = 45.0001, lon = 5.0001, segment = 0, speedMps = null),
                TrackPointEntity(tripId = 1L, ts = 14_000L, lat = 45.0002, lon = 5.0002, segment = 0, speedMps = 9f),
            )
        processor.seed(points)
        assertEquals(9.0, processor.currentTopSpeedMps, 0.0001)
    }

    @Test
    fun `seed with no non-null speedMps among persisted points defaults currentTopSpeedMps to zero`() {
        val points = listOf(TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0))
        processor.seed(points)
        assertEquals(0.0, processor.currentTopSpeedMps, 0.0)
    }

    private fun fix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracy: Float? = null,
        speedMps: Float? = null,
    ) = TrackPointProcessor.RawFix(lat = lat, lon = lon, ts = ts, accuracyMeters = accuracy, speedMps = speedMps)
}
