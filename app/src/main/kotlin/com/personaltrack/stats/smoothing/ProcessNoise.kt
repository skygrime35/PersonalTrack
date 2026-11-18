package com.personaltrack.stats.smoothing

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Per-step acceleration power spectral density `q` of the constant-velocity model, written into
 * [RunInputs.processNoise] (the step *into* point `k`). Three terms, the largest wins:
 *
 * 1. **Regime** from the highest Doppler speed around the point (walk / cycle / drive, see
 *    [SmoothingModel.WALK_ACCELERATION_SIGMA]). A max over a window, so braking into a turn keeps the
 *    dynamics of the regime around it.
 * 2. **Measured manoeuvre**: when the Doppler velocity changed between two fixes by more than its
 *    own noise explains, and the change persists, `q` is raised so the step can produce it
 *    ([SmoothingModel.MANEUVER_Q_SCALE]). This is what lets a 7 s cadence follow a roundabout or a
 *    90 degree corner that a single regime sigma would call a 3-sigma event, while straights keep
 *    the regime's smoothing. It fails safe: a reading that fools the persistence check only loosens
 *    the model locally, it never bends the track.
 * 3. **Stillness** (from the second pass on): where the previous pass's smoothed speed stays under
 *    [SmoothingModel.STILL_MAX_SPEED_MPS] over the whole window, the regime sigma drops to
 *    [SmoothingModel.STILL_ACCELERATION_SIGMA]. Together with the zero-velocity update this pins a
 *    stop to the average of its fixes instead of letting it wander with their noise. The window
 *    keeps the higher regime on both edges of the stop, so the start of motion is never stiffened.
 *    A stationary bridge ([RunInputs.stationaryBridge]) and a stop the Doppler reports throughout the
 *    window ([RunInputs.dopplerStill]) are still from the first pass: the first-pass test cannot see a
 *    stop whose fixes wander 20-60 m at an optimistic 3-8 m accuracy (they read as motion), the Doppler
 *    can. Between two points of a long stillness ([RunInputs.longStill]) the process noise is near zero
 *    ([SmoothingModel.LONG_STILL_ACCELERATION_SIGMA]): the stop is one position.
 */
internal object ProcessNoise {
    /** Computes the regime and manoeuvre terms from the measurements already in [inputs]. */
    fun load(inputs: RunInputs) {
        val half = SmoothingModel.REGIME_HALF_WINDOW_POINTS
        val length = inputs.length
        for (k in 0 until length) {
            var fastest = -1.0
            for (j in max(0, k - half)..min(length - 1, k + half)) {
                if (inputs.velocityKind[j] != RunInputs.VELOCITY_NONE && inputs.speed[j] > fastest) fastest = inputs.speed[j]
                // A walk the positions show ([RunInputs.positionWalk]) has no reading left: its regime is the speed of its
                // fixes (walking for a walk the Doppler missed, faster for a drive away under a frozen Doppler).
                if (inputs.positionWalk[j]) fastest = max(fastest, positionSpeed(inputs, j))
            }
            inputs.regimeSigma[k] =
                when {
                    fastest < 0.0 -> SmoothingModel.DEFAULT_ACCELERATION_SIGMA
                    fastest < SmoothingModel.WALK_MAX_SPEED_MPS -> SmoothingModel.WALK_ACCELERATION_SIGMA
                    fastest < SmoothingModel.CYCLE_MAX_SPEED_MPS -> SmoothingModel.CYCLE_ACCELERATION_SIGMA
                    else -> SmoothingModel.DRIVE_ACCELERATION_SIGMA
                }
        }
        inputs.maneuverNoise[0] = 0.0
        for (k in 1 until length) inputs.maneuverNoise[k] = maneuverNoise(inputs, k)
        write(inputs, null)
    }

    /** Speed of the fixes over the step into [j], over at least a second ([PositionWalks] judges steps the same way). */
    private fun positionSpeed(
        inputs: RunInputs,
        j: Int,
    ): Double {
        if (j == 0) return 0.0
        val meters = hypot(inputs.east[j] - inputs.east[j - 1], inputs.north[j] - inputs.north[j - 1])
        return meters / max(inputs.stepSeconds[j], 1.0)
    }

    /** Recomputes [RunInputs.processNoise] with the stillness term from the [smoothed] state. */
    fun refine(
        inputs: RunInputs,
        smoothed: DoubleArray,
    ) = write(inputs, smoothed)

    private fun write(
        inputs: RunInputs,
        smoothed: DoubleArray?,
    ) {
        val length = inputs.length
        val half = SmoothingModel.REGIME_HALF_WINDOW_POINTS
        var previousSigma = 0.0
        for (k in 0 until length) {
            var sigma = inputs.regimeSigma[k]
            val first = max(0, k - half)
            val last = min(length - 1, k + half)
            if (inputs.dopplerStill[k] || (smoothed != null && isStill(smoothed, first, last))) {
                sigma = SmoothingModel.STILL_ACCELERATION_SIGMA
            }
            if (k > 0 && inputs.longStill[k - 1] && inputs.longStill[k]) {
                inputs.processNoise[k] = LONG_STILL_NOISE
            } else if (k > 0) {
                val regime = if (inputs.stationaryBridge[k]) SmoothingModel.STILL_ACCELERATION_SIGMA else max(previousSigma, sigma)
                inputs.processNoise[k] = max(regime * regime, inputs.maneuverNoise[k])
            }
            previousSigma = sigma
        }
        inputs.processNoise[0] = 0.0
    }

    private const val LONG_STILL_NOISE = SmoothingModel.LONG_STILL_ACCELERATION_SIGMA * SmoothingModel.LONG_STILL_ACCELERATION_SIGMA

    private fun isStill(
        smoothed: DoubleArray,
        first: Int,
        last: Int,
    ): Boolean {
        val stride = ConstantVelocityRts.STATE
        for (j in first..last) {
            if (hypot(smoothed[j * stride + 1], smoothed[j * stride + 3]) >= SmoothingModel.STILL_MAX_SPEED_MPS) return false
        }
        return true
    }

    /**
     * `scale * excess^2 / dt` for the step into [k] (term 2 of the class doc), 0 when Doppler cannot
     * tell. The change must *persist*: it is the smallest of `v[k] - v[k-1]`, `v[k+1] - v[k-1]` and
     * `v[k] - v[k-2]`, so a single glitched reading (which differs from both neighbours while they
     * agree with each other) raises nothing, whereas a real turn, which stays turned, does.
     */
    private fun maneuverNoise(
        inputs: RunInputs,
        k: Int,
    ): Double {
        var excess = excessChange(inputs, k - 1, k)
        if (!(excess > 0.0)) return 0.0
        if (k + 1 < inputs.length) excess = minKnown(excess, excessChange(inputs, k - 1, k + 1))
        if (k >= 2) excess = minKnown(excess, excessChange(inputs, k - 2, k))
        return if (excess > 0.0) SmoothingModel.MANEUVER_Q_SCALE * excess * excess / inputs.stepSeconds[k] else 0.0
    }

    private fun minKnown(
        current: Double,
        candidate: Double,
    ): Double = if (candidate.isNaN()) current else min(current, candidate)

    /** Doppler velocity change from [a] to [b] beyond its noise threshold; NaN when either has no speed. */
    private fun excessChange(
        inputs: RunInputs,
        a: Int,
        b: Int,
    ): Double {
        val kind = inputs.velocityKind[b]
        val previousKind = inputs.velocityKind[a]
        if (kind == RunInputs.VELOCITY_NONE || previousKind == RunInputs.VELOCITY_NONE) return Double.NaN
        val change: Double
        val noiseVariance: Double
        if (kind == RunInputs.VELOCITY_DOPPLER && previousKind == RunInputs.VELOCITY_DOPPLER) {
            change =
                hypot(
                    inputs.speed[b] * inputs.alongEast[b] - inputs.speed[a] * inputs.alongEast[a],
                    inputs.speed[b] * inputs.alongNorth[b] - inputs.speed[a] * inputs.alongNorth[a],
                )
            noiseVariance = inputs.speedVariance[b] + inputs.crossVariance[b] + inputs.speedVariance[a] + inputs.crossVariance[a]
        } else {
            // Without both bearings only the change of magnitude is known: a lower bound.
            change = abs(inputs.speed[b] - inputs.speed[a])
            noiseVariance = inputs.speedVariance[b] + inputs.speedVariance[a]
        }
        return change - SmoothingModel.MANEUVER_NOISE_FACTOR * sqrt(noiseVariance)
    }
}
