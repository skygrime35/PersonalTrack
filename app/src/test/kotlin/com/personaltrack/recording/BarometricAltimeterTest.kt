package com.personaltrack.recording

import com.personaltrack.recording.BarometricAltimeter.Companion.HYSTERESIS_METERS
import com.personaltrack.recording.BarometricAltimeter.Companion.STANDARD_ATMOSPHERE_HPA
import com.personaltrack.recording.BarometricAltimeter.Companion.pressureAltitudeMeters
import com.personaltrack.recording.BarometricAltimeter.Companion.pressureAtAltitudeHpa
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sensor cadence OpenTracks uses for `TYPE_PRESSURE`, and what the spike guard is sized against. */
private const val SAMPLE_PERIOD_MILLIS = 5_000L

class BarometricAltimeterTest {
    private fun feed(
        altimeter: BarometricAltimeter,
        pressures: List<Double>,
        startMillis: Long = 0L,
    ) {
        pressures.forEachIndexed { index, pressure ->
            altimeter.onSample(pressure, startMillis + index * SAMPLE_PERIOD_MILLIS)
        }
    }

    @Test
    fun `constant pressure produces no gain and no loss`() {
        val altimeter = BarometricAltimeter()

        feed(altimeter, List(20) { 1000.0 })

        assertEquals(0.0, altimeter.gainMeters, 0.0)
        assertEquals(0.0, altimeter.lossMeters, 0.0)
    }

    @Test
    fun `a slow ramp accumulates the real climb, lagging by at most the hysteresis quantum`() {
        val altimeter = BarometricAltimeter()
        // 0.1 hPa per 5 s sample is about 0.84 m/sample: a brisk but ordinary walking ascent.
        val pressures = List(61) { 1000.0 - 0.1 * it }
        val trueClimb =
            pressureAltitudeMeters(STANDARD_ATMOSPHERE_HPA, pressures.last()) -
                pressureAltitudeMeters(STANDARD_ATMOSPHERE_HPA, pressures.first())

        feed(altimeter, pressures)

        assertEquals(0.0, altimeter.lossMeters, 0.0)
        // Clamped acceptance credits at most 3 m per sample and always trails the smoothed
        // signal, so the total is short of the truth by under two quanta and never over it.
        assertTrue(
            "gain ${altimeter.gainMeters} vs true $trueClimb",
            altimeter.gainMeters > trueClimb - 2 * HYSTERESIS_METERS && altimeter.gainMeters <= trueClimb,
        )
    }

    @Test
    fun `oscillation below the hysteresis threshold accumulates nothing`() {
        val altimeter = BarometricAltimeter()

        // +/-0.2 hPa is +/-1.7 m, well inside the 3 m dead-band: the classic noise-inflation case.
        feed(altimeter, List(40) { if (it % 2 == 0) 999.8 else 1000.2 })

        assertEquals(0.0, altimeter.gainMeters, 0.0)
        assertEquals(0.0, altimeter.lossMeters, 0.0)
    }

    @Test
    fun `an isolated pressure spike is rejected outright`() {
        val altimeter = BarometricAltimeter()
        feed(altimeter, List(5) { 1000.0 })
        val before = altimeter.smoothedAltitudeMeters!!

        // 3 hPa in one 5 s step is 25 m of "climb" that never happened: a pocket, a car door.
        feed(altimeter, listOf(1003.0) + List(5) { 1000.0 }, startMillis = 5 * SAMPLE_PERIOD_MILLIS)

        assertEquals(0.0, altimeter.gainMeters, 0.0)
        assertEquals(0.0, altimeter.lossMeters, 0.0)
        assertEquals(before, altimeter.smoothedAltitudeMeters!!, 1e-9)
    }

    @Test
    fun `a sustained pressure step is re-baselined without gain, loss or an altitude jump`() {
        val altimeter = BarometricAltimeter()
        feed(altimeter, List(5) { 1000.0 })
        val before = altimeter.smoothedAltitudeMeters!!

        // A phone left in a sealed pocket holds the new level forever; the filter must adopt it
        // rather than reject every following sample and freeze.
        feed(altimeter, List(10) { 1003.0 }, startMillis = 5 * SAMPLE_PERIOD_MILLIS)

        assertEquals(0.0, altimeter.gainMeters, 0.0)
        assertEquals(0.0, altimeter.lossMeters, 0.0)
        assertEquals(before, altimeter.smoothedAltitudeMeters!!, 1e-9)
    }

    @Test
    fun `once re-baselined the altimeter tracks changes again from the new level`() {
        val altimeter = BarometricAltimeter()
        feed(altimeter, List(5) { 1000.0 })
        feed(altimeter, List(5) { 1003.0 }, startMillis = 5 * SAMPLE_PERIOD_MILLIS)
        val afterStep = altimeter.smoothedAltitudeMeters!!

        feed(altimeter, List(30) { 1003.0 - 0.1 * it }, startMillis = 10 * SAMPLE_PERIOD_MILLIS)

        assertTrue("no climb credited after the re-baseline", altimeter.gainMeters > 15.0)
        assertTrue(altimeter.smoothedAltitudeMeters!! > afterStep)
    }

    @Test
    fun `altitudes are null until the first sample`() {
        val altimeter = BarometricAltimeter()

        assertNull(altimeter.smoothedAltitudeMeters)
        assertNull(altimeter.steppedAltitudeMeters)
        assertEquals(false, altimeter.hasSamples)
    }

    @Test
    fun `the first recalibration snaps the level and later ones only nudge it`() {
        val altimeter = BarometricAltimeter()
        feed(altimeter, List(3) { 1000.0 })

        altimeter.recalibrate(500.0)
        assertEquals(500.0, altimeter.smoothedAltitudeMeters!!, 1e-6)

        altimeter.recalibrate(600.0)
        // Default weight 0.05 of a 100 m disagreement: slow enough that one bad fix cannot
        // dislodge the level, fast enough to follow a weather system.
        assertEquals(505.0, altimeter.smoothedAltitudeMeters!!, 1e-6)
    }

    @Test
    fun `recalibration never creates gain or loss`() {
        val altimeter = BarometricAltimeter()
        feed(altimeter, List(10) { 1000.0 })

        repeat(10) { altimeter.recalibrate(1500.0) }

        assertEquals(0.0, altimeter.gainMeters, 0.0)
        assertEquals(0.0, altimeter.lossMeters, 0.0)
    }

    @Test
    fun `recalibration before the first sample is a no-op`() {
        val altimeter = BarometricAltimeter()

        altimeter.recalibrate(500.0)

        assertNull(altimeter.smoothedAltitudeMeters)
    }

    @Test
    fun `the barometric formula round-trips and matches the standard atmosphere`() {
        assertEquals(0.0, pressureAltitudeMeters(STANDARD_ATMOSPHERE_HPA, STANDARD_ATMOSPHERE_HPA), 1e-9)
        // Textbook figure: about 8.4 m per hPa near sea level.
        assertEquals(8.4, pressureAltitudeMeters(STANDARD_ATMOSPHERE_HPA, STANDARD_ATMOSPHERE_HPA - 1.0), 0.2)
        val pressure = pressureAtAltitudeHpa(STANDARD_ATMOSPHERE_HPA, 1250.0)
        assertEquals(1250.0, pressureAltitudeMeters(STANDARD_ATMOSPHERE_HPA, pressure), 1e-6)
    }
}
