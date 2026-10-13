package com.personaltrack.stats.smoothing

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Tells a broken bearing stream from a sound one by checking the bearings against the positions, so
 * that [RunInputs] can demote every Doppler vector of a broken stream to a speed-only reading
 * ([RunInputs.VELOCITY_SPEED_ONLY]: the speed magnitude is kept, the direction is left to the
 * positions) before anything else reads it. Constants: [SmoothingModel], bearing consistency section.
 *
 * **Why.** The Doppler vector is the smoother's most confident measurement of direction (a few
 * degrees at driving speed), and [ProcessNoise] reads its changes as manoeuvres. A device that sends
 * a bearing that is not one (the Android emulator's `geo fix` sends 0 with every speed; chipsets that
 * freeze the last heading or report a default) pulled 0.22.0's smoothed track along a confident wrong
 * direction: on an urban drive at 7 s a roundabout folded into a spike, cross-track p95 6.6 -> 15-32 m
 * (`BadBearingTraceTest`). The robust reweighting cannot fix this alone: its residuals are taken
 * against a first pass that the wrong bearings already bent.
 *
 * **Test of one bearing.** The headings of two chords of the raw positions, one ending at the fix
 * ("back") and one starting from it ("forward"), each the shortest at least `CHORD_SIGMAS` times the
 * sum of its ends' accuracies long, within `MAX_BASELINE_MILLIS`. Through any turn that does not
 * reverse within the chords (a corner, a roundabout, a bend), the direction of travel at the fix lies
 * between those two headings: the back chord averages the heading before the fix, the forward chord
 * after it. The bearing is rejected when it lies more than `TOLERANCE_DEG` outside that bracket. No
 * verdict when a chord cannot be formed (a slow walk at 1 Hz, a run's ends, a stop, a fix without
 * speed), when the bracket is wider than `MAX_BRACKET_DEG` (a U-turn between the chords), or when a
 * chord's length is outside `MIN_PATH_RATIO..MAX_PATH_RATIO` times the distance its fixes' Doppler
 * speeds add up to (positions frozen for minutes, then a jump: they are not tracing the path).
 *
 * **A stream verdict, not a per-fix one** ([isBroken]). The bearings are demoted all together, and
 * only when at least `BROKEN_SHARE` of at least `MIN_TESTED` tested bearings of the smoothed window
 * (every run of it: the whole trip on a full smooth) are rejected. On a real phone a disagreement is
 * usually the positions' fault: the bench's worst phone (a Samsung A52 at Hervanta, biased and frozen
 * fixes) has streaks of rejected bearings that were closer to the truth than its positions, and
 * demoting them per fix raised the TUNING walking heading jitter by 17 %. Testing every fix, the
 * rejected share over the bench's 82 real cases is 0 in 67 and at most 8.6 % (that A52 at 7 s); on the
 * urban drive of `BadBearingScenarios` a stream stuck at 0 is rejected at 44-45 % (its first and last
 * legs head north, where 0 is right), a frozen one at 44-77 %, a random one at 50-73 %. A quarter sits
 * about 3x above the worst real phone and well below every broken stream. A broken stream is demoted
 * where it happens to agree too: a bearing frozen at 17 deg passes the test on a northbound street and
 * still pulls the track 17 deg sideways there.
 *
 * **Constants.** A chord of `3 (a1 + a2)`, with `a` Android's 68 % accuracy radius (about 1.5 per-axis
 * sigmas), has a heading sigma of at most `1 / 4.5` rad, 13 deg; the 45 deg tolerance is 3.5 of those
 * sigmas, plus the bearing's own few degrees of error and lag. A bearing frozen or zeroed is off by
 * 90 deg or more on every leg not in its direction; a random one lands outside a bracket +- 45 deg
 * about 3 times in 4. The bracket of a 4-fix roundabout loop is about 90 deg wide, a right-angle
 * corner's at most 90; 120 leaves room for both. A chord over an arc of up to 200 deg is still half
 * the arc's length, and noise moves the ratio by at most a quarter, hence 0.5..2. The 30 s baseline
 * lets a 1 Hz walk (24 m chords at 4 m accuracy) be tested without spanning several streets. Tests are
 * at least `TEST_SPACING_SECONDS` (5 s) apart: a share needs no more, and at 1 Hz testing every fix
 * cost a quarter of the smoothing itself (0.7 of 2.8 us per fix on a walk).
 */
internal object BearingConsistency {
    /** Adds the run's tested ([counts] 0) and rejected ([counts] 1) bearings, of the points
     *  `[first, last)` of the loaded run (all of them by default); measurements loaded. */
    fun count(
        inputs: RunInputs,
        counts: IntArray,
        first: Int = 0,
        last: Int = inputs.length,
    ) {
        var sinceTested = Double.MAX_VALUE
        for (k in first until last) {
            sinceTested += inputs.stepSeconds[k]
            if (inputs.velocityKind[k] != RunInputs.VELOCITY_DOPPLER || sinceTested < SmoothingModel.TEST_SPACING_SECONDS) continue
            sinceTested = 0.0
            val rejected = verdict(inputs, k) ?: continue
            counts[0]++
            if (rejected) counts[1]++
        }
    }

    /** The stream verdict from the [count]s of every run of a window. */
    fun isBroken(counts: IntArray): Boolean = counts[0] >= SmoothingModel.MIN_TESTED && counts[1] >= SmoothingModel.BROKEN_SHARE * counts[0]

    /** True when the bearing at [k] contradicts the positions, false when it agrees, null for no verdict. */
    private fun verdict(
        inputs: RunInputs,
        k: Int,
    ): Boolean? {
        if (inputs.positionWeight[k] <= SmoothingModel.MIN_WEIGHT) return null
        val back = chordEnd(inputs, k, -1) ?: return null
        val forward = chordEnd(inputs, k, +1) ?: return null
        val backHeading = heading(inputs, back, k)
        val forwardHeading = heading(inputs, k, forward)
        val bracket = angleDelta(backHeading, forwardHeading)
        if (abs(bracket) > SmoothingModel.MAX_BRACKET_DEG) return null
        val bearing = Math.toDegrees(atan2(inputs.alongEast[k], inputs.alongNorth[k]))
        val fromBack = angleDelta(backHeading, bearing)
        val inside = fromBack * bracket >= 0.0 && abs(fromBack) <= abs(bracket)
        if (inside) return false
        val outside = minOf(abs(fromBack), abs(angleDelta(forwardHeading, bearing)))
        return outside > SmoothingModel.TOLERANCE_DEG
    }

    /** Nearest index from [k] in [direction] whose chord to [k] is long enough, or null (also when
     *  the chord and the Doppler distance disagree, see the class doc). */
    private fun chordEnd(
        inputs: RunInputs,
        k: Int,
        direction: Int,
    ): Int? {
        val sigmaK = sqrt(inputs.positionVariance[k])
        var elapsedSeconds = 0.0
        var speedPath = 0.0
        var j = k
        while (true) {
            j += direction
            if (j < 0 || j >= inputs.length || inputs.velocityKind[j] == RunInputs.VELOCITY_NONE) return null
            // stepSeconds[i] is the step into i: the later index of the pair (j, j - direction).
            val step = inputs.stepSeconds[if (direction > 0) j else j + 1]
            elapsedSeconds += step
            if (elapsedSeconds * 1000.0 > SmoothingModel.MAX_BASELINE_MILLIS) return null
            speedPath += step * (inputs.speed[j] + inputs.speed[j - direction]) / 2.0
            if (inputs.positionWeight[j] <= SmoothingModel.MIN_WEIGHT) continue
            val chord = hypot(inputs.east[j] - inputs.east[k], inputs.north[j] - inputs.north[k])
            if (chord >= SmoothingModel.CHORD_SIGMAS * (sigmaK + sqrt(inputs.positionVariance[j]))) {
                return j.takeIf { chord >= SmoothingModel.MIN_PATH_RATIO * speedPath && chord <= SmoothingModel.MAX_PATH_RATIO * speedPath }
            }
        }
    }

    private fun heading(
        inputs: RunInputs,
        from: Int,
        to: Int,
    ): Double = Math.toDegrees(atan2(inputs.east[to] - inputs.east[from], inputs.north[to] - inputs.north[from]))

    /** Signed smallest rotation from [from] to [to], degrees in (-180, 180]. */
    private fun angleDelta(
        from: Double,
        to: Double,
    ): Double {
        var delta = (to - from) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta <= -180.0) delta += 360.0
        return delta
    }
}
