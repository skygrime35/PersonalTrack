package com.personaltrack.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Synthetic-track tests for the online filter. Noise is drawn from a fixed-seed [java.util.Random]
 * rather than a hand-picked sequence: the properties asserted (error reduction, gate rate) are
 * statistical, and a deterministic seed keeps them reproducible without pretending a single crafted
 * spike proves anything.
 */
class TrackKalmanFilterTest {
    private val baseLat = 45.0
    private val baseLon = 5.0
    private val metersPerLatDegree = 6_371_000.0 * PI / 180.0
    private val metersPerLonDegree = metersPerLatDegree * cos(baseLat * PI / 180.0)

    private fun lat(northMeters: Double) = baseLat + northMeters / metersPerLatDegree

    private fun lon(eastMeters: Double) = baseLon + eastMeters / metersPerLonDegree

    // --- Initialisation and lifecycle ---------------------------------------------------------

    @Test
    fun `a fresh filter has no estimate and contradicts nothing`() {
        val filter = TrackKalmanFilter()
        assertNull(filter.estimate)
        // No prior means no basis to reject the very fix that would create one.
        assertEquals(0.0, filter.innovationChiSquare(lat(10_000.0), lon(10_000.0), 5f), 0.0)
    }

    @Test
    fun `the first update seeds the estimate exactly on that fix`() {
        val filter = TrackKalmanFilter()
        filter.update(baseLat, baseLon, 5f)
        val estimate = requireNotNull(filter.estimate)
        assertEquals(baseLat, estimate.lat, 1e-12)
        assertEquals(baseLon, estimate.lon, 1e-12)
        assertEquals(0.0, estimate.speedMps, 1e-12)
        assertNull(estimate.headingDeg)
        // 1-sigma DRMS over both axes right after a seed: sqrt(2) * the fix's own accuracy.
        assertEquals(5.0 * sqrt(2.0), estimate.sigmaMeters, 1e-9)
    }

    @Test
    fun `reset drops the state, and the next update re-seeds on the new fix`() {
        val filter = TrackKalmanFilter()
        filter.update(baseLat, baseLon, 5f)
        filter.reset()
        assertNull(filter.estimate)
        filter.update(lat(500.0), lon(500.0), 5f)
        val estimate = requireNotNull(filter.estimate)
        assertEquals(lat(500.0), estimate.lat, 1e-9)
    }

    @Test
    fun `innovationChiSquare does not mutate the state`() {
        val filter = TrackKalmanFilter()
        filter.update(baseLat, baseLon, 5f)
        filter.predict(1.0)
        val before = requireNotNull(filter.estimate)
        val first = filter.innovationChiSquare(lat(30.0), lon(30.0), 5f)
        val second = filter.innovationChiSquare(lat(30.0), lon(30.0), 5f)
        val after = requireNotNull(filter.estimate)
        assertEquals(first, second, 0.0)
        assertEquals(before.lat, after.lat, 0.0)
        assertEquals(before.sigmaMeters, after.sigmaMeters, 0.0)
    }

    @Test
    fun `a negative dt is clamped instead of running the model backwards`() {
        val filter = TrackKalmanFilter()
        filter.update(baseLat, baseLon, 5f)
        filter.update(lat(0.0), lon(10.0), 5f)
        val before = requireNotNull(filter.estimate)
        filter.predict(-5.0)
        val after = requireNotNull(filter.estimate)
        assertEquals(before.lon, after.lon, 0.0)
        assertEquals(before.sigmaMeters, after.sigmaMeters, 0.0)
    }

    // --- Straight line with noise -------------------------------------------------------------

    @Test
    fun `on a noisy straight line the filtered position is markedly closer to the truth than the raw fix`() {
        val filter = TrackKalmanFilter()
        val random = Random(1234)
        val sigma = 6.0
        val speed = 5.0
        var rawSquaredError = 0.0
        var filteredSquaredError = 0.0
        var samples = 0
        for (step in 0..200) {
            val trueEast = speed * step
            val eastMeasured = trueEast + random.nextGaussian() * sigma
            val northMeasured = random.nextGaussian() * sigma
            if (step > 0) filter.predict(1.0)
            filter.update(lat(northMeasured), lon(eastMeasured), sigma.toFloat())
            if (step < WARMUP_STEPS) continue
            val estimate = requireNotNull(filter.estimate)
            rawSquaredError += hypot(eastMeasured - trueEast, northMeasured) * hypot(eastMeasured - trueEast, northMeasured)
            val filteredEast = (estimate.lon - baseLon) * metersPerLonDegree
            val filteredNorth = (estimate.lat - baseLat) * metersPerLatDegree
            filteredSquaredError += hypot(filteredEast - trueEast, filteredNorth) * hypot(filteredEast - trueEast, filteredNorth)
            samples++
        }
        val rawRms = sqrt(rawSquaredError / samples)
        val filteredRms = sqrt(filteredSquaredError / samples)
        assertTrue("raw RMS $rawRms, filtered RMS $filteredRms", filteredRms < rawRms / 1.5)
    }

    @Test
    fun `steady-state speed and heading converge on the real motion`() {
        val filter = TrackKalmanFilter()
        val random = Random(99)
        val speed = 8.0
        for (step in 0..120) {
            val measured = speed * step + random.nextGaussian() * 4.0
            if (step > 0) filter.predict(1.0)
            filter.update(baseLat + random.nextGaussian() * 4.0 / metersPerLatDegree, lon(measured), 4f)
        }
        val estimate = requireNotNull(filter.estimate)
        assertEquals(speed, estimate.speedMps, 1.5)
        // Due east.
        assertEquals(90.0, requireNotNull(estimate.headingDeg), 10.0)
    }

    // --- Stationary jitter --------------------------------------------------------------------

    @Test
    fun `a stationary device stays put, and its filtered speed beats position differencing`() {
        val filter = TrackKalmanFilter()
        val random = Random(7)
        val sigma = 5.0
        var previousEast = 0.0
        var previousNorth = 0.0
        var differencedSpeedSum = 0.0
        var rawSquaredError = 0.0
        var filteredSquaredError = 0.0
        var samples = 0
        for (step in 0..120) {
            val east = random.nextGaussian() * sigma
            val north = random.nextGaussian() * sigma
            if (step > 0) {
                filter.predict(1.0)
                differencedSpeedSum += hypot(east - previousEast, north - previousNorth)
            }
            previousEast = east
            previousNorth = north
            filter.update(lat(north), lon(east), sigma.toFloat())
            if (step < WARMUP_STEPS) continue
            val estimate = requireNotNull(filter.estimate)
            rawSquaredError += east * east + north * north
            val filteredEast = (estimate.lon - baseLon) * metersPerLonDegree
            val filteredNorth = (estimate.lat - baseLat) * metersPerLatDegree
            filteredSquaredError += filteredEast * filteredEast + filteredNorth * filteredNorth
            samples++
        }
        val rawRms = sqrt(rawSquaredError / samples)
        val filteredRms = sqrt(filteredSquaredError / samples)
        // The filtered position hovers around the true one instead of jumping around it: no drift away,
        // and a markedly smaller spread than the raw fixes it was built from.
        assertTrue("raw RMS $rawRms, filtered RMS $filteredRms", filteredRms < rawRms / 1.5)
        // Position-only, the constant-velocity model still attributes part of the jitter to motion —
        // that is what the Doppler channel below is for. What it must do is stay far under the ~9 m/s
        // a naive fix-to-fix difference reports for the very same stationary device.
        val estimate = requireNotNull(filter.estimate)
        assertTrue("filtered ${estimate.speedMps}", estimate.speedMps < differencedSpeedSum / 120.0 / 3.0)
    }

    @Test
    fun `a near-zero Doppler speed pins the filtered velocity, bearing or no bearing`() {
        val filter = TrackKalmanFilter()
        val random = Random(7)
        for (step in 0..120) {
            if (step > 0) filter.predict(1.0)
            // The chip says "not moving" with a tight speed accuracy; the reported course at that speed
            // is noise, so only the magnitude is usable — and it is enough to kill the jitter velocity.
            filter.update(
                lat(random.nextGaussian() * 5.0),
                lon(random.nextGaussian() * 5.0),
                5f,
                speedMps = 0.05f,
                bearingDeg = random.nextDouble().toFloat() * 360f,
                speedAccuracyMps = 0.3f,
            )
        }
        val estimate = requireNotNull(filter.estimate)
        assertTrue("filtered speed ${estimate.speedMps}", estimate.speedMps < TrackKalmanFilter.MIN_HEADING_SPEED_MPS)
        assertNull(estimate.headingDeg)
    }

    // --- Circle (sustained turn) --------------------------------------------------------------

    @Test
    fun `a constant-radius turn is tracked without the estimate flying off the circle`() {
        val filter = TrackKalmanFilter()
        val radius = 50.0
        val stepRad = 2.0 * PI / 60.0 // one lap per minute at 1 Hz: ~5.2 m/s, ~0.55 m/s2 centripetal
        var worstRadialError = 0.0
        for (step in 0..180) {
            val angle = stepRad * step
            val east = radius * sin(angle)
            val north = radius * cos(angle)
            if (step > 0) filter.predict(1.0)
            filter.update(lat(north), lon(east), 4f)
            if (step < WARMUP_STEPS) continue
            val estimate = requireNotNull(filter.estimate)
            val filteredEast = (estimate.lon - baseLon) * metersPerLonDegree
            val filteredNorth = (estimate.lat - baseLat) * metersPerLatDegree
            worstRadialError = maxOf(worstRadialError, abs(hypot(filteredEast, filteredNorth) - radius))
        }
        // A constant-velocity model must cut a sustained turn a little; it must not spiral out of it.
        assertTrue("worst radial error $worstRadialError", worstRadialError < 5.0)
    }

    // --- Innovation gating --------------------------------------------------------------------

    @Test
    fun `a teleport scores far past the gate while the ordinary next fix scores far under it`() {
        val filter = TrackKalmanFilter()
        for (step in 0..20) {
            if (step > 0) filter.predict(1.0)
            filter.update(baseLat, lon(2.0 * step), 4f)
        }
        filter.predict(1.0)
        val teleport = filter.innovationChiSquare(baseLat, lon(2.0 * 21 + 500.0), 4f)
        val ordinary = filter.innovationChiSquare(baseLat, lon(2.0 * 21), 4f)
        assertTrue("teleport chi2 $teleport", teleport > TrackPointProcessor.INNOVATION_CHI_SQUARE_GATE * 10)
        assertTrue("ordinary chi2 $ordinary", ordinary < TrackPointProcessor.INNOVATION_CHI_SQUARE_GATE)
    }

    @Test
    fun `the gate stays loose right after a seed, where the filter knows nothing about the speed`() {
        val filter = TrackKalmanFilter()
        filter.update(baseLat, baseLon, 5f)
        filter.predict(7.0)
        // 7 s at motorway speed from a standing seed: real movement the gate must not reject just
        // because the seed had to assume zero velocity.
        val chiSquare = filter.innovationChiSquare(baseLat, lon(7.0 * 35.0), 5f)
        assertTrue("chi2 $chiSquare", chiSquare < TrackPointProcessor.INNOVATION_CHI_SQUARE_GATE)
    }

    @Test
    fun `on clean noise the gate rejects only a small fraction of fixes`() {
        val filter = TrackKalmanFilter()
        val random = Random(2024)
        val sigma = 6.0
        var gated = 0
        var evaluated = 0
        for (step in 0..500) {
            val east = 3.0 * step + random.nextGaussian() * sigma
            val north = random.nextGaussian() * sigma
            if (step > 0) filter.predict(1.0)
            val chiSquare = filter.innovationChiSquare(lat(north), lon(east), sigma.toFloat())
            if (step > WARMUP_STEPS) {
                evaluated++
                if (chiSquare > TrackPointProcessor.INNOVATION_CHI_SQUARE_GATE) gated++
            }
            if (chiSquare <= TrackPointProcessor.INNOVATION_CHI_SQUARE_GATE) filter.update(lat(north), lon(east), sigma.toFloat())
        }
        // A 99 % gate on genuinely Gaussian noise: a few percent is the expected cost, an order of
        // magnitude more would mean the process noise is mistuned.
        assertTrue("gated $gated / $evaluated", gated < evaluated / 20)
    }

    // --- Gap handling -------------------------------------------------------------------------

    @Test
    fun `past the coast horizon the filter admits ignorance instead of extrapolating`() {
        val filter = TrackKalmanFilter()
        for (step in 0..10) {
            if (step > 0) filter.predict(1.0)
            filter.update(baseLat, lon(10.0 * step), 5f)
        }
        assertNotNull(filter.estimate)
        filter.predict(TrackKalmanFilter.MAX_COAST_SECONDS + 1.0)
        assertNull(filter.estimate)
        // Nothing to contradict any more: the tunnel-exit fix must be able to re-seed the filter.
        assertEquals(0.0, filter.innovationChiSquare(baseLat, lon(4_000.0), 5f), 0.0)
    }

    @Test
    fun `the fix after a gap re-seeds the filter rather than being averaged with the pre-gap track`() {
        val filter = TrackKalmanFilter()
        for (step in 0..10) {
            if (step > 0) filter.predict(1.0)
            filter.update(baseLat, lon(10.0 * step), 5f)
        }
        filter.predict(300.0) // five-minute tunnel
        filter.update(baseLat, lon(4_000.0), 5f)
        val estimate = requireNotNull(filter.estimate)
        assertEquals(lon(4_000.0), estimate.lon, 1e-9)
        assertEquals(0.0, estimate.speedMps, 1e-9)
    }

    @Test
    fun `a gap accumulated over several predicts still trips the coast horizon`() {
        val filter = TrackKalmanFilter()
        filter.update(baseLat, baseLon, 5f)
        repeat(4) { filter.predict(5.0) }
        assertNull(filter.estimate)
    }

    // --- Doppler velocity ---------------------------------------------------------------------

    @Test
    fun `a Doppler velocity measurement gives the filter a heading before position differencing could`() {
        val filter = TrackKalmanFilter()
        // One single fix: with no second position there is nothing to difference, so any velocity the
        // filter reports can only have come from the reported speed/bearing pair.
        filter.update(baseLat, baseLon, 5f, speedMps = 10f, bearingDeg = 90f, speedAccuracyMps = 0.3f)
        val estimate = requireNotNull(filter.estimate)
        assertEquals(10.0, estimate.speedMps, 1.0)
        assertEquals(90.0, requireNotNull(estimate.headingDeg), 5.0)
    }

    @Test
    fun `Doppler is ignored without a usable speed accuracy, and while too slow for the bearing to mean anything`() {
        val noAccuracy = TrackKalmanFilter()
        noAccuracy.update(baseLat, baseLon, 5f, speedMps = 10f, bearingDeg = 90f, speedAccuracyMps = null)
        assertEquals(0.0, requireNotNull(noAccuracy.estimate).speedMps, 0.0)

        val poorAccuracy = TrackKalmanFilter()
        poorAccuracy.update(baseLat, baseLon, 5f, speedMps = 10f, bearingDeg = 90f, speedAccuracyMps = 5f)
        assertEquals(0.0, requireNotNull(poorAccuracy.estimate).speedMps, 0.0)

        // A bearing with no speed at all carries nothing either: there is no magnitude to scale it by.
        val noSpeed = TrackKalmanFilter()
        noSpeed.update(baseLat, baseLon, 5f, speedMps = null, bearingDeg = 90f, speedAccuracyMps = 0.3f)
        assertEquals(0.0, requireNotNull(noSpeed.estimate).speedMps, 0.0)
    }

    @Test
    fun `Doppler measurements sharpen the speed estimate on a noisy straight line`() {
        val speed = 9.0
        val withoutDoppler = TrackKalmanFilter()
        val withDoppler = TrackKalmanFilter()
        val randomA = Random(555)
        val randomB = Random(555)
        for (step in 0..40) {
            val eastA = speed * step + randomA.nextGaussian() * 8.0
            val eastB = speed * step + randomB.nextGaussian() * 8.0
            if (step > 0) {
                withoutDoppler.predict(1.0)
                withDoppler.predict(1.0)
            }
            withoutDoppler.update(baseLat, lon(eastA), 8f)
            withDoppler.update(baseLat, lon(eastB), 8f, speedMps = speed.toFloat(), bearingDeg = 90f, speedAccuracyMps = 0.3f)
        }
        val plainError = abs(requireNotNull(withoutDoppler.estimate).speedMps - speed)
        val dopplerError = abs(requireNotNull(withDoppler.estimate).speedMps - speed)
        assertTrue("plain $plainError, doppler $dopplerError", dopplerError < plainError)
    }

    private companion object {
        /** Steps skipped before measuring: the filter is deliberately uncertain right after a seed. */
        const val WARMUP_STEPS = 10
    }
}
