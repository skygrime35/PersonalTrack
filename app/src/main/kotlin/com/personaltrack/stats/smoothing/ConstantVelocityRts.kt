package com.personaltrack.stats.smoothing

import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Forward Kalman filter and Rauch-Tung-Striebel backward pass of a 2D constant-velocity model,
 * state `[east, eastVelocity, north, northVelocity]`, over the flat arrays of a [RunInputs].
 *
 * **Why a full 4x4 state rather than two independent axes.** Position noise is isotropic, but the
 * Doppler velocity is not: its along-track (speed) and cross-track (bearing) errors differ, and the
 * speed-only constraint acts on the velocity *magnitude*. Both couple east and north through the
 * direction of motion, so decoupled axes would be an approximation exactly where the velocity
 * matters most (turns). The coupling costs nothing in structure, though: every measurement here is
 * diagonal in some known frame (position in east/north, Doppler in along/cross-track), so it is
 * applied as a sequence of exact scalar updates, with no matrix inversion in the forward pass.
 *
 * **Backward pass without forming the gain.** The RTS correction `C (x_s[k+1] - x_p[k+1])` with
 * `C = P_f[k] F^T P_p[k+1]^-1` is evaluated right to left: one 4x4 Cholesky solve of `P_p[k+1]`,
 * one `F^T` product, one `P_f[k]` product. The smoothed covariance is never needed (residuals are
 * normalised by the nominal measurement sigmas), so it is never computed.
 *
 * Matrices are row-major `DoubleArray(16)` slices. Per point only the filtered state and
 * covariance and the smoothed state are kept (24 doubles); every buffer is allocated once, at
 * capacity.
 */
internal class ConstantVelocityRts(capacity: Int) {
    private val filtered = DoubleArray(capacity * STATE)
    private val filteredCov = DoubleArray(capacity * COV)

    /** Smoothed state per point, and the linearisation point of the next forward pass. */
    val smoothed = DoubleArray(capacity * STATE)

    private val x = DoubleArray(STATE)
    private val p = DoubleArray(COV)
    private val predictedCov = DoubleArray(COV)
    private val ph = DoubleArray(STATE)
    private val cholesky = DoubleArray(COV)
    private val solution = DoubleArray(STATE)

    /**
     * Forward filter over the run. [linearizeOnSmoothed] selects the linearisation point of the
     * speed-only constraint: the filter's own prediction on the first pass (an EKF), the previous
     * pass's smoothed velocity afterwards (an iterated extended smoother).
     */
    fun forward(
        inputs: RunInputs,
        linearizeOnSmoothed: Boolean,
    ) {
        for (k in 0 until inputs.length) {
            if (k == 0) initialize(inputs) else predict(x, p, inputs.stepSeconds[k], inputs.processNoise[k])
            val positionVariance = inputs.positionVariance[k] * inputs.correlationInflation[k] / inputs.positionWeight[k]
            scalarUpdate(1.0, 0.0, 0.0, 0.0, inputs.east[k], positionVariance)
            scalarUpdate(0.0, 0.0, 1.0, 0.0, inputs.north[k], positionVariance)
            when (inputs.velocityKind[k]) {
                RunInputs.VELOCITY_DOPPLER -> dopplerUpdate(inputs, k)
                RunInputs.VELOCITY_SPEED_ONLY -> speedOnlyUpdate(inputs, k, linearizeOnSmoothed)
            }
            System.arraycopy(x, 0, filtered, k * STATE, STATE)
            System.arraycopy(p, 0, filteredCov, k * COV, COV)
        }
    }

    /**
     * RTS recursion into [smoothed], from the last point backwards. The prediction of step
     * `k -> k + 1` is recomputed from the filtered state rather than stored: 20 fewer doubles per
     * point for about 40 flops.
     */
    fun backward(inputs: RunInputs) {
        val last = inputs.length - 1
        System.arraycopy(filtered, last * STATE, smoothed, last * STATE, STATE)
        for (k in last - 1 downTo 0) {
            val here = k * STATE
            val dt = inputs.stepSeconds[k + 1]
            System.arraycopy(filtered, here, x, 0, STATE)
            System.arraycopy(filteredCov, k * COV, predictedCov, 0, COV)
            predict(x, predictedCov, dt, inputs.processNoise[k + 1])
            for (i in 0 until STATE) solution[i] = smoothed[here + STATE + i] - x[i]
            if (!choleskySolve(predictedCov, solution)) {
                System.arraycopy(filtered, here, smoothed, here, STATE)
                continue
            }
            // F^T y, F being the constant-velocity transition of the step k -> k + 1.
            val g0 = solution[0]
            val g1 = dt * solution[0] + solution[1]
            val g2 = solution[2]
            val g3 = dt * solution[2] + solution[3]
            val cov = k * COV
            for (i in 0 until STATE) {
                val row = cov + i * STATE
                smoothed[here + i] = filtered[here + i] +
                    filteredCov[row] * g0 + filteredCov[row + 1] * g1 + filteredCov[row + 2] * g2 + filteredCov[row + 3] * g3
            }
        }
    }

    private fun initialize(inputs: RunInputs) {
        x[0] = inputs.east[0]
        x[1] = 0.0
        x[2] = inputs.north[0]
        x[3] = 0.0
        p.fill(0.0)
        val speedVariance = SmoothingModel.INITIAL_SPEED_SIGMA_MPS * SmoothingModel.INITIAL_SPEED_SIGMA_MPS
        p[0] = SmoothingModel.INITIAL_POSITION_VARIANCE
        p[5] = speedVariance
        p[10] = SmoothingModel.INITIAL_POSITION_VARIANCE
        p[15] = speedVariance
    }

    /**
     * `x = F x`, `P = F P F^T + Q`. Continuous white-noise acceleration: `Q` per axis is
     * `q [[dt^3/3, dt^2/2], [dt^2/2, dt]]`, which scales correctly with the sampling interval (the
     * piecewise-constant variant overstates the position noise of a 7 s step twelvefold).
     */
    private fun predict(
        x: DoubleArray,
        p: DoubleArray,
        dt: Double,
        q: Double,
    ) {
        x[0] += dt * x[1]
        x[2] += dt * x[3]
        for (j in 0 until STATE) {
            p[j] += dt * p[STATE + j]
            p[2 * STATE + j] += dt * p[3 * STATE + j]
        }
        for (i in 0 until STATE) {
            val row = i * STATE
            p[row] += dt * p[row + 1]
            p[row + 2] += dt * p[row + 3]
        }
        val positionNoise = q * dt * dt * dt / 3.0
        val crossNoise = q * dt * dt / 2.0
        val velocityNoise = q * dt
        p[0] += positionNoise
        p[1] += crossNoise
        p[4] += crossNoise
        p[5] += velocityNoise
        p[10] += positionNoise
        p[11] += crossNoise
        p[14] += crossNoise
        p[15] += velocityNoise
    }

    /** Speed along the bearing, zero velocity across it: independent errors, two exact scalar updates, both variances
     *  scaled by [RunInputs.velocityInflation] (sub-second fixes only). */
    private fun dopplerUpdate(
        inputs: RunInputs,
        k: Int,
    ) {
        val weight = inputs.velocityWeight[k]
        val alongEast = inputs.alongEast[k]
        val alongNorth = inputs.alongNorth[k]
        val inflation = inputs.velocityInflation[k]
        scalarUpdate(0.0, alongEast, 0.0, alongNorth, inputs.speed[k], inputs.speedVariance[k] * inflation / weight)
        scalarUpdate(0.0, alongNorth, 0.0, -alongEast, 0.0, inputs.crossVariance[k] * inflation / weight)
    }

    /**
     * Speed with no usable bearing. Moving (linearisation speed at least
     * [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS]): `|v| = speed`, linearised along the estimated
     * direction, which leaves the direction free. Otherwise the reading is a ring of radius `speed`
     * around zero velocity whose direction is unknown; its moment-matched Gaussian is zero-mean with
     * per-axis variance `speed^2 / 2 + speedSigma^2` - the zero-velocity update that stops a
     * stationary receiver's noise from being integrated into drift.
     */
    private fun speedOnlyUpdate(
        inputs: RunInputs,
        k: Int,
        linearizeOnSmoothed: Boolean,
    ) {
        val velocityEast = if (linearizeOnSmoothed) smoothed[k * STATE + 1] else x[1]
        val velocityNorth = if (linearizeOnSmoothed) smoothed[k * STATE + 3] else x[3]
        val norm = hypot(velocityEast, velocityNorth)
        val weight = inputs.velocityWeight[k]
        val speed = inputs.speed[k]
        if (norm >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS) {
            scalarUpdate(0.0, velocityEast / norm, 0.0, velocityNorth / norm, speed, inputs.speedVariance[k] / weight)
        } else {
            val ringVariance = (speed * speed / 2.0 + inputs.speedVariance[k]) / weight
            scalarUpdate(0.0, 1.0, 0.0, 0.0, 0.0, ringVariance)
            scalarUpdate(0.0, 0.0, 0.0, 1.0, 0.0, ringVariance)
        }
    }

    /** Kalman update for one scalar measurement `z = h . x + noise(variance)`. */
    private fun scalarUpdate(
        h0: Double,
        h1: Double,
        h2: Double,
        h3: Double,
        z: Double,
        variance: Double,
    ) {
        for (i in 0 until STATE) {
            val row = i * STATE
            ph[i] = p[row] * h0 + p[row + 1] * h1 + p[row + 2] * h2 + p[row + 3] * h3
        }
        val innovationVariance = h0 * ph[0] + h1 * ph[1] + h2 * ph[2] + h3 * ph[3] + variance
        if (!(innovationVariance > 0.0) || !innovationVariance.isFinite()) return
        val innovation = z - (h0 * x[0] + h1 * x[1] + h2 * x[2] + h3 * x[3])
        for (i in 0 until STATE) {
            x[i] += ph[i] * innovation / innovationVariance
            val row = i * STATE
            for (j in 0 until STATE) p[row + j] -= ph[i] * ph[j] / innovationVariance
        }
    }

    /** Solves `A y = b` in place in [b] for the SPD 4x4 [a]; false if not positive definite. */
    private fun choleskySolve(
        a: DoubleArray,
        b: DoubleArray,
    ): Boolean {
        val l = cholesky
        for (i in 0 until STATE) {
            for (j in 0..i) {
                var sum = a[i * STATE + j]
                for (m in 0 until j) sum -= l[i * STATE + m] * l[j * STATE + m]
                if (i == j) {
                    if (!(sum > 0.0)) return false
                    l[i * STATE + i] = sqrt(sum)
                } else {
                    l[i * STATE + j] = sum / l[j * STATE + j]
                }
            }
        }
        for (i in 0 until STATE) {
            var sum = b[i]
            for (m in 0 until i) sum -= l[i * STATE + m] * b[m]
            b[i] = sum / l[i * STATE + i]
        }
        for (i in STATE - 1 downTo 0) {
            var sum = b[i]
            for (m in i + 1 until STATE) sum -= l[m * STATE + i] * b[m]
            b[i] = sum / l[i * STATE + i]
        }
        return true
    }

    companion object {
        const val STATE = 4
        const val COV = STATE * STATE
    }
}
