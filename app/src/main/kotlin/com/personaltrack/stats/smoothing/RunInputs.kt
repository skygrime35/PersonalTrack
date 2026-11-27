package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.core.LocalPlane
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * One run's measurements, extracted once from the entities into flat arrays in the run's local
 * metric plane, so that every smoothing pass works on primitives only. Sized to the longest run
 * and reused across runs.
 */
internal class RunInputs(capacity: Int) {
    /** Seconds since the previous point of the run (0 for the first). */
    val stepSeconds = DoubleArray(capacity)

    /** The step into each point is a stationary bridge (a gap over [SmoothingModel.MAX_GAP_MILLIS]
     *  inside a run, see [stepSeconds]). */
    val stationaryBridge = BooleanArray(capacity)
    val east = DoubleArray(capacity)
    val north = DoubleArray(capacity)

    /** Nominal per-axis position variance, before robust reweighting. */
    val positionVariance = DoubleArray(capacity)

    /** Factor (>= 1) on [positionVariance] in the filter only, for fixes denser than their errors'
     *  correlation time ([SmoothingModel.ERROR_CORRELATION_SECONDS]); the robust residuals keep the
     *  nominal variance. */
    val correlationInflation = DoubleArray(capacity)

    /**
     * Factor (>= 1) on a Doppler vector's variances, for fixes closer together than a second: 1 at 1 s and beyond, close to
     * [correlationInflation] below (`c - (E - 1) E / c`, E = [SmoothingModel.ERROR_CORRELATION_SECONDS]: 5.0 at 0.5 s, 8.3
     * at 0.33 s). The fused provider's 2-3 Hz extras carry the bearing error of the same filter state (15-30 deg off the path
     * for 40 s on the owner's day trip): counted as independent, the Doppler outweighed fixes inflated for the same
     * correlation and drew the walk up to 18 m beside its own 3-4 m fixes. At 1 Hz it stays 1: inflating there too loosened
     * real walks (TUNING heading jitter +19 %).
     */
    val velocityInflation = DoubleArray(capacity)

    /** One of [VELOCITY_NONE], [VELOCITY_DOPPLER], [VELOCITY_SPEED_ONLY]. */
    val velocityKind = ByteArray(capacity)

    /**
     * The Doppler reads still at this point and the [SmoothingModel.REGIME_HALF_WINDOW_POINTS] readings either side
     * (under [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS]; a fix without speed is still when its nearest readings are,
     * see [markDopplerStill]): a stop the receiver itself reports. Its
     * zero-velocity update is held to [SmoothingModel.STILL_SPEED_SIGMA_MPS] and [ProcessNoise] gives it
     * the stillness regime from the first pass. A window, not one reading: a walk's Doppler dips under
     * 0.5 m/s now and then, and a strong zero-velocity update at every dip kinked real 1 Hz walks
     * (TUNING heading jitter +11 %).
     */
    val dopplerStill = BooleanArray(capacity)

    /**
     * Part of a long stillness: a [dopplerStill] stretch lasting [SmoothingModel.LONG_STILL_MILLIS] or
     * more whose raw fixes drift under [SmoothingModel.LONG_STILL_MAX_DRIFT_METERS] per
     * [SmoothingModel.LONG_STILL_DRIFT_SPAN_MILLIS]. Its velocity reading is a pure zero-velocity update
     * and [ProcessNoise] gives it a near-zero process noise: the position is the stop's robust mean.
     */
    val longStill = BooleanArray(capacity)

    /** On a walk the positions show while the Doppler reads still ([PositionWalks]): never [dopplerStill], hence never
     *  [longStill], and its Doppler reading is no measurement ([VELOCITY_NONE]). */
    val positionWalk = BooleanArray(capacity)

    /** A [positionWalk] fix through [CoherentWalks] alone: its reading stays a measurement (the Doppler confirmed the walk). */
    val coherentWalk = BooleanArray(capacity)

    /** In a coast the positions deny ([CoastingSpeed]): its reading is a zero-velocity update, hence [dopplerStill]. */
    val coasting = BooleanArray(capacity)

    /** In a stop the raw fixes or the provider's uncertain zeros show at any cadence ([StillStops]): part of a [longStill],
     *  whatever its Doppler window and drift. Written by [markStillStops], all false by default. */
    val stillStop = BooleanArray(capacity)

    /** Each point's timestamp, ms. */
    val timestamp = LongArray(capacity)

    /** Doppler speed (m/s) and its nominal variance. */
    val speed = DoubleArray(capacity)
    val speedVariance = DoubleArray(capacity)

    /** Unit vector of the bearing (east, north) for [VELOCITY_DOPPLER]. */
    val alongEast = DoubleArray(capacity)
    val alongNorth = DoubleArray(capacity)

    /** Cross-track velocity variance for [VELOCITY_DOPPLER] (see [SmoothingModel.BEARING_FLOOR_RADIANS]). */
    val crossVariance = DoubleArray(capacity)

    /** Acceleration power spectral density for the step *into* each point, (m/s^2)^2 * s, written by
     *  [ProcessNoise] from the two arrays below. */
    val processNoise = DoubleArray(capacity)

    /** Acceleration sigma of the apparent regime at each point. */
    val regimeSigma = DoubleArray(capacity)

    /** Minimum `q` the Doppler-measured velocity change of the step into each point requires. */
    val maneuverNoise = DoubleArray(capacity)

    /** Robust weights, 1 = nominal trust; rewritten by [RobustReweighting] between passes. */
    val positionWeight = DoubleArray(capacity)
    val velocityWeight = DoubleArray(capacity)

    /**
     * Plane east metres per true east metre at each point (1 at the run origin). The plane's east
     * scale is frozen at the origin while Doppler is in true metres per second, so Doppler goes in
     * and speed comes out through this factor; otherwise a long north-south run would see its
     * Doppler and its positions disagree by ~1 % per 50 km of latitude.
     */
    val eastScale = DoubleArray(capacity)

    var length = 0
        private set

    /**
     * Loads one run. [bearingStreamBroken] ([BearingConsistency.isBroken] over every run of the
     * window) demotes every Doppler vector of the run to a speed-only reading.
     */
    fun load(
        points: List<TrackPointEntity>,
        from: Int,
        length: Int,
        plane: LocalPlane,
        bearingStreamBroken: Boolean = false,
    ) {
        loadMeasurements(points, from, length, plane)
        completeLoad(bearingStreamBroken)
    }

    /** Copies the run's entries of [stops] ([StillStops.mark] of a window, entry 0 = the window's first point, [offset] =
     *  the run's first point in it) into [stillStop]; call after [loadMeasurements], before [completeLoad]. */
    fun markStillStops(
        stops: BooleanArray,
        offset: Int,
    ) {
        for (k in 0 until length) stillStop[k] = stops[offset + k]
    }

    /** The rest of [load], on measurements [loadMeasurements] already loaded. */
    fun completeLoad(bearingStreamBroken: Boolean) {
        if (bearingStreamBroken) {
            for (k in 0 until length) if (velocityKind[k] == VELOCITY_DOPPLER) velocityKind[k] = VELOCITY_SPEED_ONLY
        }
        for (k in 1 until length) {
            if (!stationaryBridge[k]) continue
            for (end in k - 1..k) speedVariance[end] = min(speedVariance[end], STILL_SPEED_VARIANCE)
        }
        for (k in 0 until length) {
            if (!coasting[k]) continue
            velocityKind[k] = VELOCITY_SPEED_ONLY
            speed[k] = 0.0
            speedVariance[k] = STILL_SPEED_VARIANCE
        }
        markDopplerStill()
        for (k in 0 until length) {
            if (positionWalk[k]) dopplerStill[k] = false
            if (dopplerStill[k]) speedVariance[k] = min(speedVariance[k], STILL_SPEED_VARIANCE)
        }
        markLongStill()
        markStops()
        for (k in 0 until length) {
            if (positionWalk[k] && !coherentWalk[k]) velocityKind[k] = VELOCITY_NONE
            if (!longStill[k]) continue
            velocityKind[k] = VELOCITY_SPEED_ONLY
            speed[k] = 0.0
            speedVariance[k] = LONG_STILL_SPEED_VARIANCE
        }
        ProcessNoise.load(this)
        for (k in 0 until length) {
            val inflation = correlationInflation(k)
            correlationInflation[k] = inflation
            val e = SmoothingModel.ERROR_CORRELATION_SECONDS
            velocityInflation[k] = max(1.0, inflation - (e - 1.0) * e / inflation)
        }
    }

    /** Positions, Doppler readings and initial weights only: what [BearingConsistency] reads. */
    fun loadMeasurements(
        points: List<TrackPointEntity>,
        from: Int,
        length: Int,
        plane: LocalPlane,
    ) {
        this.length = length
        stillStop.fill(false, 0, length)
        val planeMetersPerLonDegree = plane.eastMeters(plane.originLon + 1.0)
        for (k in 0 until length) {
            val point = points[from + k]
            val cosLat = max(cos(Math.toRadians(point.lat)), LocalPlane.MIN_COS_LATITUDE)
            eastScale[k] = planeMetersPerLonDegree / (LocalPlane.METERS_PER_LAT_DEGREE * cosLat)
            val millis = if (k == 0) 0L else point.ts - points[from + k - 1].ts
            stepSeconds[k] = if (k == 0) 0.0 else stepSeconds(millis)
            stationaryBridge[k] = millis > SmoothingModel.MAX_GAP_MILLIS
            timestamp[k] = point.ts
            east[k] = plane.eastMeters(point.lon)
            north[k] = plane.northMeters(point.lat)
            val accuracy = point.accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: SmoothingModel.FALLBACK_ACCURACY_METERS
            val sigma = max(accuracy, SmoothingModel.MIN_ACCURACY_METERS)
            positionVariance[k] = sigma * sigma
            loadVelocity(k, point, FakeBearing.isFake(points, from + k))
            positionWeight[k] = 1.0
            velocityWeight[k] = 1.0
        }
        for (k in 0 until length) {
            if (isIsolatedLeap(k)) positionWeight[k] = SmoothingModel.MIN_WEIGHT
        }
        markRunEndJumps()
        KinematicJumps.apply(points, from, this)
        CoarseFixes.apply(points, from, this)
        PositionWalks.mark(points, from, from + length, positionWalk, coherentWalk)
        CoastingSpeed.mark(points, from, from + length, coasting)
    }

    /**
     * A run's first or last one or two fixes, separated from the rest of the run by a jump the Doppler
     * contradicts (both ends of the jump report standing still, yet the positions moved more than
     * [SmoothingModel.STILL_JUMP_MIN_METERS] faster than [SmoothingModel.STILL_JUMP_MIN_SPEED_MPS]),
     * start at the smallest weight: at a run end the reweighting has no neighbour on the outer side to
     * outvote them. Only the outer side is demoted, and only when the inner side holds more fixes, the
     * first two of which agree with each other.
     */
    private fun markRunEndJumps() {
        for (j in 0..1) {
            if (length > 2 * (j + 1) && isStillJump(j, j + 1) && !isStillJump(j + 1, j + 2)) {
                for (k in 0..j) positionWeight[k] = SmoothingModel.MIN_WEIGHT
                break
            }
        }
        for (j in 0..1) {
            val outer = length - 1 - j
            if (length > 2 * (j + 1) && isStillJump(outer - 1, outer) && !isStillJump(outer - 2, outer - 1)) {
                for (k in outer until length) positionWeight[k] = SmoothingModel.MIN_WEIGHT
                break
            }
        }
    }

    /**
     * Makes every [stillStop] fix (but a [positionWalk]) part of a long stillness, its position variance floored at the
     * median of the run's stop fixes: inside a stop no fix is surer of the place than the stop's typical one, and during a long indoor stay
     * a GNSS fix reporting 1 m every 2 minutes, 52 m from the 17-26 m network fixes around it, otherwise pinned the stop on
     * itself (field trip 15, 12 s).
     */
    private fun markStops() {
        val variances = (0 until length).filter { stillStop[it] && !positionWalk[it] }.map { positionVariance[it] }.sorted()
        if (variances.isEmpty()) return
        val floor = variances[variances.size / 2]
        for (k in 0 until length) {
            if (!stillStop[k] || positionWalk[k]) continue
            dopplerStill[k] = true
            longStill[k] = true
            positionVariance[k] = max(positionVariance[k], floor)
        }
    }

    /** Writes [longStill]: the [dopplerStill] stretches that drift slowly enough and last long enough. */
    private fun markLongStill() {
        for (k in 0 until length) longStill[k] = dopplerStill[k]
        var end = 0
        for (k in 0 until length) {
            if (!dopplerStill[k]) continue
            end = max(end, k)
            while (end < length - 1 && timestamp[end] - timestamp[k] < SmoothingModel.LONG_STILL_DRIFT_SPAN_MILLIS) end++
            if (timestamp[end] - timestamp[k] < SmoothingModel.LONG_STILL_DRIFT_SPAN_MILLIS) break
            if (hypot(east[end] - east[k], north[end] - north[k]) > SmoothingModel.LONG_STILL_MAX_DRIFT_METERS) {
                for (m in k..end) longStill[m] = false
            }
        }
        var from = 0
        while (from < length) {
            if (!longStill[from]) {
                from++
                continue
            }
            var to = from
            while (to + 1 < length && longStill[to + 1]) to++
            if (timestamp[to] - timestamp[from] < SmoothingModel.LONG_STILL_MILLIS) for (m in from..to) longStill[m] = false
            from = to + 1
        }
    }

    /**
     * Writes [dopplerStill]. A reading is still when it and the [SmoothingModel.REGIME_HALF_WINDOW_POINTS] readings either side
     * are under [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS]; a fix without speed is passed over, not a break: it is still when
     * the nearest reading on each side that exists is. The fused provider slips fixes without speed into a stop (a 1 Hz
     * extra, a network fix indoors); counting them as motion cut the stop's zero-velocity hold around each of them, and a
     * 3-minute indoor stop delivering runs of them at 17-34 m drew a 24 m scribble.
     */
    private fun markDopplerStill() {
        val half = SmoothingModel.REGIME_HALF_WINDOW_POINTS
        val readings = (0 until length).filter { velocityKind[it] != VELOCITY_NONE }
        dopplerStill.fill(false, 0, length)
        for (r in readings.indices) {
            val window = max(0, r - half)..min(readings.size - 1, r + half)
            dopplerStill[readings[r]] = window.all { speed[readings[it]] < SmoothingModel.LOW_SPEED_LINEARIZATION_MPS }
        }
        var r = 0
        for (k in 0 until length) {
            if (velocityKind[k] != VELOCITY_NONE) {
                r++
                continue
            }
            val previous = readings.getOrNull(r - 1)
            val next = readings.getOrNull(r)
            dopplerStill[k] = (previous != null || next != null) && (previous == null || dopplerStill[previous]) &&
                (next == null || dopplerStill[next])
        }
    }

    /** From [a] to [b] (b = a + 1) the positions leapt while the Doppler at both said stationary. */
    private fun isStillJump(
        a: Int,
        b: Int,
    ): Boolean {
        if (velocityKind[a] == VELOCITY_NONE || velocityKind[b] == VELOCITY_NONE) return false
        if (speed[a] >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS || speed[b] >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS) return false
        val distance = hypot(east[b] - east[a], north[b] - north[a])
        return distance > SmoothingModel.STILL_JUMP_MIN_METERS && distance / stepSeconds[b] > SmoothingModel.STILL_JUMP_MIN_SPEED_MPS
    }

    /**
     * Seconds of the step between two fixes [millis] apart. A step longer than
     * [SmoothingModel.MAX_GAP_MILLIS] inside a run is a stationary bridge (see
     * `RobustTrackSmoother.startsNewRun`): the receiver stood still across it, so it is modelled as a
     * [SmoothingModel.STATIONARY_BRIDGE_STEP_MILLIS] step, with the stillness process noise
     * ([ProcessNoise]) and a zero-velocity update held to [SmoothingModel.STILL_SPEED_SIGMA_MPS] at both
     * ends ([completeLoad]). Over its real length the constant-velocity model would spread minutes of
     * process noise (tens of metres) over a receiver that did not move.
     */
    private fun stepSeconds(millis: Long): Double {
        val modelled = if (millis > SmoothingModel.MAX_GAP_MILLIS) SmoothingModel.STATIONARY_BRIDGE_STEP_MILLIS else millis
        return max(modelled / 1000.0, SmoothingModel.MIN_STEP_SECONDS)
    }

    /**
     * A corrupted fix hundreds of metres off, whose neighbours agree with each other: it starts the
     * first (otherwise plain) pass with the smallest weight instead of pulling it kilometres away, so
     * the reweighting starts from the right basin. The neighbours are the confirmation a record-time
     * check could only wait for; two leaps that confirm each other are left to the reweighting.
     */
    private fun isIsolatedLeap(k: Int): Boolean {
        if (length < 3) return false
        return when (k) {
            0 -> isLeap(0, 1) && !isLeap(1, 2)
            length - 1 -> isLeap(k - 1, k) && !isLeap(k - 2, k - 1)
            else -> isLeap(k - 1, k) && isLeap(k, k + 1) && !isLeap(k - 1, k + 1)
        }
    }

    /**
     * A fused fix is the output of the chipset's own filter: its error is correlated over a few
     * seconds, so fixes closer together than [SmoothingModel.ERROR_CORRELATION_SECONDS] do not each
     * bring independent information. Treating them as independent makes the smoother follow their
     * shared second-to-second wander (the 1 Hz zigzag). The variance is scaled by the number of fixes
     * per correlation time around [k] (mean of its two steps), never below 1, so a 7 s cadence is
     * untouched. Walking regime only: faster, the receiver moves well past its error within the
     * correlation time, so consecutive fixes in a turn are not redundant (in the car at 1 s, inflating
     * them cut the corners 26 % deeper at p95 on the bench). And only where the fix has a full Doppler
     * vector: a speed-only reading (under [SmoothingModel.BEARING_MIN_SPEED_MPS]) acts as a pull toward
     * zero velocity once the estimate slows, and weaker positions let that pull stall a slow walk
     * (moving time -7 % on the 0.8 m/s scenario).
     */
    private fun correlationInflation(k: Int): Double {
        if (regimeSigma[k] != SmoothingModel.WALK_ACCELERATION_SIGMA || velocityKind[k] != VELOCITY_DOPPLER) return 1.0
        val before = if (k > 0) stepSeconds[k] else Double.NaN
        val after = if (k + 1 < length) stepSeconds[k + 1] else Double.NaN
        val step =
            when {
                before.isNaN() && after.isNaN() -> return 1.0
                before.isNaN() -> after
                after.isNaN() -> before
                else -> (before + after) / 2.0
            }
        return max(1.0, SmoothingModel.ERROR_CORRELATION_SECONDS / step)
    }

    /** From [a] to [b] (b > a) is a teleport by [com.personaltrack.core.Geo.plausibleDistanceMeters]'s definition. */
    private fun isLeap(
        a: Int,
        b: Int,
    ): Boolean {
        val distance = hypot(east[b] - east[a], north[b] - north[a])
        if (distance <= Geo.TELEPORT_DISTANCE_METERS_WITHOUT_DT) return false
        var seconds = 0.0
        for (j in a + 1..b) seconds += stepSeconds[j]
        return distance / seconds > Geo.MAX_PLAUSIBLE_SPEED_MPS
    }

    /** [fakeBearing]: the fix's bearing is the fused provider's placeholder ([FakeBearing]), used as no bearing. */
    private fun loadVelocity(
        k: Int,
        point: TrackPointEntity,
        fakeBearing: Boolean,
    ) {
        val measuredSpeed = point.speedMps?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }
        if (measuredSpeed == null) {
            velocityKind[k] = VELOCITY_NONE
            return
        }
        val speedSigma =
            max(
                point.speedAccuracyMps?.toDouble()?.takeIf { it.isFinite() } ?: SmoothingModel.FALLBACK_SPEED_ACCURACY_MPS,
                SmoothingModel.MIN_SPEED_ACCURACY_MPS,
            )
        speed[k] = measuredSpeed
        speedVariance[k] = speedSigma * speedSigma
        val bearing = point.bearingDeg?.toDouble()?.takeIf { it.isFinite() && !fakeBearing }
        if (bearing == null || measuredSpeed < SmoothingModel.BEARING_MIN_SPEED_MPS) {
            velocityKind[k] = VELOCITY_SPEED_ONLY
            return
        }
        val radians = Math.toRadians(bearing)
        val eastVelocity = measuredSpeed * sin(radians) * eastScale[k]
        val northVelocity = measuredSpeed * cos(radians)
        val planeSpeed = hypot(eastVelocity, northVelocity)
        velocityKind[k] = VELOCITY_DOPPLER
        speed[k] = planeSpeed
        alongEast[k] = eastVelocity / planeSpeed
        alongNorth[k] = northVelocity / planeSpeed
        val headingFloor = planeSpeed * SmoothingModel.BEARING_FLOOR_RADIANS
        crossVariance[k] = speedVariance[k] + headingFloor * headingFloor
    }

    companion object {
        /** Speed variance of the Doppler at either end of a stationary bridge, at most (see
         *  [SmoothingModel.STILL_SPEED_SIGMA_MPS]). */
        private const val STILL_SPEED_VARIANCE = SmoothingModel.STILL_SPEED_SIGMA_MPS * SmoothingModel.STILL_SPEED_SIGMA_MPS

        private const val LONG_STILL_SPEED_VARIANCE = SmoothingModel.LONG_STILL_SPEED_SIGMA_MPS * SmoothingModel.LONG_STILL_SPEED_SIGMA_MPS

        const val VELOCITY_NONE: Byte = 0

        /** Speed and bearing: a full velocity vector (along-track speed, cross-track zero). */
        const val VELOCITY_DOPPLER: Byte = 1

        /** Speed without a usable bearing: magnitude or low-velocity constraint. */
        const val VELOCITY_SPEED_ONLY: Byte = 2
    }
}
