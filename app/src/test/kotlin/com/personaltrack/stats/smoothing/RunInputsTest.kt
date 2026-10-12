package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class RunInputsTest {
    /** Eastbound at [speed] m/s, one fix every [stepSeconds], with Doppler. */
    private fun run(
        speed: Double,
        stepSeconds: Int,
        count: Int = 20,
    ): RunInputs {
        val points =
            (0 until count).map {
                val second = it * stepSeconds
                TrackPointEntity(
                    tripId = 1L,
                    ts = BASE_TS + second * 1_000L,
                    lat = TEST_PLANE.latFromNorth(0.0),
                    lon = TEST_PLANE.lonFromEast(speed * second),
                    accuracyMeters = 4f,
                    speedMps = speed.toFloat(),
                    speedAccuracyMps = 0.3f,
                    bearingDeg = 90f,
                )
            }
        return RunInputs(count).apply { load(points, 0, count, TEST_PLANE) }
    }

    @Test
    fun `walking fixes denser than their error correlation are weighted as fewer independent ones`() {
        val inputs = run(speed = 1.3, stepSeconds = 1)

        (0 until inputs.length).forEach { assertEquals(SmoothingModel.ERROR_CORRELATION_SECONDS, inputs.correlationInflation[it], 1e-9) }
    }

    @Test
    fun `a sparse walking cadence keeps the nominal variance`() {
        val inputs = run(speed = 1.3, stepSeconds = 7)

        (0 until inputs.length).forEach { assertEquals(1.0, inputs.correlationInflation[it], 0.0) }
    }

    @Test
    fun `driving at 1 Hz keeps the nominal variance, so turns stay sharp`() {
        val inputs = run(speed = 15.0, stepSeconds = 1)

        (0 until inputs.length).forEach { assertEquals(1.0, inputs.correlationInflation[it], 0.0) }
    }
}
