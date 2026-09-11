package com.personaltrack.recording

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * The stateless accept/reject predicates [TrackPointProcessor] applies to a raw fix, plus the one
 * small stateful accumulator it carries ([DopplerDistanceAccumulator]). Split out of the processor
 * purely to keep that file inside the anti-monolith budget; the pipeline order, and the reason each
 * gate exists, are documented on [TrackPointProcessor] itself.
 *
 * Every predicate here is *permissive by default*: a fix that does not carry the field a gate reads
 * passes that gate. These signals are optional everywhere in Android's location stack (older
 * devices, network provider, replayed fixes), and a missing field is an absence of evidence, never
 * evidence of a bad fix.
 *
 * **Absence of evidence includes a field that is present but empty.** `GnssStatus` is sampled on its
 * own callback, out of phase with the fix stream: the snapshot attached to a fix can legitimately
 * report zero satellites used (the status update landed between two solutions) while the platform
 * has just delivered a fix that, by definition, was computed from a solution. Reading that zero as
 * "no satellites, reject" turns an out-of-phase sample into a hole in the trace, so a zero used-count
 * is treated exactly like a missing one — unknown — and the mean C/N0 derived from an empty used-set
 * is reported as null rather than fabricated as `0f`
 * (see [com.personaltrack.recording.sensors.GnssQualityScorer]).
 */
object FixGates {
    /**
     * Satellite-count half of the GNSS solution-quality gate. A solution on fewer than four
     * satellites is under-determined in 3D, so such a fix carries an accuracy radius that looks
     * respectable and a position that does not. Zero is *unknown*, not a failure — see the class doc.
     */
    fun passesSatelliteCount(satellitesUsed: Int?): Boolean =
        satellitesUsed == null || satellitesUsed == 0 || satellitesUsed >= MIN_SATELLITES_USED

    /**
     * Carrier-to-noise half of the same gate: below [MIN_MEAN_CN0_DB_HZ] the signal is the
     * indoor/deep-canyon regime where reported accuracy stops meaning anything. Null — no satellite
     * was reported as used, so there is nothing to average — passes, per the class doc.
     */
    fun passesCn0(meanCn0DbHz: Float?): Boolean = meanCn0DbHz == null || meanCn0DbHz >= MIN_MEAN_CN0_DB_HZ

    /**
     * Rejects a fix whose own reported course contradicts where it claims to have moved: at
     * [BEARING_GATE_MIN_SPEED_MPS] and above, GNSS course over ground is a strong, independently
     * derived signal (Doppler, not position differencing), so a fix sitting more than
     * [BEARING_GATE_MAX_DEVIATION_DEG] off the direction it just travelled is describing a position
     * it did not travel to — the classic multipath side-step, which the speed and accuracy gates both
     * wave through because it is neither fast nor imprecise.
     *
     * The reference is the **previously examined fix**, not the stored anchor, and the caller must
     * not apply the gate when that reference is older than [BEARING_GATE_MAX_REFERENCE_AGE_MILLIS]:
     * an implied direction measured over a stale reference describes a path with turns in it, which a
     * course reading taken *now* has no reason to match. Measured against a frozen anchor the gate
     * also self-amplifies — every rejection keeps the anchor where it is, which widens the next fix's
     * implied direction, which makes the next rejection likelier.
     *
     * Deliberately narrow otherwise: it needs a reported bearing, a speed at which that bearing means
     * anything, and a displacement larger than the fix's own accuracy (inside the accuracy circle the
     * implied direction is noise by construction). Any of those missing, the fix passes.
     */
    fun bearingConsistent(
        referenceLat: Double,
        referenceLon: Double,
        fixLat: Double,
        fixLon: Double,
        distanceMeters: Double,
        accuracyMeters: Float?,
        reportedBearingDeg: Float?,
        speedMps: Float?,
    ): Boolean {
        val bearing = reportedBearingDeg?.toDouble() ?: return true
        val speed = speedMps?.toDouble() ?: return true
        if (speed < BEARING_GATE_MIN_SPEED_MPS) return true
        if (distanceMeters <= (accuracyMeters?.toDouble() ?: 0.0)) return true
        val implied = initialBearingDeg(referenceLat, referenceLon, fixLat, fixLon)
        return angularDifferenceDeg(implied, bearing) <= BEARING_GATE_MAX_DEVIATION_DEG
    }

    /** Great-circle initial bearing from point 1 to point 2, degrees clockwise from true north. */
    fun initialBearingDeg(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double,
    ): Double {
        val phi1 = lat1 * PI / 180.0
        val phi2 = lat2 * PI / 180.0
        val deltaLambda = (lon2 - lon1) * PI / 180.0
        val y = sin(deltaLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(deltaLambda)
        val raw = atan2(y, x) * 180.0 / PI
        return if (raw < 0.0) raw + 360.0 else raw
    }

    /** Smallest absolute angle between two headings, in [0, 180]. */
    fun angularDifferenceDeg(
        first: Double,
        second: Double,
    ): Double {
        val diff = abs(first - second) % 360.0
        return if (diff > 180.0) 360.0 - diff else diff
    }

    /** A GNSS solution needs four satellites to be determined in 3D; below that the fix is a guess. */
    const val MIN_SATELLITES_USED = 4

    /** Mean carrier-to-noise density floor, dB-Hz: below this the signal is indoor/heavy-multipath.
     *  Open sky is 30-45 dB-Hz, but a phone recording from inside a vehicle sits in the low 20s all
     *  trip long (athermic windscreen, dashboard mount) — a floor set mid-distribution there rejects
     *  a large share of perfectly ordinary driving fixes, which is the regime this gate was never
     *  meant to judge. 15 dB-Hz keeps the indoor/deep-canyon bite and gives that back. */
    const val MIN_MEAN_CN0_DB_HZ = 15f

    /** Below this speed the reported bearing carries no information, so the gate does not apply. */
    const val BEARING_GATE_MIN_SPEED_MPS = 3.0

    /** Past this age, the previously examined fix is no longer a usable direction reference for
     *  [bearingConsistent] — see its doc. Three seconds is about a car's turn radius at urban speed:
     *  longer than that, "where the device came from" and "where it is pointing now" legitimately
     *  differ by more than the gate's own tolerance. */
    const val BEARING_GATE_MAX_REFERENCE_AGE_MILLIS = 3_000L

    /** More than a right angle off the travelled direction: the fix and its own course disagree about
     *  which way the device went. Deliberately coarse — this gate is here to catch a sidestep, not to
     *  second-guess a real turn taken between two fixes. */
    const val BEARING_GATE_MAX_DEVIATION_DEG = 90.0

    /** Doppler speed is only usable while its own reported accuracy is better than this. */
    const val DOPPLER_MAX_SPEED_ACCURACY_MPS = 1.5

    /** Sanity band the Doppler-integrated distance must fall in, as a fraction of the anchor-to-fix
     *  haversine distance, before it is preferred over that distance. Wide on purpose: the two
     *  measure genuinely different things (path travelled vs straight line), so the band is a
     *  blunder detector — a stuck speed reading, an unflushed accumulator — not a precision check. */
    const val DOPPLER_SANITY_MIN_RATIO = 0.5
    const val DOPPLER_SANITY_MAX_RATIO = 1.5
}

/**
 * Trapezoidal integration of chip-reported (Doppler) speed between two stored points:
 * `d += 0.5 * (vPrev + vCur) * dt` over every fix considered since the anchor, stored or not.
 *
 * **Why bother, when the haversine distance is right there.** Summing straight-line distances
 * between noisy positions is a random walk: the magnitude of a position-difference is unsigned, so
 * noise never cancels and a device standing still still accrues roughly `1.25 * accuracy` metres per
 * fix, forever. [TrackPointProcessor]'s anchored minimum-displacement gate suppresses most of that,
 * but everything above the gate's threshold is still position noise added to real movement. Doppler
 * speed is computed by the GNSS chip from carrier-frequency shift, not from differencing positions,
 * so integrating it carries none of that random walk and reads ~0 while stationary.
 *
 * It is not strictly better, which is why it never replaces the haversine distance outright: it is
 * only accumulated while the chip vouches for it ([FixGates.DOPPLER_MAX_SPEED_ACCURACY_MPS]), only
 * used when *every* hop since the anchor had a usable reading ([coverageComplete]), and only when
 * the result lands in a sanity band around the straight-line distance. Anything else falls back to
 * the haversine distance the app has always used.
 */
class DopplerDistanceAccumulator {
    /** Integrated distance since the current anchor; reset by [anchorOn]. */
    var distanceMeters: Double = 0.0
        private set

    /** True while every hop since the anchor — including the anchor fix itself — carried a usable
     *  Doppler speed. One missing reading makes the integral incomplete for good, until the next
     *  [anchorOn]. */
    var coverageComplete: Boolean = false
        private set

    private var lastSpeedMps: Double? = null

    /** Starts a new integration window at a freshly stored point. */
    fun anchorOn(
        speedMps: Float?,
        speedAccuracyMps: Float?,
    ) {
        distanceMeters = 0.0
        lastSpeedMps = usableSpeedMps(speedMps, speedAccuracyMps)
        coverageComplete = lastSpeedMps != null
    }

    /** Full stop: no anchor, no coverage (a segment break, or a re-seed from persisted points). */
    fun reset() {
        distanceMeters = 0.0
        lastSpeedMps = null
        coverageComplete = false
    }

    /** One hop, from the previously considered fix to this one. */
    fun accumulate(
        speedMps: Float?,
        speedAccuracyMps: Float?,
        dtSeconds: Double,
    ) {
        val current = usableSpeedMps(speedMps, speedAccuracyMps)
        val previous = lastSpeedMps
        if (current == null || previous == null || dtSeconds <= 0.0) {
            coverageComplete = false
        } else {
            distanceMeters += 0.5 * (previous + current) * dtSeconds
        }
        lastSpeedMps = current
    }

    /**
     * The integrated distance when it is trustworthy enough to be preferred over [haversineMeters],
     * null when the caller should fall back to that. See the class doc for the two conditions.
     */
    fun acceptedDistanceMeters(haversineMeters: Double): Double? {
        if (!coverageComplete) return null
        val low = FixGates.DOPPLER_SANITY_MIN_RATIO * haversineMeters
        val high = FixGates.DOPPLER_SANITY_MAX_RATIO * haversineMeters
        return if (distanceMeters in low..high) distanceMeters else null
    }

    /**
     * The fix's speed when the chip vouches for it, 0.0 when it vouches for a below-threshold reading
     * (a stationary hop contributes no distance but does not break coverage), null when there is
     * nothing to trust. A speed accuracy of exactly 0 is the "unset" value several chips report, not
     * a perfect measurement.
     */
    private fun usableSpeedMps(
        speedMps: Float?,
        speedAccuracyMps: Float?,
    ): Double? {
        val accuracy = speedAccuracyMps?.toDouble() ?: return null
        if (accuracy <= 0.0 || accuracy >= FixGates.DOPPLER_MAX_SPEED_ACCURACY_MPS) return null
        val speed = speedMps?.toDouble() ?: return null
        return if (speed < TrackPointProcessor.STATIONARY_SPEED_THRESHOLD_MPS) 0.0 else speed
    }
}
