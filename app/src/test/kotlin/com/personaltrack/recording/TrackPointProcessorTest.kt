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
    fun `a gap over 3x the interval increments the segment and does not count as moving time`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // 25s gap > 3 * 7s: new segment, no moving-time credit for the gap itself.
        val afterGap = processor.process(fix(45.0, 5.0001, 25_000L), intervalMillis)
        requireNotNull(afterGap)
        assertEquals(1, afterGap.segment)
        assertEquals(0L, afterGap.cumulativeMovingTimeMillis)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), afterGap.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `seed restores segment, distance and moving time from persisted points`() {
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
        val seededDistance = Geo.pathLengthMeters(points.map { it.lat to it.lon })
        assertEquals(seededDistance + Geo.haversineMeters(45.0, 5.0002, 45.0, 5.0003), next.cumulativeDistanceMeters, 0.001)
        // Seeded moving time (7s, same-segment pair) + the 7s delta to the new fix (still segment 1).
        assertEquals(14_000L, next.cumulativeMovingTimeMillis)
    }

    @Test
    fun `seeding with existing points skips the warmup gate entirely`() {
        val points = listOf(TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0))
        processor.seed(points)
        // 30m would fail the 25m warmup gate if it wrongly applied; with a seeded reference point the
        // moving-cap (35m) applies instead, comfortably passing.
        val next = processor.process(fix(45.0, 5.00005, 7_000L, accuracy = 30f), intervalMillis)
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
        // ~7.9m over 7s => ~1.1 m/s, above the stationary threshold => moving cap (35m) applies.
        assertNotNull(processor.process(fix(45.0, 5.0001, 7_000L, accuracy = 35f), intervalMillis))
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
        assertNotNull(processor.process(fix(45.0, 5.0, 7_000L, accuracy = 20f), intervalMillis))
    }

    @Test
    fun `device-reported speed takes priority over noisy implied position speed for the accuracy tier`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Position implies ~1.1 m/s (would pick the lenient moving cap), but the GPS chip's own
        // Doppler-derived reading says the device is not moving: trust it and apply the stricter
        // stationary cap (20m), which 25m fails.
        val rejected =
            processor.process(
                fix(45.0, 5.0001, 7_000L, accuracy = 25f, speedMps = 0f),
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
        val back = processor.process(fix(45.0, 5.00005, 14_000L), intervalMillis)
        requireNotNull(back)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.00005), back.cumulativeDistanceMeters, 0.001)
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
        // Small, ordinary step from the now-current point: tracked normally, no further rejection.
        val after = processor.process(fix(45.0, 5.020015, 21_000L), intervalMillis)
        requireNotNull(after)
        assertEquals(
            recovered.cumulativeDistanceMeters + Geo.haversineMeters(45.0, 5.020005, 45.0, 5.020015),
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
        // 25m: exactly the ultra moving cap, accepted.
        assertNotNull(ultra.process(fix(45.0, 5.0001, 7_000L, accuracy = 25f), intervalMillis))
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
        // Same spot (stationary): 15m accepted, 20m rejected even though it would pass standard's 20m cap.
        assertNotNull(ultra.process(fix(45.0, 5.0, 7_000L, accuracy = 15f), intervalMillis))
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
        val second = processor.process(fix(45.0, 5.0001, 7_000L, accuracy = 35f), intervalMillis) // standard moving cap
        requireNotNull(second)

        processor.precisionMode = TrackPointProcessor.PrecisionMode.ULTRA
        // Same 30m accuracy that standard's moving cap (35m) would accept fails ultra's (25m).
        assertNull(processor.process(fix(45.0, 5.0002, 14_000L, accuracy = 30f), intervalMillis))

        // The reference point is still `second` (the rejection above didn't move it or touch the
        // segment): a plain fix with no accuracy reading tracks normally from there.
        val afterSwitch = processor.process(fix(45.0, 5.0003, 21_000L), intervalMillis)
        requireNotNull(afterSwitch)
        assertEquals(0, afterSwitch.segment)
        assertEquals(
            second.cumulativeDistanceMeters + Geo.haversineMeters(45.0, 5.0001, 45.0, 5.0003),
            afterSwitch.cumulativeDistanceMeters,
            0.001,
        )
    }

    @Test
    fun `switching back to standard relaxes the caps again without resetting state`() {
        val ultra = TrackPointProcessor(TrackPointProcessor.PrecisionMode.ULTRA)
        val first = ultra.process(fix(45.0, 5.0, 0L), intervalMillis)
        requireNotNull(first)
        // Fails ultra's moving cap (25m).
        assertNull(ultra.process(fix(45.0, 5.0001, 7_000L, accuracy = 30f), intervalMillis))

        ultra.precisionMode = TrackPointProcessor.PrecisionMode.STANDARD
        // Same fix now clears standard's moving cap (35m); still measured from the original `first`.
        val accepted = ultra.process(fix(45.0, 5.0001, 7_000L, accuracy = 30f), intervalMillis)
        requireNotNull(accepted)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), accepted.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `warmup gate is unaffected by precision mode`() {
        val ultra = TrackPointProcessor(TrackPointProcessor.PrecisionMode.ULTRA)
        // 28m clears ultra's hard ceiling (30m) but fails the mode-independent warmup cap (25m).
        assertNull(ultra.process(fix(45.0, 5.0, 0L, accuracy = 28f), intervalMillis))
    }

    private fun fix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracy: Float? = null,
        speedMps: Float? = null,
    ) = TrackPointProcessor.RawFix(lat = lat, lon = lon, ts = ts, accuracyMeters = accuracy, speedMps = speedMps)
}
