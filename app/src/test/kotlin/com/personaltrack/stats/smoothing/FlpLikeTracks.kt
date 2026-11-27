package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import java.util.Random
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fused-provider-like error model ("FLP-like" profile of the bench), calibrated on the facts of a real
 * 6.9 h recording through the fused provider at 1 Hz in ultra-precision (aggregates only, 2026-10-13):
 *
 * - **Position error**: slow and smooth, not white. Per axis a critically damped second-order
 *   Gauss-Markov process: indoors at a standstill a sigma of 4-9 m per axis with a correlation time of
 *   minutes (measured 80-1400 s) while consecutive 1 s fixes move by only 0.05-0.07 m (p50): the fixes
 *   draw slow meanders, not a cloud (2 cm of white noise). Outdoors a few metres with a correlation of tens of seconds, plus
 *   0.2 m of white noise (measured second difference of 1 s fixes p50 0.45 m walking, 0.61 m driving).
 * - **Reported accuracy**: quantised and optimistic. Indoors a constant 3.0 m (79 % of the real fixes
 *   read exactly 3.0) against a true error 2-3 times larger; outdoors regimes of 1.2-2.0 m, 3.0 m and
 *   7.6 m (and 12.1 m driving).
 * - **Doppler at a standstill**: a constant bias of 0.07 m/s (p50 0.073, p90 0.081, p99 0.091), 3 %
 *   exact zeros, 0.4 % readings of 0.1-0.235 m/s (the real maximum), never 0.3 or more; a course only
 *   from 0.1 m/s (the real provider reports one if and only if the speed is at least 0.1 m/s).
 * - **Doppler on foot**: the truth plus 0.1 m/s per axis, with dips to exactly 0.0 lasting 1-11 s
 *   (median 2 s) over about 12 % of the walking time, during which the position is usually held too
 *   (real implied speed inside a dip p50 0.22 m/s against 1.3 m/s walking).
 * - **Deliveries**: an extra fix 0.1-0.48 s after the regular one on [FlpProfile.subSecondShare] of the
 *   fixes under 2.5 m/s (12.5 % of the real pairs at a standstill were sub-second, nearly identical
 *   positions); inside [FlpProfile.slowCadence] the provider delivers only every 3-8.6 s, as it did for
 *   4 minutes at a standstill on the real trip.
 *
 * Not measured on the real trip (the GPX export carries none): the speed accuracy, set to
 * [FlpProfile.speedAccuracy].
 */
internal class FlpProfile(
    /** Seconds spent indoors: the slow, large wander and the constant 3.0 m accuracy. */
    val indoor: List<ClosedFloatingPointRange<Double>> = emptyList(),
    /** Seconds the provider delivers only every 3-8.6 s. */
    val slowCadence: List<ClosedFloatingPointRange<Double>> = emptyList(),
    val subSecondShare: Double = 0.12,
    /** Per-axis Doppler noise while moving. */
    val movingDopplerSigma: Double = 0.1,
    val speedAccuracy: Double = 0.5,
    /** The moving Doppler's scale against the truth: 1 reads true, under 1 under-reads. */
    val movingSpeedScale: Double = 1.0,
    /** The outdoor accuracy regimes of a car (more 7.6 and 12.1 m) instead of a pedestrian's. */
    val driving: Boolean = false,
    /** Outdoors at a standstill the provider reads exactly 0 and holds its position (a vehicle at a light, 2026-10-21 day
     *  trip), instead of the indoor-calibrated 0.07 m/s bias. */
    val heldStops: Boolean = false,
    /** Share of the fixes followed 0.5-0.9 s later by a fix without speed at the same position and a 13 m accuracy (1.1 %
     *  of the 2026-10-21 day trip's 1 Hz fixes). */
    val nullSpeedExtraShare: Double = 0.0,
    /** Extra fixes per second, each at its own instant of the truth (a 2-3 Hz delivery while walking, same trip). */
    val denseExtras: Int = 0,
    /** Added to every moving bearing (the same trip's 2-3 Hz walk read about 15 deg off its path). */
    val bearingBiasDeg: Double = 0.0,
    /** The walking Doppler's dips to 0 (see [FlpFixes]); off for a scenario that isolates another effect. */
    val walkingDips: Boolean = true,
    /** Seconds a moving receiver's Doppler reads like a standstill: about 0.1 m/s, never exactly 0, its course along the path
     *  (the owner's walks into an indoor venue, 2026-10-13 and 2026-10-21: 0.06-0.15 m/s, no exact zero, while the indoor fixes
     *  walked 15-30 m at 0.6-1.1 m/s). */
    val quietWalking: List<ClosedFloatingPointRange<Double>> = emptyList(),
)

/** Draws [scenario]'s fixes from [truth] under [profile]; same output as the harsh model's drawer. */
internal class FlpFixes(
    private val scenario: Scenario,
    private val profile: FlpProfile,
    private val random: Random,
    private val truth: DenseTruth,
) {
    private val errorEast = SmoothError()
    private val errorNorth = SmoothError()
    private var accuracy = 3.0
    private var accuracyLeft = 0
    private var stillBias = STILL_BIAS
    private var dipLeft = 0
    private var held: DoubleArray? = null
    private var nextDelivery = 0

    private val fixes = ArrayList<TrackPointEntity>()
    private val truthEast = ArrayList<Double>()
    private val truthNorth = ArrayList<Double>()
    private val stationary = ArrayList<Boolean>()
    private val nearTurn = ArrayList<Boolean>()

    fun draw(): SyntheticTrack {
        var first = -1
        var last = -1
        for (second in 0..scenario.durationSeconds) {
            val indoor = profile.indoor.any { second.toDouble() in it }
            errorEast.advance(random, indoor, if (indoor) INDOOR_SIGMA_EAST else OUTDOOR_SIGMA)
            errorNorth.advance(random, indoor, if (indoor) INDOOR_SIGMA_NORTH else OUTDOOR_SIGMA)
            advanceAccuracy(indoor)
            stillBias = STILL_BIAS + 0.9 * (stillBias - STILL_BIAS) + STILL_BIAS_STEP * random.nextGaussian()
            if (second % scenario.intervalSeconds != 0 || scenario.isSilent(second) || !delivers(second)) continue
            val k = second * TRUTH_STEPS_PER_SECOND
            if (first < 0) first = k
            last = k
            val fix = regularFix(second, k, indoor)
            record(fix, k)
            if (truth.speed[k] < SLOW_DELIVERY_MAX_SPEED && random.nextDouble() < profile.subSecondShare) {
                val delay = 100L + random.nextInt(381)
                val jitter = SUB_SECOND_JITTER_METERS
                record(
                    fix.copy(
                        ts = fix.ts + delay,
                        lat = TEST_PLANE.latFromNorth(TEST_PLANE.northMeters(fix.lat) + jitter * random.nextGaussian()),
                        lon = TEST_PLANE.lonFromEast(TEST_PLANE.eastMeters(fix.lon) + jitter * random.nextGaussian()),
                        speedMps = fix.speedMps?.let { if (it == 0f) 0f else max(0f, it + (0.004 * random.nextGaussian()).toFloat()) },
                    ),
                    k + (delay / 100L).toInt(),
                )
            }
            recordExtras(second, k, indoor, fix)
        }
        var truthLength = 0.0
        for (k in first + 1..last) truthLength += hypot(truth.east[k] - truth.east[k - 1], truth.north[k] - truth.north[k - 1])
        val movingSteps = (first until last).count { truth.speed[it] > 0.0 }
        return SyntheticTrack(
            scenario,
            fixes,
            truthEast.toDoubleArray(),
            truthNorth.toDoubleArray(),
            stationary.toBooleanArray(),
            nearTurn.toBooleanArray(),
            BooleanArray(fixes.size),
            truthLength,
            truth.east,
            truth.north,
            movingSteps * 1_000L / TRUTH_STEPS_PER_SECOND,
        )
    }

    /** [FlpProfile.denseExtras] fixes inside the second after [fix], then a fix without speed by [FlpProfile.nullSpeedExtraShare]. */
    private fun recordExtras(
        second: Int,
        k: Int,
        indoor: Boolean,
        fix: TrackPointEntity,
    ) {
        for (extra in 1..profile.denseExtras) {
            val delay = extra * 1_000L / (profile.denseExtras + 1) + random.nextInt(121) - 60
            val index = min(k + (delay / 100L).toInt(), truth.east.size - 1)
            record(regularFix(second, index, indoor).copy(ts = fix.ts + delay), index)
        }
        if (profile.nullSpeedExtraShare > 0.0 && random.nextDouble() < profile.nullSpeedExtraShare) {
            val delay = 500L + random.nextInt(401)
            val extra =
                fix.copy(
                    ts = fix.ts + delay,
                    accuracyMeters = NULL_EXTRA_ACCURACY,
                    speedMps = null,
                    speedAccuracyMps = null,
                    bearingDeg = null,
                )
            record(extra, k + (delay / 100L).toInt())
        }
    }

    /** Outside [FlpProfile.slowCadence] every second; inside, every 3-8.6 s. */
    private fun delivers(second: Int): Boolean {
        if (profile.slowCadence.none { second.toDouble() in it }) return true
        if (second < nextDelivery) return false
        nextDelivery = second + 3 + random.nextInt(6)
        return true
    }

    private fun regularFix(
        second: Int,
        k: Int,
        indoor: Boolean,
    ): TrackPointEntity {
        val trueSpeed = truth.speed[k]
        val white = if (indoor) INDOOR_WHITE_SIGMA else WHITE_SIGMA
        var east = truth.east[k] + errorEast.position + white * random.nextGaussian()
        var north = truth.north[k] + errorNorth.position + white * random.nextGaussian()
        val speed: Double
        var bearing: Double? = null
        if (trueSpeed == 0.0 && profile.heldStops && !indoor) {
            dipLeft = 0
            speed = 0.0
            val hold = held ?: doubleArrayOf(east, north).also { held = it }
            east = hold[0]
            north = hold[1]
        } else if (trueSpeed == 0.0) {
            dipLeft = 0
            held = null
            speed = stillSpeed()
            if (speed >= COURSE_MIN_SPEED) bearing = 360.0 * random.nextDouble()
        } else if (profile.quietWalking.any { second.toDouble() in it }) {
            dipLeft = 0
            held = null
            speed = max(QUIET_MIN_SPEED, QUIET_SPEED + QUIET_SPEED_SIGMA * random.nextGaussian())
            bearing = (Math.toDegrees(truth.heading[k]) + QUIET_BEARING_SIGMA_DEG * random.nextGaussian() + 720.0) % 360.0
        } else if (profile.walkingDips && inDip(trueSpeed)) {
            speed = 0.0
            val hold = held ?: doubleArrayOf(east, north).takeIf { random.nextDouble() < HELD_SHARE }?.also { held = it }
            if (hold != null) {
                east = hold[0]
                north = hold[1]
            }
        } else {
            if (profile.heldStops) held = null
            val read = trueSpeed * profile.movingSpeedScale
            val ve = read * sin(truth.heading[k]) + profile.movingDopplerSigma * random.nextGaussian()
            val vn = read * cos(truth.heading[k]) + profile.movingDopplerSigma * random.nextGaussian()
            speed = hypot(ve, vn)
            if (speed >= COURSE_MIN_SPEED) {
                bearing = (Math.toDegrees(atan2(ve, vn)) + 2.0 * random.nextGaussian() + profile.bearingBiasDeg + 720.0) % 360.0
            }
        }
        val fix =
            TrackPointEntity(
                tripId = 1L,
                ts = BASE_TS + second * 1_000L,
                lat = TEST_PLANE.latFromNorth(north),
                lon = TEST_PLANE.lonFromEast(east),
                accuracyMeters = (if (indoor) INDOOR_ACCURACY else accuracy).toFloat(),
                speedMps = speed.toFloat(),
                speedAccuracyMps = profile.speedAccuracy.toFloat(),
                bearingDeg = bearing?.toFloat(),
            )
        return scenario.edits.firstOrNull { it.second == second }?.let { edited(fix, it, east, north) } ?: fix
    }

    /** [fix] moved by [edit]'s offset, with its accuracy, speed and speed accuracy when given; an edited speed reports the
     *  course of the offset's direction (east of north) from [COURSE_MIN_SPEED], as the provider would, unless the edit
     *  gives its own bearing; [FixEdit.noSpeed] drops the speed and its accuracy. */
    private fun edited(
        fix: TrackPointEntity,
        edit: FixEdit,
        east: Double,
        north: Double,
    ): TrackPointEntity {
        val speed = edit.speed
        val moved =
            fix.copy(
                lat = TEST_PLANE.latFromNorth(north + edit.north),
                lon = TEST_PLANE.lonFromEast(east + edit.east),
                accuracyMeters = edit.accuracy?.toFloat() ?: fix.accuracyMeters,
                speedMps = speed?.toFloat() ?: fix.speedMps,
                speedAccuracyMps = edit.speedAccuracy?.toFloat() ?: fix.speedAccuracyMps,
                bearingDeg =
                    when {
                        edit.bearing != null -> edit.bearing.toFloat()
                        speed == null -> fix.bearingDeg
                        else -> Math.toDegrees(atan2(edit.east, edit.north)).toFloat().takeIf { speed >= COURSE_MIN_SPEED }
                    },
            )
        return if (edit.noSpeed) moved.copy(speedMps = null, speedAccuracyMps = null) else moved
    }

    /** The standstill Doppler: the slowly varying bias, exact zeros, rare readings up to 0.235 m/s. */
    private fun stillSpeed(): Double {
        val draw = random.nextDouble()
        return when {
            draw < STILL_ZERO_SHARE -> 0.0
            draw < STILL_ZERO_SHARE + STILL_SPIKE_SHARE -> COURSE_MIN_SPEED + (STILL_MAX_SPEED - COURSE_MIN_SPEED) * random.nextDouble()
            else -> min(max(stillBias + 0.003 * random.nextGaussian(), 0.0), 0.099)
        }
    }

    /** Walking Doppler dips to 0.0: start with [DIP_START_PROBABILITY] per walking second, 1-11 s long. */
    private fun inDip(trueSpeed: Double): Boolean {
        if (dipLeft > 0) {
            dipLeft--
            return true
        }
        if (trueSpeed >= SLOW_DELIVERY_MAX_SPEED || random.nextDouble() >= DIP_START_PROBABILITY) return false
        dipLeft = DIP_SECONDS[random.nextInt(DIP_SECONDS.size)] - 1
        held = null
        return true
    }

    private fun advanceAccuracy(indoor: Boolean) {
        if (indoor || --accuracyLeft > 0) return
        accuracyLeft = 20 + random.nextInt(40)
        val draw = random.nextDouble()
        accuracy =
            if (profile.driving) {
                when {
                    draw < 0.45 -> 1.3 + 1.7 * random.nextDouble()
                    draw < 0.9 -> 7.6
                    else -> 12.1
                }
            } else {
                when {
                    draw < 0.4 -> 1.2 + 0.8 * random.nextDouble()
                    draw < 0.8 -> 3.0
                    else -> 7.6
                }
            }
    }

    private fun record(
        fix: TrackPointEntity,
        k: Int,
    ) {
        val index = min(k, truth.east.size - 1)
        fixes += fix
        truthEast += truth.east[index]
        truthNorth += truth.north[index]
        stationary += truth.speed[index] == 0.0
        val window = (SyntheticTrack.TURN_WINDOW_SECONDS * TRUTH_STEPS_PER_SECOND).toInt()
        nearTurn += (max(0, index - window)..min(truth.onArc.size - 1, index + window)).any { truth.onArc[it] }
    }

    /**
     * One axis of the slow error: `x'' = -2 w x' - w^2 x + noise`, critically damped, stationary sigma
     * as given; indoors `w` = 1/[INDOOR_TIME_CONSTANT] s (a velocity sigma of sigma / 100 s, so 1 s steps
     * of a few centimetres), outdoors 1/[OUTDOOR_TIME_CONSTANT] s.
     */
    private class SmoothError {
        var position = 0.0
        private var velocity = 0.0

        fun advance(
            random: Random,
            indoor: Boolean,
            sigma: Double,
        ) {
            val omega = 1.0 / if (indoor) INDOOR_TIME_CONSTANT else OUTDOOR_TIME_CONSTANT
            val drive = sqrt(4.0 * omega * omega * omega) * sigma
            velocity += -2.0 * omega * velocity - omega * omega * position + drive * random.nextGaussian()
            position += velocity
        }
    }

    private companion object {
        const val INDOOR_SIGMA_EAST = 5.0
        const val INDOOR_SIGMA_NORTH = 7.0
        const val OUTDOOR_SIGMA = 2.5
        const val INDOOR_TIME_CONSTANT = 100.0
        const val OUTDOOR_TIME_CONSTANT = 25.0
        const val WHITE_SIGMA = 0.2
        const val INDOOR_WHITE_SIGMA = 0.02
        const val INDOOR_ACCURACY = 3.0
        const val STILL_BIAS = 0.072
        const val STILL_BIAS_STEP = 0.003
        const val STILL_ZERO_SHARE = 0.03
        const val STILL_SPIKE_SHARE = 0.004
        const val STILL_MAX_SPEED = 0.235
        const val COURSE_MIN_SPEED = 0.1
        const val QUIET_SPEED = 0.1
        const val QUIET_SPEED_SIGMA = 0.03
        const val QUIET_MIN_SPEED = 0.02
        const val QUIET_BEARING_SIGMA_DEG = 15.0
        const val SLOW_DELIVERY_MAX_SPEED = 2.5
        const val SUB_SECOND_JITTER_METERS = 0.05
        const val NULL_EXTRA_ACCURACY = 13.2f
        const val DIP_START_PROBABILITY = 0.045
        const val HELD_SHARE = 0.7
        val DIP_SECONDS = intArrayOf(1, 1, 2, 2, 2, 3, 3, 4, 6, 8, 11)
    }
}
