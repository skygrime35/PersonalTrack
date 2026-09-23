package com.personaltrack.stats

import com.personaltrack.core.LocalPlane
import com.personaltrack.data.db.TrackPointEntity

/**
 * Offline forward-backward (Rauch-Tung-Striebel) smoother over a stored track: same points, same
 * order, same everything except `lat`/`lon`, which are replaced by the smoothed estimate.
 *
 * **Why RTS rather than a forward filter.** A forward-only Kalman filter only ever sees the past, so
 * its estimate lags every turn by construction. Once points are stored the whole trace is
 * available, and an RTS pass — the forward Kalman filter, then a backward recursion that folds each
 * step's *future* back into it — is strictly better than any forward-only filter on the same model:
 * it removes the lag instead of trading it against smoothing strength. That is what makes it safe to
 * smooth hard enough to matter without cutting corners off real turns.
 *
 * Constant-velocity model per axis of a [LocalPlane] re-anchored on each run: state
 * `[position, velocity]`, `R = accuracy^2` per point (so a poor fix is pulled harder toward its
 * neighbours than a good one — the reason to prefer Kalman/RTS over a Savitzky-Golay or Gaussian
 * window here), `Q` driven by [ACCELERATION_SIGMA_MPS2]. The equations run over flat arrays: this
 * handles tens of thousands of points for the global map, and the backward pass needs every step's
 * pre- and post-update state kept side by side.
 *
 * **Runs.** The model only holds while fixes keep arriving: a segment change or a gap over
 * [MAX_GAP_MILLIS] means the velocity carried across it is meaningless, so the track is cut into runs
 * and each is smoothed independently, plane origin included. A run of fewer than [MIN_RUN_POINTS]
 * points has nothing to smooth against and is returned untouched, as is the entire input when it is
 * that short — those points come back as the very same instances, not copies.
 *
 * O(n) in time and allocation: two linear passes per axis, work arrays sized to the longest run and
 * reused across runs and axes. Every point's estimate depends on its whole run, so re-running this on
 * a growing trip moves points already drawn; [LiveTrackPresenter] is what bounds that for the trip
 * being recorded.
 *
 * Derived layer only. Raw fixes stay authoritative in storage — this is what a map may *display*,
 * never what replaces the recorded data, and never what a distance or an export is computed from.
 */
object TrackSmoother {
    /**
     * Smoothed copy of [points]: same size, same order, same field values except `lat`/`lon`.
     * Points the smoother leaves alone (short runs, or a too-short input) are returned as-is.
     */
    fun smooth(points: List<TrackPointEntity>): List<TrackPointEntity> {
        if (points.size < MIN_RUN_POINTS) return points
        val longestRun = longestRunLength(points)
        if (longestRun < MIN_RUN_POINTS) return points

        val work = Workspace(longestRun)
        val smoothedLat = DoubleArray(points.size)
        val smoothedLon = DoubleArray(points.size)
        var from = 0
        while (from < points.size) {
            var to = from + 1
            while (to < points.size && !startsNewRun(points[to - 1], points[to])) to++
            smoothRun(points, from, to - from, work, smoothedLat, smoothedLon)
            from = to
        }
        return points.mapIndexed { index, point ->
            if (smoothedLat[index] == point.lat && smoothedLon[index] == point.lon) {
                point
            } else {
                point.copy(lat = smoothedLat[index], lon = smoothedLon[index])
            }
        }
    }

    /**
     * [smooth] over a list mixing several trips (the global map's whole-history reads, the merge
     * preview): each trip smoothed on its own, input order preserved. Smoothing them as one list
     * would let one trip's last fix pull the next trip's first whenever the two sit less than
     * [MAX_GAP_MILLIS] apart or interleave in time.
     */
    fun smoothByTrip(points: List<TrackPointEntity>): List<TrackPointEntity> {
        val indicesByTrip = LinkedHashMap<Long, MutableList<Int>>()
        points.forEachIndexed { index, point -> indicesByTrip.getOrPut(point.tripId) { ArrayList() }.add(index) }
        if (indicesByTrip.size <= 1) return smooth(points)
        val result = ArrayList(points)
        for (indices in indicesByTrip.values) {
            val smoothed = smooth(indices.map { points[it] })
            indices.forEachIndexed { position, index -> result[index] = smoothed[position] }
        }
        return result
    }

    /** Fills [smoothedLat]/[smoothedLon] for one run — with the raw values when it is too short. */
    private fun smoothRun(
        points: List<TrackPointEntity>,
        from: Int,
        length: Int,
        work: Workspace,
        smoothedLat: DoubleArray,
        smoothedLon: DoubleArray,
    ) {
        if (length < MIN_RUN_POINTS) {
            for (k in 0 until length) {
                smoothedLat[from + k] = points[from + k].lat
                smoothedLon[from + k] = points[from + k].lon
            }
            return
        }
        val plane = LocalPlane(points[from].lat, points[from].lon)
        work.filterAxis(points, from, length) { plane.eastMeters(it.lon) }
        work.rtsPass(points, from, length)
        System.arraycopy(work.position, 0, work.smoothedEast, 0, length)
        work.filterAxis(points, from, length) { plane.northMeters(it.lat) }
        work.rtsPass(points, from, length)
        for (k in 0 until length) {
            smoothedLat[from + k] = plane.latFromNorth(work.position[k])
            smoothedLon[from + k] = plane.lonFromEast(work.smoothedEast[k])
        }
    }

    /** A segment change or a gap the constant-velocity model cannot bridge (see the class doc). */
    private fun startsNewRun(
        previous: TrackPointEntity,
        current: TrackPointEntity,
    ): Boolean = current.segment != previous.segment || current.ts - previous.ts > MAX_GAP_MILLIS

    private fun longestRunLength(points: List<TrackPointEntity>): Int {
        var longest = 1
        var current = 1
        for (index in 1 until points.size) {
            current = if (startsNewRun(points[index - 1], points[index])) 1 else current + 1
            if (current > longest) longest = current
        }
        return longest
    }

    /** `R` for one point, floored so an optimistic (or zero) accuracy cannot drive the gain to 1. */
    private fun measurementVariance(point: TrackPointEntity): Double {
        val accuracy = (point.accuracyMeters?.toDouble() ?: FALLBACK_ACCURACY_METERS).coerceAtLeast(MIN_ACCURACY_METERS)
        return accuracy * accuracy
    }

    /** Duplicate or out-of-order stored timestamps would otherwise make the predicted covariance
     *  singular and the backward gain undefined; one millisecond keeps it positive definite. */
    private fun stepSeconds(
        fromTs: Long,
        toTs: Long,
    ): Double = (toTs - fromTs).coerceAtLeast(MIN_STEP_MILLIS) / 1000.0

    /**
     * Scratch space for one axis of one run: the filtered state and its covariance at every step, plus
     * the *predicted* (pre-update) state and covariance, which the backward pass needs. Sized once to
     * the longest run and reused for every run and both axes — the whole point of the array layout.
     */
    private class Workspace(capacity: Int) {
        val position = DoubleArray(capacity)
        val velocity = DoubleArray(capacity)
        val varPosition = DoubleArray(capacity)
        val varCross = DoubleArray(capacity)
        val varVelocity = DoubleArray(capacity)
        val predPosition = DoubleArray(capacity)
        val predVelocity = DoubleArray(capacity)
        val predVarPosition = DoubleArray(capacity)
        val predVarCross = DoubleArray(capacity)
        val predVarVelocity = DoubleArray(capacity)

        /** Holds the already-smoothed east axis while the north axis reuses [position]. */
        val smoothedEast = DoubleArray(capacity)

        /** Forward constant-velocity Kalman pass, storing both the predicted and the updated state at
         *  every step. [project] maps a point to the scalar measurement of the axis being filtered. */
        fun filterAxis(
            points: List<TrackPointEntity>,
            from: Int,
            length: Int,
            project: (TrackPointEntity) -> Double,
        ) {
            var p = project(points[from])
            var v = 0.0
            var varPP = measurementVariance(points[from])
            var varPV = 0.0
            var varVV = INITIAL_SPEED_SIGMA_MPS * INITIAL_SPEED_SIGMA_MPS
            store(0, p, v, varPP, varPV, varVV)
            storePrediction(0, p, v, varPP, varPV, varVV)
            val q = ACCELERATION_SIGMA_MPS2 * ACCELERATION_SIGMA_MPS2
            for (k in 1 until length) {
                val dt = stepSeconds(points[from + k - 1].ts, points[from + k].ts)
                p += v * dt
                val nextVarPP = varPP + 2.0 * dt * varPV + dt * dt * varVV + q * dt * dt * dt * dt / 4.0
                val nextVarPV = varPV + dt * varVV + q * dt * dt * dt / 2.0
                varVV += q * dt * dt
                varPP = nextVarPP
                varPV = nextVarPV
                storePrediction(k, p, v, varPP, varPV, varVV)

                val innovationVariance = varPP + measurementVariance(points[from + k])
                val positionGain = varPP / innovationVariance
                val velocityGain = varPV / innovationVariance
                val innovation = project(points[from + k]) - p
                p += positionGain * innovation
                v += velocityGain * innovation
                val priorVarPV = varPV
                varPP -= positionGain * varPP
                varPV = priorVarPV - positionGain * priorVarPV
                varVV -= velocityGain * priorVarPV
                store(k, p, v, varPP, varPV, varVV)
            }
        }

        /**
         * Backward RTS recursion, in place over [position]/[velocity]: by the time step `k` is reached,
         * `k + 1` already holds its smoothed value, which is exactly what the recursion consumes.
         * `C = P_filtered * F^T * P_predicted^-1`, with the 2x2 inverse expanded rather than allocated.
         */
        fun rtsPass(
            points: List<TrackPointEntity>,
            from: Int,
            length: Int,
        ) {
            for (k in length - 2 downTo 0) {
                val dt = stepSeconds(points[from + k].ts, points[from + k + 1].ts)
                val q00 = predVarPosition[k + 1]
                val q01 = predVarCross[k + 1]
                val q11 = predVarVelocity[k + 1]
                val determinant = q00 * q11 - q01 * q01
                if (determinant <= 0.0) continue
                val a00 = varPosition[k] + varCross[k] * dt
                val a01 = varCross[k]
                val a10 = varCross[k] + varVelocity[k] * dt
                val a11 = varVelocity[k]
                val deltaPosition = position[k + 1] - predPosition[k + 1]
                val deltaVelocity = velocity[k + 1] - predVelocity[k + 1]
                position[k] += ((a00 * q11 - a01 * q01) * deltaPosition + (a01 * q00 - a00 * q01) * deltaVelocity) / determinant
                velocity[k] += ((a10 * q11 - a11 * q01) * deltaPosition + (a11 * q00 - a10 * q01) * deltaVelocity) / determinant
            }
        }

        private fun store(
            index: Int,
            p: Double,
            v: Double,
            varPP: Double,
            varPV: Double,
            varVV: Double,
        ) {
            position[index] = p
            velocity[index] = v
            varPosition[index] = varPP
            varCross[index] = varPV
            varVelocity[index] = varVV
        }

        private fun storePrediction(
            index: Int,
            p: Double,
            v: Double,
            varPP: Double,
            varPV: Double,
            varVV: Double,
        ) {
            predPosition[index] = p
            predVelocity[index] = v
            predVarPosition[index] = varPP
            predVarCross[index] = varPV
            predVarVelocity[index] = varVV
        }
    }

    /**
     * Unmodelled acceleration, one sigma — the single knob deciding how hard the track is smoothed.
     * One number for every activity (walk/hike ~0.5-1, bike ~1-2, car ~2-4 m/s^2): measured over
     * synthetic tracks, 1.5 cuts the RMS position error to roughly a third on a noisy straight line
     * while keeping a right-angle turn within the noise sigma of its true vertex. Lowering it smooths
     * harder and starts rounding real corners; raising it converges on the raw trace.
     */
    const val ACCELERATION_SIGMA_MPS2 = 1.5

    /** Velocity prior at the start of a run: no first estimate is available, so it must span every
     *  speed a run can start at. */
    const val INITIAL_SPEED_SIGMA_MPS = 25.0

    /** `R` for a point that stored no accuracy. */
    const val FALLBACK_ACCURACY_METERS = 20.0

    const val MIN_ACCURACY_METERS = 1.0

    /** Past this, the constant-velocity link between two points is fiction: the run is cut. */
    const val MAX_GAP_MILLIS = 15_000L

    /** Below three points a run has no interior to smooth: the endpoints carry the whole estimate. */
    const val MIN_RUN_POINTS = 3

    private const val MIN_STEP_MILLIS = 1L
}
