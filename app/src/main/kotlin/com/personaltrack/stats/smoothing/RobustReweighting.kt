package com.personaltrack.stats.smoothing

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Iteratively reweighted least squares step of [RobustTrackSmoother]: from the residuals of every
 * measurement against the smoothed state of the previous pass, new weights that divide the nominal
 * measurement variance of the next pass. Nothing is ever dropped: an outlier keeps a (tiny) weight,
 * so a fix that only *looked* like an outlier under a bad first estimate recovers its influence as
 * soon as the estimate moves toward it.
 *
 * Residuals are normalised by the *nominal* sigma (not the reweighted one), which is what makes the
 * iteration the fixed point of an M-estimator: minimise `sum rho(residual / sigma)` plus the
 * process-model terms, with `rho` Huber or Cauchy (see [Kernel]).
 *
 * Velocity residuals are reweighted too: once Doppler is trusted to shape turns, one glitched
 * reading (a bearing flipped at a standstill, a zero speed at full pace) would otherwise bend the
 * track with the full confidence of a good one.
 */
internal object RobustReweighting {
    enum class Kernel {
        /** `w = 1` up to the threshold, `threshold / r` beyond: convex, bounded influence. */
        HUBER,

        /** `w = 1 / (1 + (r / c)^2)`: redescending, a gross outlier's influence goes to zero. */
        CAUCHY,
    }

    fun weight(
        kernel: Kernel,
        normalizedResidual: Double,
    ): Double {
        val w =
            when (kernel) {
                Kernel.HUBER ->
                    if (normalizedResidual <= SmoothingModel.HUBER_THRESHOLD) 1.0 else SmoothingModel.HUBER_THRESHOLD / normalizedResidual
                Kernel.CAUCHY -> {
                    val ratio = normalizedResidual / SmoothingModel.CAUCHY_SCALE
                    1.0 / (1.0 + ratio * ratio)
                }
            }
        return if (w.isFinite()) max(w, SmoothingModel.MIN_WEIGHT) else SmoothingModel.MIN_WEIGHT
    }

    /** Rewrites [RunInputs.positionWeight] and [RunInputs.velocityWeight] from the smoothed [state]. */
    fun reweight(
        inputs: RunInputs,
        state: DoubleArray,
        kernel: Kernel,
    ) {
        val stride = ConstantVelocityRts.STATE
        for (k in 0 until inputs.length) {
            val base = k * stride
            val positionResidual = hypot(inputs.east[k] - state[base], inputs.north[k] - state[base + 2])
            inputs.positionWeight[k] = weight(kernel, positionResidual / sqrt(inputs.positionVariance[k]))
            val velocityResidual = velocityResidual(inputs, k, state[base + 1], state[base + 3])
            inputs.velocityWeight[k] = if (velocityResidual.isNaN()) 1.0 else weight(kernel, velocityResidual)
        }
    }

    /** Normalised velocity residual, mirroring the measurement model the forward pass applied. */
    private fun velocityResidual(
        inputs: RunInputs,
        k: Int,
        velocityEast: Double,
        velocityNorth: Double,
    ): Double {
        val speed = inputs.speed[k]
        return when (inputs.velocityKind[k]) {
            RunInputs.VELOCITY_DOPPLER -> {
                val along = velocityEast * inputs.alongEast[k] + velocityNorth * inputs.alongNorth[k]
                val cross = velocityEast * inputs.alongNorth[k] - velocityNorth * inputs.alongEast[k]
                hypot((speed - along) / sqrt(inputs.speedVariance[k]), cross / sqrt(inputs.crossVariance[k]))
            }
            RunInputs.VELOCITY_SPEED_ONLY -> {
                val norm = hypot(velocityEast, velocityNorth)
                if (norm >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS) {
                    abs(speed - norm) / sqrt(inputs.speedVariance[k])
                } else {
                    norm / sqrt(speed * speed / 2.0 + inputs.speedVariance[k])
                }
            }
            else -> Double.NaN
        }
    }
}
