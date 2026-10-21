package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class RunInputsTest {
    /** Eastbound at [speed] m/s, one fix every [stepSeconds], with Doppler. */
    private fun run(
        speed: Double,
        stepSeconds: Int,
        count: Int = 20,
        stepMillis: Long = stepSeconds * 1_000L,
    ): RunInputs {
        val points =
            (0 until count).map {
                val millis = it * stepMillis
                TrackPointEntity(
                    tripId = 1L,
                    ts = BASE_TS + millis,
                    lat = TEST_PLANE.latFromNorth(0.0),
                    lon = TEST_PLANE.lonFromEast(speed * millis / 1_000.0),
                    accuracyMeters = 4f,
                    speedMps = speed.toFloat(),
                    speedAccuracyMps = 0.3f,
                    bearingDeg = 90f,
                )
            }
        return RunInputs(count).apply { load(points, 0, count, TEST_PLANE) }
    }

    /** At 1 Hz: [seconds] still (Doppler [stillSpeed], fixes drifting east at [driftMps]) between two walks. */
    private fun stop(
        seconds: Int,
        stillSpeed: Float = 0.07f,
        driftMps: Double = 0.0,
        withoutSpeed: Set<Int> = emptySet(),
    ): RunInputs {
        val points =
            (0 until seconds + 40).map { second ->
                val still = second in 20 until 20 + seconds
                TrackPointEntity(
                    tripId = 1L,
                    ts = BASE_TS + second * 1_000L,
                    lat = TEST_PLANE.latFromNorth(0.0),
                    lon =
                        TEST_PLANE.lonFromEast(
                            1.3 * min(second, 20) + driftMps * (second - 20).coerceIn(0, seconds) + 1.3 * max(0, second - 20 - seconds),
                        ),
                    accuracyMeters = 3f,
                    speedMps =
                        if (second in withoutSpeed) {
                            null
                        } else if (still) {
                            stillSpeed
                        } else {
                            1.3f
                        },
                    speedAccuracyMps = if (second in withoutSpeed) null else 0.5f,
                    bearingDeg = if (still) null else 90f,
                )
            }
        return RunInputs(points.size).apply { load(points, 0, points.size, TEST_PLANE) }
    }

    @Test
    fun `a stop the Doppler reports still for over a minute is a long stillness, held by a pure zero-velocity update`() {
        val inputs = stop(seconds = 120)

        val long = (0 until inputs.length).filter { inputs.longStill[it] }
        assertEquals(23..136, long.first()..long.last())
        assertEquals(long.size, long.last() - long.first() + 1)
        long.forEach {
            assertEquals(RunInputs.VELOCITY_SPEED_ONLY, inputs.velocityKind[it])
            assertEquals(0.0, inputs.speed[it], 0.0)
        }
        assertEquals(SmoothingModel.LONG_STILL_ACCELERATION_SIGMA.pow(2), inputs.processNoise[80], 1e-15)
    }

    @Test
    fun `fixes without speed are passed over by the Doppler stillness, not a break in it`() {
        val inputs = stop(seconds = 120, withoutSpeed = setOf(50, 80, 81, 82, 83, 84, 85, 86, 87, 88, 15))

        assertTrue((23..136).all { inputs.dopplerStill[it] })
        assertEquals(23..136, (0 until inputs.length).filter { inputs.longStill[it] }.let { it.first()..it.last() })
        // Between two walking readings a fix without speed is not still.
        assertTrue(!inputs.dopplerStill[15])
    }

    @Test
    fun `a stop under a minute keeps the regular stillness`() {
        val inputs = stop(seconds = 50)

        assertTrue((0 until inputs.length).none { inputs.longStill[it] })
    }

    @Test
    fun `a still Doppler on fixes that keep moving is no long stillness`() {
        val inputs = stop(seconds = 300, driftMps = 1.3)

        assertTrue((0 until inputs.length).none { inputs.longStill[it] })
    }

    @Test
    fun `walking fixes denser than their error correlation are weighted as fewer independent ones`() {
        val inputs = run(speed = 1.3, stepSeconds = 1)

        (0 until inputs.length).forEach { assertEquals(SmoothingModel.ERROR_CORRELATION_SECONDS, inputs.correlationInflation[it], 1e-9) }
    }

    @Test
    fun `the Doppler of sub-second walking fixes is inflated nearly as much as their positions, at 1 Hz not at all`() {
        val dense = run(speed = 1.3, stepSeconds = 0, stepMillis = 400L)
        (1 until dense.length - 1).forEach {
            assertEquals(7.5, dense.correlationInflation[it], 1e-9)
            assertEquals(7.5 - 2.0 * 3.0 / 7.5, dense.velocityInflation[it], 1e-9)
        }
        val oneHertz = run(speed = 1.3, stepSeconds = 1)
        (0 until oneHertz.length).forEach { assertEquals(1.0, oneHertz.velocityInflation[it], 0.0) }
        val driving = run(speed = 15.0, stepSeconds = 0, stepMillis = 400L)
        (0 until driving.length).forEach { assertEquals(1.0, driving.velocityInflation[it], 0.0) }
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
