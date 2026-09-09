package com.personaltrack.recording

import com.personaltrack.core.LocalPlane
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Online 2D constant-velocity (CV) Kalman filter over GPS fixes, state `[x, y, vx, vy]` in a
 * [LocalPlane] anchored on the first fix after every (re)initialisation. Two jobs, one state:
 *  - it gives [TrackPointProcessor] an *innovation* to gate on ([innovationChiSquare]), i.e. an
 *    outlier test that knows how uncertain the filter currently is, instead of one flat speed
 *    ceiling that is simultaneously too tight after a tunnel and too loose while standing still;
 *  - it produces a smoothed live position/speed/heading ([estimate]) for the HUD and the map cursor,
 *    which the raw 1 Hz fix stream cannot do without visibly jittering.
 *
 * It never decides what gets *stored*: raw fixes stay authoritative in the database, this class only
 * gates and derives (see AGENTS.md and the research note's online/offline separation).
 *
 * **Two decoupled 1-D filters, not one 4x4.** Under a CV model with isotropic process noise and an
 * isotropic position measurement (`R = accuracy^2` on both axes, which is what a single-number GPS
 * accuracy radius gives us), the 4x4 covariance is *exactly* block-diagonal in `(x, vx)` and
 * `(y, vy)`: the two axes never exchange information, so running two 2-state filters loses nothing
 * and costs five doubles per axis with no matrix allocation. The 2-DOF innovation covariance is then
 * diagonal, which makes [innovationChiSquare] an exact Mahalanobis distance rather than an
 * approximation. The same structure is re-derived over arrays in
 * [com.personaltrack.stats.TrackSmoother]'s forward pass — the equations are the same, keep them in
 * step if either is ever retuned.
 *
 * **Process noise.** Discrete white-noise-acceleration model driven by a single
 * [accelerationSigmaMps2]: `Q = sigma_a^2 * [[dt^4/4, dt^3/2], [dt^3/2, dt^2]]` per axis. One sigma
 * covers walk/run/bike/car because the filter is a *gate*, not a controller: over-stating the
 * plausible acceleration only widens the gate and trusts the measurement more, it can never reject
 * real movement, whereas under-stating it would.
 *
 * **Doppler velocity as a second measurement.** When a fix carries speed, bearing *and* a usable
 * speed accuracy, the velocity vector `(speed*sin(bearing), speed*cos(bearing))` is fed in as a
 * direct observation of `[vx, vy]`. Chip Doppler velocity does not carry the differencing noise that
 * position-derived speed has, so this is the cheapest real information available. Its variance is
 * inflated by the cross-track term `(speed * BEARING_SIGMA_DEG)^2` because Android gives no bearing
 * accuracy in the fix we consume: pretending the reported bearing is exact would make the filter
 * over-confident about a direction it cannot verify. Below [MIN_DOPPLER_BEARING_SPEED_MPS] the
 * bearing is meaningless (a near-stationary receiver's course is noise), so that regime degrades to a
 * zero-velocity update on the speed alone — see [applyDopplerVelocity].
 *
 * **Gaps.** Coasting a CV state through a tunnel is worse than admitting ignorance: the velocity is
 * stale and the covariance grows as `dt^4`, so the filter would either lag for several fixes or
 * "catch up" along a direction the device stopped following minutes ago. Past
 * [MAX_COAST_SECONDS] without an [update] the filter declares itself stale — [estimate] and
 * [innovationChiSquare] stop claiming to know anything, and the next [update] re-seeds position,
 * plane origin and covariance from that fix.
 *
 * Time is caller-provided: [predict] takes a delta in seconds, measured by the caller on a
 * monotonic clock where one is available. This class never reads a clock itself.
 */
class TrackKalmanFilter(
    private val accelerationSigmaMps2: Double = DEFAULT_ACCELERATION_SIGMA_MPS2,
) {
    private var plane: LocalPlane? = null
    private val east = AxisState()
    private val north = AxisState()
    private var secondsSinceLastUpdate = 0.0
    private var stale = false

    /**
     * Filtered horizontal state at the last [predict]/[update]. [headingDeg] is the course over
     * ground in degrees clockwise from true north, null below [MIN_HEADING_SPEED_MPS] where the
     * velocity vector is noise. [sigmaMeters] is the 1-sigma horizontal radius (DRMS) of the
     * position estimate — the filter's own confidence, not the fix's reported accuracy.
     */
    data class Estimate(
        val lat: Double,
        val lon: Double,
        val speedMps: Double,
        val headingDeg: Double?,
        val sigmaMeters: Double,
    )

    val estimate: Estimate?
        get() {
            val current = plane ?: return null
            if (stale) return null
            val speedMps = hypot(east.velocity, north.velocity)
            return Estimate(
                lat = current.latFromNorth(north.position),
                lon = current.lonFromEast(east.position),
                speedMps = speedMps,
                headingDeg = if (speedMps < MIN_HEADING_SPEED_MPS) null else headingDeg(),
                sigmaMeters = sqrt(east.positionVariance + north.positionVariance),
            )
        }

    /** Drops every trace of the current track, including the plane origin: the next [update] re-seeds. */
    fun reset() {
        plane = null
        stale = false
        secondsSinceLastUpdate = 0.0
    }

    /**
     * Propagates the state forward by [dtSeconds] (negative deltas — an out-of-order or clock-warped
     * fix — are clamped to zero rather than run backwards). Once the accumulated time since the last
     * [update] passes [MAX_COAST_SECONDS] the filter goes stale and stops propagating; see the class
     * doc for why that is preferable to a widening extrapolation.
     */
    fun predict(dtSeconds: Double) {
        if (plane == null || stale) return
        val dt = dtSeconds.coerceAtLeast(0.0)
        secondsSinceLastUpdate += dt
        if (secondsSinceLastUpdate > MAX_COAST_SECONDS) {
            stale = true
            return
        }
        if (dt <= 0.0) return
        east.predict(dt, accelerationSigmaMps2)
        north.predict(dt, accelerationSigmaMps2)
    }

    /**
     * 2-DOF Mahalanobis distance of a candidate fix against the current (already [predict]ed) state:
     * `d^2 = dx^2/(Px + R) + dy^2/(Py + R)`. Compare against a chi-square quantile — 9.21 is the 99 %
     * point for 2 DOF. Non-mutating.
     *
     * Returns 0.0 when the filter holds no usable prior (never updated, or stale after a gap): with
     * no prediction there is nothing for the fix to contradict, so the caller's gate must pass rather
     * than reject the very fix that would re-seed the filter.
     */
    fun innovationChiSquare(
        lat: Double,
        lon: Double,
        accuracyMeters: Float?,
    ): Double {
        val current = plane ?: return 0.0
        if (stale) return 0.0
        val measurementVariance = positionVariance(accuracyMeters)
        val dEast = current.eastMeters(lon) - east.position
        val dNorth = current.northMeters(lat) - north.position
        return dEast * dEast / (east.positionVariance + measurementVariance) +
            dNorth * dNorth / (north.positionVariance + measurementVariance)
    }

    /**
     * Folds a fix in as a position measurement (`R = accuracy^2`, floored by [MIN_ACCURACY_METERS] so
     * an optimistic accuracy cannot drive the gain to 1), plus the Doppler velocity measurement when
     * the fix carries one (see the class doc). Re-seeds instead of updating when the filter holds no
     * usable prior, which is also how a caller re-anchors it after accepting an outlier: [reset] then
     * [update].
     */
    fun update(
        lat: Double,
        lon: Double,
        accuracyMeters: Float?,
        speedMps: Float? = null,
        bearingDeg: Float? = null,
        speedAccuracyMps: Float? = null,
    ) {
        val measurementVariance = positionVariance(accuracyMeters)
        val current = plane
        if (current == null || stale) {
            initialize(lat, lon, measurementVariance)
        } else {
            east.updatePosition(current.eastMeters(lon), measurementVariance)
            north.updatePosition(current.northMeters(lat), measurementVariance)
            secondsSinceLastUpdate = 0.0
        }
        applyDopplerVelocity(speedMps, bearingDeg, speedAccuracyMps)
    }

    private fun initialize(
        lat: Double,
        lon: Double,
        measurementVariance: Double,
    ) {
        plane = LocalPlane(lat, lon)
        stale = false
        secondsSinceLastUpdate = 0.0
        val velocityVariance = INITIAL_SPEED_SIGMA_MPS * INITIAL_SPEED_SIGMA_MPS
        east.seed(measurementVariance, velocityVariance)
        north.seed(measurementVariance, velocityVariance)
    }

    /**
     * Folds the chip's own velocity in, in one of two forms. Below [MIN_DOPPLER_BEARING_SPEED_MPS]
     * the reported bearing is noise, but the *speed* still carries real information — a magnitude
     * near zero pins both components near zero whichever way the device is pointing — so that regime
     * becomes a zero-velocity update instead of being thrown away. It is deliberately soft (the
     * variance carries the reported speed as well as its accuracy, so a 0.9 m/s reading barely pulls)
     * because a chip under-reporting speed must not be able to freeze a genuinely moving track.
     */
    private fun applyDopplerVelocity(
        speedMps: Float?,
        bearingDeg: Float?,
        speedAccuracyMps: Float?,
    ) {
        val speed = speedMps?.toDouble() ?: return
        val speedAccuracy = speedAccuracyMps?.toDouble() ?: return
        if (speedAccuracy <= 0.0 || speedAccuracy > MAX_USABLE_SPEED_ACCURACY_MPS) return
        if (speed < MIN_DOPPLER_BEARING_SPEED_MPS) {
            val stationaryVariance = speedAccuracy * speedAccuracy + speed * speed
            east.updateVelocity(0.0, stationaryVariance)
            north.updateVelocity(0.0, stationaryVariance)
            return
        }
        val bearing = bearingDeg?.toDouble() ?: return
        val bearingRad = bearing * PI / 180.0
        val crossTrackSigma = speed * BEARING_SIGMA_DEG * PI / 180.0
        val variance = speedAccuracy * speedAccuracy + crossTrackSigma * crossTrackSigma
        east.updateVelocity(speed * sin(bearingRad), variance)
        north.updateVelocity(speed * cos(bearingRad), variance)
    }

    private fun headingDeg(): Double {
        val raw = atan2(east.velocity, north.velocity) * 180.0 / PI
        return if (raw < 0.0) raw + 360.0 else raw
    }

    private fun positionVariance(accuracyMeters: Float?): Double {
        val accuracy = (accuracyMeters?.toDouble() ?: FALLBACK_ACCURACY_METERS).coerceAtLeast(MIN_ACCURACY_METERS)
        return accuracy * accuracy
    }

    /**
     * One axis of the CV model: state `[position, velocity]`, covariance stored as its three distinct
     * entries (it is symmetric). Mutable in place — this runs once per fix on the recording hot path
     * and must not allocate.
     */
    private class AxisState {
        var position: Double = 0.0
        var velocity: Double = 0.0
        var positionVariance: Double = 0.0
        var crossVariance: Double = 0.0
        var velocityVariance: Double = 0.0

        /** Re-seeds at the plane origin (the seeding fix itself), with no velocity prior. */
        fun seed(
            positionVariance: Double,
            velocityVariance: Double,
        ) {
            position = 0.0
            velocity = 0.0
            this.positionVariance = positionVariance
            crossVariance = 0.0
            this.velocityVariance = velocityVariance
        }

        fun predict(
            dt: Double,
            accelerationSigma: Double,
        ) {
            val q = accelerationSigma * accelerationSigma
            position += velocity * dt
            val nextPositionVariance =
                positionVariance + 2.0 * dt * crossVariance + dt * dt * velocityVariance + q * dt * dt * dt * dt / 4.0
            val nextCrossVariance = crossVariance + dt * velocityVariance + q * dt * dt * dt / 2.0
            val nextVelocityVariance = velocityVariance + q * dt * dt
            positionVariance = nextPositionVariance
            crossVariance = nextCrossVariance
            velocityVariance = nextVelocityVariance
        }

        /** Scalar Kalman update with `H = [1, 0]`. */
        fun updatePosition(
            measurement: Double,
            variance: Double,
        ) {
            val innovationVariance = positionVariance + variance
            if (innovationVariance <= 0.0) return
            val positionGain = positionVariance / innovationVariance
            val velocityGain = crossVariance / innovationVariance
            val innovation = measurement - position
            position += positionGain * innovation
            velocity += velocityGain * innovation
            val priorCross = crossVariance
            positionVariance -= positionGain * positionVariance
            crossVariance = priorCross - positionGain * priorCross
            velocityVariance -= velocityGain * priorCross
        }

        /** Scalar Kalman update with `H = [0, 1]` (Doppler velocity). */
        fun updateVelocity(
            measurement: Double,
            variance: Double,
        ) {
            val innovationVariance = velocityVariance + variance
            if (innovationVariance <= 0.0) return
            val positionGain = crossVariance / innovationVariance
            val velocityGain = velocityVariance / innovationVariance
            val innovation = measurement - velocity
            position += positionGain * innovation
            velocity += velocityGain * innovation
            val priorCross = crossVariance
            val priorVelocityVariance = velocityVariance
            positionVariance -= positionGain * priorCross
            crossVariance = priorCross - positionGain * priorVelocityVariance
            velocityVariance = priorVelocityVariance - velocityGain * priorVelocityVariance
        }
    }

    companion object {
        /**
         * Unmodelled acceleration, one sigma. Mixed-use default: the research note puts walk/hike at
         * ~0.5-1, bike at ~1-2 and car at ~2-4 m/s^2, and this filter must serve all four without
         * knowing the activity. Biased to the middle rather than the minimum on purpose — see the
         * class doc: too large only loosens the gate, too small rejects real movement.
         */
        const val DEFAULT_ACCELERATION_SIGMA_MPS2 = 1.5

        /**
         * Velocity prior at (re)seed time, one sigma. The filter has just one position and no idea
         * whether the device is parked or on a motorway, so the prior must span the same physical
         * envelope the flat plausibility cap allows: [com.personaltrack.core.Geo.MAX_PLAUSIBLE_SPEED_MPS]
         * (70 m/s) sits at 2.8 sigma here. A tighter prior would make the *second* fix after a seed
         * look like an outlier at motorway speed, which is exactly when it is not.
         */
        const val INITIAL_SPEED_SIGMA_MPS = 25.0

        /** `R` when a fix reports no accuracy: between the standard moving (35 m) and stationary (20 m)
         *  caps, so an accuracy-less fix is trusted about as much as a mediocre one. */
        const val FALLBACK_ACCURACY_METERS = 20.0

        /** Floor on the reported accuracy: a 0 m accuracy would drive the gain to 1 and the filter to
         *  copying the raw fix, jitter included. */
        const val MIN_ACCURACY_METERS = 1.0

        /** Beyond this without an update, re-seed instead of extrapolating (tunnel/GPS loss). Matches
         *  the threshold mad-location-manager uses for the same decision. */
        const val MAX_COAST_SECONDS = 15.0

        /** Doppler speed is only trusted as a measurement when its own reported accuracy is at least
         *  this good — same call on the same field as the distance accumulator's, so the number itself
         *  lives in exactly one place. */
        const val MAX_USABLE_SPEED_ACCURACY_MPS = FixGates.DOPPLER_MAX_SPEED_ACCURACY_MPS

        /** Below this, GNSS course over ground is noise (see the sensor-fusion note), so the reported
         *  bearing is dropped and only the speed magnitude is used, as a zero-velocity update. */
        const val MIN_DOPPLER_BEARING_SPEED_MPS = 1.0

        /** Assumed bearing uncertainty, one sigma, since the fix carries no bearing accuracy. Inflates
         *  the cross-track variance of the Doppler velocity measurement so the filter stays honest
         *  about a direction it cannot verify. */
        const val BEARING_SIGMA_DEG = 10.0

        /** Below this the [Estimate]'s heading is reported as null rather than as the direction of a
         *  near-zero velocity vector. */
        const val MIN_HEADING_SPEED_MPS = 0.5
    }
}
