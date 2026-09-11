package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos

/**
 * The gates and derived estimates [TrackPointProcessor] gained on top of its original accuracy /
 * jump / displacement chain: the monotonic clock, the GNSS quality and bearing-consistency gates, the
 * Kalman innovation gate, [TrackPointProcessor.filteredPosition] and the Doppler-integrated step
 * distance. Split from [TrackPointProcessorTest] — which keeps the original pipeline's own cases —
 * only to stay inside the anti-monolith file budget; both exercise the same class.
 */
class TrackPointProcessorGatesTest {
    private val intervalMillis = 7_000L
    private val processor = TrackPointProcessor()

    // --- Monotonic clock (RawFix.elapsedRealtimeMillis) ----------------------------------------
    // Durations prefer the monotonic clock whenever both ends carry it; `ts` stays the stored value
    // and remains the fallback. Every test above leaves elapsedRealtimeMillis null, so they all
    // exercise that fallback and describe unchanged behaviour.

    @Test
    fun `a wall-clock jump does not fabricate a segment break when the monotonic clock is continuous`() {
        processor.process(fix(45.0, 5.0, 0L, elapsedRealtimeMillis = 1_000_000L), intervalMillis)
        // Wall clock leaps 10 minutes forward (an NTP correction mid-trip) while the monotonic clock
        // says only 7 s passed: no gap happened, so no segment break and no lost distance.
        val next = processor.process(fix(45.0, 5.0001, 600_000L, elapsedRealtimeMillis = 1_007_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(0, next.segment)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), next.cumulativeDistanceMeters, 0.001)
        assertEquals(7_000L, next.cumulativeMovingTimeMillis)
    }

    @Test
    fun `a backwards wall-clock correction does not read as an instant teleport`() {
        processor.process(fix(45.0, 5.0, 600_000L, elapsedRealtimeMillis = 1_000_000L), intervalMillis)
        // ts goes backwards: on the wall clock alone the gap is negative, which impliedSpeedMps reads
        // as a teleport and rejects outright. The monotonic clock says an ordinary 7 s step.
        assertNotNull(processor.process(fix(45.0, 5.0001, 0L, elapsedRealtimeMillis = 1_007_000L), intervalMillis))
    }

    @Test
    fun `durations fall back to the wall clock as soon as one end has no monotonic stamp`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis) // no monotonic stamp
        // Mixing the two bases would be meaningless, so this pair is measured on ts: a 10-minute gap,
        // hence a segment break, exactly as before the monotonic clock existed.
        val next = processor.process(fix(45.0, 5.0001, 600_000L, elapsedRealtimeMillis = 1_007_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(1, next.segment)
    }

    // --- GNSS quality gate ---------------------------------------------------------------------

    @Test
    fun `a fix computed on fewer than four satellites is rejected`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.0001, 7_000L, satellitesUsed = 3), intervalMillis))
    }

    @Test
    fun `a fix whose mean carrier-to-noise density is below the floor is rejected`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.0001, 7_000L, meanCn0DbHz = 14f), intervalMillis))
    }

    @Test
    fun `a fix recorded through a windscreen is not rejected on carrier-to-noise alone`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // 19 dB-Hz: the regime a phone sits in for an entire drive behind an athermic windscreen. The
        // old 20 dB-Hz floor rejected most of a car trip on a signal that is weak, not wrong.
        assertNotNull(processor.process(fix(45.0, 5.0001, 7_000L, satellitesUsed = 8, meanCn0DbHz = 19f), intervalMillis))
    }

    @Test
    fun `a satellite status reporting zero used satellites is unknown, not a failed solution`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // The platform just delivered a fix, so a solution existed: a zero used-count means the status
        // callback landed between two solutions, not that the fix was computed from nothing. With no
        // used satellites there is no mean C/N0 either, hence null rather than a fabricated 0f.
        assertNotNull(processor.process(fix(45.0, 5.0001, 7_000L, satellitesUsed = 0, meanCn0DbHz = null), intervalMillis))
    }

    @Test
    fun `a fix reporting a healthy GNSS solution passes the quality gate`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNotNull(processor.process(fix(45.0, 5.0001, 7_000L, satellitesUsed = 9, meanCn0DbHz = 34f), intervalMillis))
    }

    @Test
    fun `the GNSS quality gate applies to the very first fix of a trip too`() {
        assertNull(processor.process(fix(45.0, 5.0, 0L, accuracy = 5f, satellitesUsed = 3), intervalMillis))
    }

    @Test
    fun `a GNSS-rejected fix does not move the anchor`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.0001, 7_000L, satellitesUsed = 2, meanCn0DbHz = 10f), intervalMillis))
        // Measured from the ORIGINAL point, proving the rejected fix never became the reference.
        val next = processor.process(fix(45.0, 5.0001, 14_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), next.cumulativeDistanceMeters, 0.001)
    }

    // --- Bearing-consistency gate --------------------------------------------------------------
    // The reference is the previously EXAMINED fix and the gate only applies while that reference is
    // fresher than 3 s, so every case below is cut at a 1 s cadence. At the 7 s cadence these cases
    // used to run at, the gate now stands down entirely -- deliberately: an implied direction measured
    // over 7 s describes a path with turns in it, which a course reading taken now need not match.

    @Test
    fun `a fast fix whose reported course points the opposite way from its displacement is rejected`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // ~31.4 m due east, but the chip says the device is heading due west at 10 m/s: a multipath
        // sidestep, which neither the speed gate (31 m/s implied) nor the accuracy gate would catch.
        assertNull(processor.process(fix(45.0, 5.0004, 1_000L, speedMps = 10f, bearingDeg = 270f), intervalMillis))
    }

    @Test
    fun `a fix whose reported course agrees with its displacement passes`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNotNull(processor.process(fix(45.0, 5.0004, 1_000L, speedMps = 10f, bearingDeg = 90f), intervalMillis))
    }

    @Test
    fun `the bearing gate tolerates anything up to a right angle`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Due-east displacement (bearing 90) against a reported course of 179: 89 degrees off, accepted.
        assertNotNull(processor.process(fix(45.0, 5.0004, 1_000L, speedMps = 10f, bearingDeg = 179f), intervalMillis))
    }

    @Test
    fun `the bearing gate does not apply below its speed floor`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Same contradiction as the rejection above, but at 2 m/s the reported course is noise, so the
        // gate stands down rather than trusting it.
        assertNotNull(processor.process(fix(45.0, 5.0004, 1_000L, speedMps = 2f, bearingDeg = 270f), intervalMillis))
    }

    @Test
    fun `the bearing gate does not apply inside the fix's own accuracy circle`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // ~31.4 m of displacement against a 35 m accuracy radius: the implied direction is noise by
        // construction, so a contradicting course proves nothing.
        assertNotNull(
            processor.process(fix(45.0, 5.0004, 1_000L, accuracy = 35f, speedMps = 10f, bearingDeg = 270f), intervalMillis),
        )
    }

    @Test
    fun `the bearing gate stands down once its direction reference is stale`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // Exactly the contradiction rejected above, 7 s later instead of 1 s. Over 7 s of driving the
        // straight line from the last examined fix is not the path travelled, so the implied direction
        // is not a claim the reported course can contradict.
        assertNotNull(processor.process(fix(45.0, 5.0004, 7_000L, speedMps = 10f, bearingDeg = 270f), intervalMillis))
    }

    @Test
    fun `the gate measures from the previously examined fix, not from the frozen anchor`() {
        // A stored anchor, then a fix the GNSS gate refuses (so the anchor stays put), then a fix whose
        // reported course matches where it moved SINCE that refused fix and contradicts the direction
        // from the stale anchor by 180 degrees. Measured from the anchor -- what this gate used to do --
        // the honest fix is rejected, and each rejection freezes the anchor further: the gate feeds
        // itself, which is how a car at constant speed accumulated multi-second holes.
        processor.process(fix(45.0, 5.0, 0L, accuracy = 10f), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.00127, 1_000L, accuracy = 10f, satellitesUsed = 3), intervalMillis))
        val westward = processor.process(fix(45.0, 5.00076, 2_000L, accuracy = 10f, speedMps = 20f, bearingDeg = 270f), intervalMillis)
        assertNotNull(westward)
    }

    @Test
    fun `a bearing-rejected fix does not move the anchor`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertNull(processor.process(fix(45.0, 5.0004, 1_000L, speedMps = 10f, bearingDeg = 270f), intervalMillis))
        val next = processor.process(fix(45.0, 5.0001, 2_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), next.cumulativeDistanceMeters, 0.001)
    }

    // --- Innovation (chi-square) gate -----------------------------------------------------------

    @Test
    fun `a sidestep well inside the flat speed cap is still rejected as statistically implausible`() {
        val fine = TrackPointProcessor()
        walkEastOneMetrePerSecond(fine)
        // ~40 m north of a track that has been going due east at 1 m/s with 3 m accuracy for five
        // seconds. Implied speed from the anchor is ~6.7 m/s, far under the 70 m/s flat cap, and the
        // accuracy is excellent: only the filter's own covariance can tell this is not real movement.
        assertNull(fine.process(sidestep(0L + 6_000L, northMeters = 40.0, eastMeters = 5.0), 1_000L))
    }

    @Test
    fun `a rejected sidestep is still accepted once a second consistent fix confirms the relocation`() {
        val fine = TrackPointProcessor()
        walkEastOneMetrePerSecond(fine)
        assertNull(fine.process(sidestep(6_000L, northMeters = 40.0, eastMeters = 5.0), 1_000L))
        // Same place a second later: the outlier streak reaches two, so the relocation is accepted
        // against the still-frozen anchor — the pre-existing recovery path, now shared by both gates.
        val recovered = fine.process(sidestep(7_000L, northMeters = 40.5, eastMeters = 5.5), 1_000L)
        requireNotNull(recovered)
        assertEquals(0, recovered.segment)
    }

    @Test
    fun `recovery re-seeds the filter on the accepted fix instead of averaging across the jump`() {
        val fine = TrackPointProcessor()
        walkEastOneMetrePerSecond(fine)
        fine.process(sidestep(6_000L, northMeters = 40.0, eastMeters = 5.0), 1_000L)
        val recovered = requireNotNull(fine.process(sidestep(7_000L, northMeters = 40.5, eastMeters = 5.5), 1_000L))
        val filtered = requireNotNull(fine.filteredPosition)
        // Dragged rather than re-seeded, the filtered position would sit tens of metres back along the
        // pre-jump track, and its velocity would point across the jump for several fixes.
        assertEquals(0.0, Geo.haversineMeters(recovered.lat, recovered.lon, filtered.lat, filtered.lon), 0.5)
        assertEquals(0.0, filtered.speedMps, 0.001)
    }

    // --- filteredPosition ------------------------------------------------------------------------

    @Test
    fun `filteredPosition is null until the first fix is accepted, then sits on it`() {
        assertNull(processor.filteredPosition)
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f), intervalMillis)
        val filtered = requireNotNull(processor.filteredPosition)
        assertEquals(45.0, filtered.lat, 1e-12)
        assertEquals(5.0, filtered.lon, 1e-12)
    }

    @Test
    fun `filteredPosition keeps following fixes the displacement gate declines to store`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f), intervalMillis)
        // ~3.9 m: under the 6 m store floor, so nothing is stored — but the live position must still
        // move, otherwise the HUD freezes whenever the user walks slowly.
        assertNull(processor.process(fix(45.0, 5.00005, 7_000L, accuracy = 5f), intervalMillis))
        val filtered = requireNotNull(processor.filteredPosition)
        assertTrue("filtered lon ${filtered.lon}", filtered.lon > 5.0)
    }

    @Test
    fun `a fix rejected by the accuracy cap never enters the filtered position`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f), intervalMillis)
        val before = requireNotNull(processor.filteredPosition)
        assertNull(processor.process(fix(45.0, 5.0001, 7_000L, accuracy = 40f), intervalMillis))
        val after = requireNotNull(processor.filteredPosition)
        // Only the prediction moved (zero velocity here, so not at all); the measurement was refused.
        assertEquals(before.lon, after.lon, 1e-12)
    }

    // --- Doppler-integrated step distance --------------------------------------------------------

    @Test
    fun `a curved path between two stored points is credited its Doppler length, not its chord`() {
        val stored = requireNotNull(walkTheCorner(dopplerSpeedMps = 2f, speedAccuracyMps = 0.5f))
        // Four 6 m hops at a steady 2 m/s: 24 m travelled, ~19 m as the crow flies. Both are "right";
        // the travelled one is the distance a tracker owes its user.
        assertEquals(24.0, stored.cumulativeDistanceMeters, 0.05)
        assertTrue("chord ${cornerChordMeters()}", cornerChordMeters() < 20.0)
    }

    @Test
    fun `one hop without a usable speed accuracy sends the whole step back to the chord`() {
        val stored = requireNotNull(walkTheCorner(dopplerSpeedMps = 2f, speedAccuracyMps = 0.5f, brokenHopIndex = 2))
        assertEquals(cornerChordMeters(), stored.cumulativeDistanceMeters, 0.05)
    }

    @Test
    fun `a Doppler sum wildly out of proportion with the chord is discarded rather than trusted`() {
        // A stuck 10 m/s speed reading over a path actually walked at 2 m/s: 120 m of "Doppler
        // distance" against a 19 m chord, far outside the sanity band.
        val stored = requireNotNull(walkTheCorner(dopplerSpeedMps = 10f, speedAccuracyMps = 0.5f))
        assertEquals(cornerChordMeters(), stored.cumulativeDistanceMeters, 0.05)
    }

    @Test
    fun `a segment break resets the Doppler window instead of carrying it across the gap`() {
        val doppler = DopplerDistanceAccumulator()
        doppler.anchorOn(speedMps = 4f, speedAccuracyMps = 0.5f)
        doppler.accumulate(speedMps = 4f, speedAccuracyMps = 0.5f, dtSeconds = 10.0)
        assertEquals(40.0, doppler.distanceMeters, 0.0001)
        doppler.reset()
        assertEquals(0.0, doppler.distanceMeters, 0.0)
        assertNull(doppler.acceptedDistanceMeters(40.0))
    }

    @Test
    fun `a stationary hop contributes nothing but does not break Doppler coverage`() {
        val doppler = DopplerDistanceAccumulator()
        doppler.anchorOn(speedMps = 0.1f, speedAccuracyMps = 0.5f)
        doppler.accumulate(speedMps = 0.2f, speedAccuracyMps = 0.5f, dtSeconds = 10.0)
        assertEquals(0.0, doppler.distanceMeters, 0.0001)
        doppler.accumulate(speedMps = 4f, speedAccuracyMps = 0.5f, dtSeconds = 10.0)
        assertEquals(20.0, doppler.distanceMeters, 0.0001)
        assertEquals(20.0, doppler.acceptedDistanceMeters(20.0))
    }

    @Test
    fun `a speed accuracy of exactly zero counts as unreported, not as a perfect measurement`() {
        val doppler = DopplerDistanceAccumulator()
        doppler.anchorOn(speedMps = 4f, speedAccuracyMps = 0f)
        doppler.accumulate(speedMps = 4f, speedAccuracyMps = 0f, dtSeconds = 10.0)
        assertNull(doppler.acceptedDistanceMeters(40.0))
    }

    @Test
    fun `seed clears the filtered position and the Doppler window`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f, speedMps = 2f, speedAccuracyMps = 0.5f), intervalMillis)
        assertNotNull(processor.filteredPosition)
        processor.seed(listOf(TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0)))
        assertNull(processor.filteredPosition)
        // The re-seeded anchor carries no speed accuracy, so the first step after a seed falls back to
        // the chord even when every live fix that follows has usable Doppler.
        val next = processor.process(fix(45.0, 5.0002, 7_000L, accuracy = 5f, speedMps = 2f, speedAccuracyMps = 0.5f), intervalMillis)
        requireNotNull(next)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0002), next.cumulativeDistanceMeters, 0.001)
    }

    // --- FixGates primitives ----------------------------------------------------------------------

    @Test
    fun `initial bearing reads due east and due north as 90 and 0 degrees`() {
        assertEquals(90.0, FixGates.initialBearingDeg(45.0, 5.0, 45.0, 5.001), 0.01)
        assertEquals(0.0, FixGates.initialBearingDeg(45.0, 5.0, 45.001, 5.0), 0.01)
        assertEquals(180.0, FixGates.initialBearingDeg(45.0, 5.0, 44.999, 5.0), 0.01)
    }

    @Test
    fun `angular difference wraps around the compass instead of subtracting naively`() {
        assertEquals(20.0, FixGates.angularDifferenceDeg(350.0, 10.0), 1e-9)
        assertEquals(180.0, FixGates.angularDifferenceDeg(0.0, 180.0), 1e-9)
        assertEquals(0.0, FixGates.angularDifferenceDeg(90.0, 450.0), 1e-9)
    }

    // --- Fixtures ----------------------------------------------------------------------------------

    /** Five 1 m/s eastward steps at 3 m accuracy: enough for the filter's covariance to tighten, and
     *  all under the 6 m store floor, so the anchor stays on the very first fix throughout. */
    private fun walkEastOneMetrePerSecond(target: TrackPointProcessor) {
        target.process(fix(45.0, 5.0, 0L, accuracy = 3f), 1_000L)
        for (step in 1..5) {
            target.process(fix(45.0, 5.0 + step / METERS_PER_LON_DEGREE, step * 1_000L, accuracy = 3f), 1_000L)
        }
    }

    private fun sidestep(
        ts: Long,
        northMeters: Double,
        eastMeters: Double,
    ) = fix(45.0 + northMeters / METERS_PER_LAT_DEGREE, 5.0 + eastMeters / METERS_PER_LON_DEGREE, ts, accuracy = 3f)

    /**
     * Four 6 m hops at 3 s intervals turning a right angle halfway: 24 m travelled for a ~19 m chord,
     * with a 20 m accuracy so the 14 m store floor only lets the last one through. Returns that stored
     * point. [brokenHopIndex], when set, strips the speed accuracy off exactly one hop.
     */
    private fun walkTheCorner(
        dopplerSpeedMps: Float,
        speedAccuracyMps: Float,
        brokenHopIndex: Int? = null,
    ): TrackPointProcessor.ProcessedPoint? {
        val path = listOf(0.0 to 0.0, 6.0 to 0.0, 6.0 to 6.0, 6.0 to 12.0, 6.0 to 18.0)
        var last: TrackPointProcessor.ProcessedPoint? = null
        path.forEachIndexed { index, (east, north) ->
            last =
                processor.process(
                    fix(
                        lat = 45.0 + north / METERS_PER_LAT_DEGREE,
                        lon = 5.0 + east / METERS_PER_LON_DEGREE,
                        ts = index * 3_000L,
                        accuracy = 20f,
                        speedMps = dopplerSpeedMps,
                        speedAccuracyMps = if (index == brokenHopIndex) null else speedAccuracyMps,
                    ),
                    intervalMillis,
                ) ?: last
        }
        return last
    }

    private fun cornerChordMeters() = Geo.haversineMeters(45.0, 5.0, 45.0 + 18.0 / METERS_PER_LAT_DEGREE, 5.0 + 6.0 / METERS_PER_LON_DEGREE)

    private fun fix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracy: Float? = null,
        speedMps: Float? = null,
        elapsedRealtimeMillis: Long? = null,
        speedAccuracyMps: Float? = null,
        bearingDeg: Float? = null,
        satellitesUsed: Int? = null,
        meanCn0DbHz: Float? = null,
    ) = TrackPointProcessor.RawFix(
        lat = lat,
        lon = lon,
        ts = ts,
        accuracyMeters = accuracy,
        speedMps = speedMps,
        elapsedRealtimeMillis = elapsedRealtimeMillis,
        speedAccuracyMps = speedAccuracyMps,
        bearingDeg = bearingDeg,
        satellitesUsed = satellitesUsed,
        meanCn0DbHz = meanCn0DbHz,
    )

    private companion object {
        const val METERS_PER_LAT_DEGREE = 6_371_000.0 * PI / 180.0
        val METERS_PER_LON_DEGREE = METERS_PER_LAT_DEGREE * cos(45.0 * PI / 180.0)
    }
}
