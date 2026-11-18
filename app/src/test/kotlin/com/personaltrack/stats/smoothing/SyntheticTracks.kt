package com.personaltrack.stats.smoothing

import com.personaltrack.core.LocalPlane
import com.personaltrack.data.db.TrackPointEntity
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Route geometry: straights and constant-radius arcs, each with the speed it is travelled at. */
internal sealed class Piece {
    abstract val length: Double
    abstract val speed: Double
}

internal class Straight(override val length: Double, override val speed: Double) : Piece()

/** Positive [angleDeg] turns right (clockwise heading), negative left. */
internal class Arc(val radius: Double, val angleDeg: Double, override val speed: Double) : Piece() {
    override val length: Double get() = radius * abs(angleDeg) * PI / 180.0
}

internal class Pose(val east: Double, val north: Double, val heading: Double, val onArc: Boolean, val targetSpeed: Double)

/**
 * Deterministic synthetic GPS scenario. Truth is simulated at 10 Hz (speed follows the route's
 * per-piece speeds with anticipation of the next piece, bounded acceleration and braking, and stops
 * at [stops]); fixes are drawn every [intervalSeconds] with:
 * - per-axis error `sigma(t) * (sqrt(c) * AR1(tau 30 s) + sqrt(1 - c) * white)`, c =
 *   [correlatedShare] (0.4 by default: the time correlation real fused fixes have), sigma(t)
 *   wandering in [sigmaRange] (3-5 m, open sky);
 * - reported accuracy `1.5 * sigma(t)` with 15 % log-normal jitter (Android's 68 % radius, correlated
 *   with the true error level);
 * - a share [outlierProbability] of fixes in multipath excursions of 30-80 m (bursts of 1-3 fixes
 *   at 1 s), whose accuracy grows only 1.5-3x (optimistic, as real multipath is);
 * - Doppler velocity vector = truth + isotropic [dopplerSigma] noise, reported as speed and bearing
 *   (plus 3 deg heading noise; no bearing under 0.5 m/s), with a speed accuracy of about [dopplerSigma];
 * - no fixes at all inside [gapSeconds].
 */
internal class Scenario(
    val name: String,
    val pieces: List<Piece>,
    val durationSeconds: Int,
    val intervalSeconds: Int,
    val dopplerSigma: Double,
    val seed: Long,
    val stops: List<ClosedFloatingPointRange<Double>> = emptyList(),
    val gapSeconds: ClosedFloatingPointRange<Double>? = null,
    val outlierProbability: Double = 0.02,
    val sigmaRange: ClosedFloatingPointRange<Double> = 3.0..5.0,
    /** Share of the position error variance that is time-correlated (AR(1), tau 30 s). */
    val correlatedShare: Double = 0.4,
    /** What the device reports as the bearing, wherever it reports one ([BearingFault]). */
    val bearingFault: BearingFault = BearingFault.NONE,
    /** More seconds without any fix, on top of [gapSeconds]. */
    val extraGaps: List<ClosedFloatingPointRange<Double>> = emptyList(),
    /** Fixes the scenario corrupts after drawing them ([FixEdit]). */
    val edits: List<FixEdit> = emptyList(),
    /**
     * The fixes are a trip as an older recorder stored it, not a delivery stream: the bench presents
     * them as stored instead of replaying them through the current recorder, and they carry no
     * bearing and no speed accuracy (as before 0.21).
     */
    val prerecorded: Boolean = false,
    /** For [prerecorded] fixes: a new `segment` after every gap longer than this (the old recorder's
     *  break rule); null keeps one segment. */
    val segmentGapSeconds: Int? = null,
    /** Draw the fixes with the fused-provider-like error model ([FlpProfile], `FlpLikeTracks.kt`) instead
     *  of the harsh one above; null keeps the harsh model. */
    val flp: FlpProfile? = null,
    /** The recorder's auto-pause setting the bench replays the scenario with. */
    val autoPause: Boolean = true,
) {
    /** No fix at all at [second] ([gapSeconds], [extraGaps]). */
    fun isSilent(second: Int): Boolean = gapSeconds?.contains(second.toDouble()) == true || extraGaps.any { second.toDouble() in it }
}

/** The fix of [second] moved by ([east], [north]) metres, reported with [accuracy], [speed] and [speedAccuracy]
 *  when given; [noSpeed] drops its speed and speed accuracy, [bearing] replaces its reported bearing (the FLP-like
 *  model only). */
internal class FixEdit(
    val second: Int,
    val east: Double,
    val north: Double,
    val accuracy: Double? = null,
    val speed: Double? = null,
    val speedAccuracy: Double? = null,
    val noSpeed: Boolean = false,
    val bearing: Double? = null,
)

/**
 * A device whose bearing does not measure the direction of travel, while its speed and positions are
 * fine: the Android emulator's `geo fix` sends 0 (north) with every non-zero speed; some chipsets
 * freeze the last heading or report a default.
 */
internal enum class BearingFault {
    NONE,

    /** 0 deg on every fix that carries a bearing. */
    ZERO,

    /** The first reported bearing, repeated on every later fix. */
    FROZEN,

    /** Uniform in [0, 360), independent of the motion. */
    RANDOM,
}

internal class SyntheticTrack(
    val scenario: Scenario,
    val fixes: List<TrackPointEntity>,
    val truthEast: DoubleArray,
    val truthNorth: DoubleArray,
    /** Truth speed was zero at this fix. */
    val stationary: BooleanArray,
    /** Within [TURN_WINDOW_SECONDS] of a point where the truth was on an arc. */
    val nearTurn: BooleanArray,
    val outlier: BooleanArray,
    /** Truth path length between the first and last fix times. */
    val truthLength: Double,
    val denseEast: DoubleArray,
    val denseNorth: DoubleArray,
    /** Time the truth spent moving between the first and last fix times. */
    val truthMovingMillis: Long,
) {
    companion object {
        const val TURN_WINDOW_SECONDS = 5.0
    }
}

internal val TEST_PLANE = LocalPlane(45.0, 5.0)

/** The routes the evaluations replay: a walk with sharp corners, a bike loop, a car with a 30 m
 *  roundabout (270 degrees) and a tight corner. */
internal object SyntheticRoutes {
    val walk =
        listOf(
            Straight(250.0, 1.3),
            Arc(4.0, 90.0, 1.1),
            Straight(180.0, 1.3),
            Arc(4.0, -90.0, 1.1),
            Straight(220.0, 1.3),
            Arc(25.0, 180.0, 1.3),
            Straight(200.0, 1.3),
            Arc(4.0, 90.0, 1.1),
            Straight(600.0, 1.3),
        )

    fun slow(route: List<Piece>) =
        route.map {
            when (it) {
                is Straight -> Straight(it.length, 0.8)
                is Arc -> Arc(it.radius, it.angleDeg, 0.7)
            }
        }

    val bike =
        listOf(
            Straight(400.0, 5.0),
            Arc(8.0, 90.0, 4.0),
            Straight(300.0, 5.0),
            Arc(8.0, -90.0, 4.0),
            Straight(350.0, 5.0),
            Arc(8.0, 90.0, 4.0),
            Straight(250.0, 5.0),
            Arc(40.0, -120.0, 5.0),
            Straight(1_500.0, 5.0),
        )

    val car =
        listOf(
            Straight(1_200.0, 15.0),
            Arc(30.0, -270.0, 10.0),
            Straight(1_500.0, 15.0),
            Arc(15.0, 90.0, 8.0),
            Straight(1_500.0, 15.0),
            Arc(200.0, -60.0, 15.0),
            Straight(3_000.0, 15.0),
        )

    val minuteStops = listOf(150.0..210.0, 390.0..450.0, 630.0..690.0, 870.0..930.0)

    /**
     * The emulator smoke route (`gen-car-route.py` of the emulator tooling) at 10 m/s: right-angle
     * street corners (east, south, west), a full turn of a 40 m roundabout (about 4 fixes per loop at
     * 7 s), then north and east. Corners are 8 m arcs taken at 6 m/s.
     */
    val urbanCar =
        listOf(
            Straight(342.0, 10.0),
            Arc(8.0, 90.0, 6.0),
            Straight(264.0, 10.0),
            Arc(8.0, 90.0, 6.0),
            Straight(242.0, 10.0),
            Arc(40.0, -360.0, 10.0),
            Arc(8.0, 90.0, 6.0),
            Straight(164.0, 10.0),
            Arc(8.0, 90.0, 6.0),
            Straight(300.0, 10.0),
        )
}

private const val STEPS_PER_SECOND = 10
private const val ACCELERATION = 1.5
private const val BRAKING = 1.5
private const val STOP_BRAKING = 3.0

internal fun poseAt(
    pieces: List<Piece>,
    distance: Double,
): Pose {
    var east = 0.0
    var north = 0.0
    var heading = 0.0
    var remaining = distance
    for ((index, piece) in pieces.withIndex()) {
        val travelled = min(remaining, piece.length)
        when (piece) {
            is Straight -> {
                east += travelled * sin(heading)
                north += travelled * cos(heading)
            }
            is Arc -> {
                val curvature = (if (piece.angleDeg >= 0) 1.0 else -1.0) / piece.radius
                val end = heading + curvature * travelled
                east += (cos(heading) - cos(end)) / curvature
                north += (sin(end) - sin(heading)) / curvature
                heading = end
            }
        }
        if (remaining <= piece.length) {
            val next = pieces.getOrNull(index + 1)
            val toNext = piece.length - remaining
            val anticipated = if (next == null) piece.speed else sqrt(next.speed * next.speed + 2.0 * BRAKING * toNext)
            return Pose(east, north, heading, piece is Arc && remaining < piece.length, min(piece.speed, anticipated))
        }
        remaining -= piece.length
    }
    val lastSpeed = pieces.last().speed
    return Pose(east + remaining * sin(heading), north + remaining * cos(heading), heading, false, lastSpeed)
}

internal fun generate(scenario: Scenario): SyntheticTrack {
    val random = Random(scenario.seed)
    val steps = scenario.durationSeconds * STEPS_PER_SECOND
    val dt = 1.0 / STEPS_PER_SECOND
    val denseEast = DoubleArray(steps + 1)
    val denseNorth = DoubleArray(steps + 1)
    val denseSpeed = DoubleArray(steps + 1)
    val denseHeading = DoubleArray(steps + 1)
    val denseArc = BooleanArray(steps + 1)
    var distance = 0.0
    var speed = 0.0
    for (k in 0..steps) {
        val t = k * dt
        val pose = poseAt(scenario.pieces, distance)
        denseEast[k] = pose.east
        denseNorth[k] = pose.north
        denseSpeed[k] = speed
        denseHeading[k] = pose.heading
        denseArc[k] = pose.onArc
        val stopped = scenario.stops.any { t in it }
        val target = if (stopped) 0.0 else pose.targetSpeed
        val change = (target - speed).coerceIn(-(if (stopped) STOP_BRAKING else BRAKING) * dt, ACCELERATION * dt)
        speed = max(0.0, speed + change)
        distance += speed * dt
    }
    val dense = DenseTruth(denseEast, denseNorth, denseSpeed, denseHeading, denseArc)
    return scenario.flp?.let { FlpFixes(scenario, it, random, dense).draw() }
        ?: drawFixes(scenario, random, denseEast, denseNorth, denseSpeed, denseHeading, denseArc)
}

private fun drawFixes(
    scenario: Scenario,
    random: Random,
    denseEast: DoubleArray,
    denseNorth: DoubleArray,
    denseSpeed: DoubleArray,
    denseHeading: DoubleArray,
    denseArc: BooleanArray,
): SyntheticTrack {
    val noise = CorrelatedNoise(random, scenario)
    val fixes = ArrayList<TrackPointEntity>()
    val truthEast = ArrayList<Double>()
    val truthNorth = ArrayList<Double>()
    val stationary = ArrayList<Boolean>()
    val nearTurn = ArrayList<Boolean>()
    val outlier = ArrayList<Boolean>()
    val turnWindow = (SyntheticTrack.TURN_WINDOW_SECONDS * STEPS_PER_SECOND).toInt()
    var first = -1
    var last = -1
    val bearingFault = FaultyBearing(scenario)
    for (second in 0..scenario.durationSeconds) {
        noise.advanceOneSecond(second)
        if (second % scenario.intervalSeconds != 0) continue
        if (scenario.isSilent(second)) continue
        val k = second * STEPS_PER_SECOND
        if (first < 0) first = k
        last = k
        val error = noise.draw()
        val velocityEast = denseSpeed[k] * sin(denseHeading[k]) + scenario.dopplerSigma * random.nextGaussian()
        val velocityNorth = denseSpeed[k] * cos(denseHeading[k]) + scenario.dopplerSigma * random.nextGaussian()
        val measuredSpeed = hypot(velocityEast, velocityNorth)
        val bearing =
            if (measuredSpeed >= 0.5) {
                val degrees = Math.toDegrees(atan2(velocityEast, velocityNorth)) + 3.0 * random.nextGaussian()
                ((degrees % 360.0) + 360.0) % 360.0
            } else {
                null
            }?.let(bearingFault::reported)
        val speedAccuracy = (scenario.dopplerSigma * (0.8 + 0.45 * random.nextDouble())).toFloat()
        val edit = scenario.edits.firstOrNull { it.second == second }
        fixes +=
            TrackPointEntity(
                tripId = 1L,
                ts = BASE_TS + second * 1_000L,
                lat = TEST_PLANE.latFromNorth(denseNorth[k] + error.north + (edit?.north ?: 0.0)),
                lon = TEST_PLANE.lonFromEast(denseEast[k] + error.east + (edit?.east ?: 0.0)),
                accuracyMeters = (edit?.accuracy ?: error.accuracy).toFloat(),
                speedMps = (edit?.speed ?: measuredSpeed).toFloat(),
                speedAccuracyMps = (edit?.speedAccuracy?.toFloat() ?: speedAccuracy).takeUnless { scenario.prerecorded },
                bearingDeg = if (scenario.prerecorded || edit?.speed != null) null else bearing?.toFloat(),
            )
        truthEast += denseEast[k]
        truthNorth += denseNorth[k]
        stationary += denseSpeed[k] == 0.0
        nearTurn += (max(0, k - turnWindow)..min(denseArc.size - 1, k + turnWindow)).any { denseArc[it] }
        outlier += error.outlier
    }
    scenario.segmentGapSeconds?.let { splitSegments(fixes, it) }
    var truthLength = 0.0
    for (k in first + 1..last) truthLength += hypot(denseEast[k] - denseEast[k - 1], denseNorth[k] - denseNorth[k - 1])
    val movingSteps = (first until last).count { denseSpeed[it] > 0.0 }
    return SyntheticTrack(
        scenario,
        fixes,
        truthEast.toDoubleArray(),
        truthNorth.toDoubleArray(),
        stationary.toBooleanArray(),
        nearTurn.toBooleanArray(),
        outlier.toBooleanArray(),
        truthLength,
        denseEast,
        denseNorth,
        movingSteps * 1_000L / STEPS_PER_SECOND,
    )
}

/** A new `segment` after every gap of [fixes] longer than [gapSeconds] (an old recorder's break rule). */
private fun splitSegments(
    fixes: MutableList<TrackPointEntity>,
    gapSeconds: Int,
) {
    var segment = 0
    for (i in 1 until fixes.size) {
        if (fixes[i].ts - fixes[i - 1].ts > gapSeconds * 1_000L) segment++
        fixes[i] = fixes[i].copy(segment = segment)
    }
}

internal const val BASE_TS = 1_700_000_000_000L

/** The truth [generate] simulates at [STEPS_PER_SECOND] Hz, before any fix is drawn. */
internal class DenseTruth(
    val east: DoubleArray,
    val north: DoubleArray,
    val speed: DoubleArray,
    val heading: DoubleArray,
    val onArc: BooleanArray,
)

internal const val TRUTH_STEPS_PER_SECOND = STEPS_PER_SECOND

/** The bearing a device with [Scenario.bearingFault] reports instead of the one it measured. */
private class FaultyBearing(private val scenario: Scenario) {
    // Its own stream, so that every fault variant of a scenario draws the very same positions.
    private val random = Random(scenario.seed + 1)
    private var frozen: Double? = null

    fun reported(measured: Double): Double =
        when (scenario.bearingFault) {
            BearingFault.NONE -> measured
            BearingFault.ZERO -> 0.0
            BearingFault.FROZEN -> frozen ?: measured.also { frozen = it }
            BearingFault.RANDOM -> 360.0 * random.nextDouble()
        }
}

/** Error process of [Scenario]: AR(1) + white per axis, sigma wandering in its range, outliers. */
private class CorrelatedNoise(private val random: Random, private val scenario: Scenario) {
    class Draw(val east: Double, val north: Double, val accuracy: Double, val outlier: Boolean)

    private val decay = exp(-1.0 / CORRELATION_SECONDS)
    private val phase = random.nextDouble() * 2.0 * PI
    private var correlatedEast = random.nextGaussian()
    private var correlatedNorth = random.nextGaussian()
    private var sigma = 4.0
    private var outlierLeft = 0
    private var outlierEast = 0.0
    private var outlierNorth = 0.0
    private var outlierAccuracyFactor = 1.0

    fun advanceOneSecond(second: Int) {
        val innovation = sqrt(1.0 - decay * decay)
        correlatedEast = decay * correlatedEast + innovation * random.nextGaussian()
        correlatedNorth = decay * correlatedNorth + innovation * random.nextGaussian()
        val mid = (scenario.sigmaRange.start + scenario.sigmaRange.endInclusive) / 2.0
        val half = (scenario.sigmaRange.endInclusive - scenario.sigmaRange.start) / 2.0
        sigma = mid + half * sin(2.0 * PI * second / SIGMA_PERIOD_SECONDS + phase)
    }

    fun draw(): Draw {
        val white = sqrt(1.0 - scenario.correlatedShare)
        val correlated = sqrt(scenario.correlatedShare)
        var east = sigma * (correlated * correlatedEast + white * random.nextGaussian())
        var north = sigma * (correlated * correlatedNorth + white * random.nextGaussian())
        var accuracy = 1.5 * sigma * exp(0.15 * random.nextGaussian())
        val burst = scenario.intervalSeconds == 1
        // Bursts of 1-3 fixes at 1 s (mean 2), single fixes at sparser cadences: either way the
        // share of outlier fixes is outlierProbability.
        val startProbability = if (burst) scenario.outlierProbability / 2.0 else scenario.outlierProbability
        if (outlierLeft <= 0 && random.nextDouble() < startProbability) {
            outlierLeft = if (burst) 1 + random.nextInt(3) else 1
            val angle = random.nextDouble() * 2.0 * PI
            val magnitude = 30.0 + 50.0 * random.nextDouble()
            outlierEast = magnitude * sin(angle)
            outlierNorth = magnitude * cos(angle)
            outlierAccuracyFactor = 1.5 + 1.5 * random.nextDouble()
        }
        val isOutlier = outlierLeft > 0
        if (isOutlier) {
            east += outlierEast
            north += outlierNorth
            accuracy *= outlierAccuracyFactor
            outlierLeft--
        }
        return Draw(east, north, accuracy, isOutlier)
    }

    companion object {
        const val CORRELATION_SECONDS = 30.0
        const val SIGMA_PERIOD_SECONDS = 600.0
    }
}
