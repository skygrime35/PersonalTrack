package com.personaltrack.recording

import com.personaltrack.core.Geo

/**
 * Where a departure confirmed while paused really began among the fixes [FixPipeline] held back (since the final wave of
 * 2026-11-01). The 30 s confirmation of [AutoPauseDetector] is a gate on the decision, not on the trace: once it confirms,
 * the release should start where the movement started, not where the confirming streak happened to begin. A car pulling
 * out of a parking space curves within the stop's 15 m drift radius for 10-15 s at 0.3-3.5 m/s before its Doppler streak
 * runs, and the walk to the car comes before it, separated by a short wait; both were lost (the owner's 2026-10-28 15:59
 * departure: 0.42-0.49 of its distance credited, its first stored fix 150 s late).
 *
 * [extend] moves the release start back in two steps, each ending on a fix whose reading is still (under [STILL_MPS]),
 * since a release always starts at the stop:
 * 1. to the last still fix before the current start, when the positions from there confirm the movement the readings
 *    describe: their chord reaches [MIN_CHORD_TO_DOPPLER] of the Doppler integral over the same fixes (a frozen or
 *    jittering position under a moving Doppler draws no chord) and exceeds [ACCURACY_MULTIPLIER] times their median
 *    accuracy. The same extension over every moving fix within the radius, without the position test, was rejected on
 *    2026-11-01 (the held-out 1 Hz walks' heading jitter +16-20 %);
 * 2. then, as long as the wait before it lasts less than the pause delay ([MAX_WAIT_MILLIS]: a stop that short never
 *    pauses a moving recorder, so the moves on either side are one departure), over the earlier move before that wait:
 *    a run of certain readings at [STILL_MPS] or more (still dips of up to [AutoPauseDetector.WALKING_DIP_MILLIS] inside
 *    it, half its fixes at least moving, [MIN_RUN_READINGS] of them in a row: a stop's noisy readings rarely line up),
 *    whose fixes reach [MIN_REACH_METERS] and [ACCURACY_MULTIPLIER] times their
 *    median accuracy from its first fix at a median accuracy of [MAX_MEDIAN_ACCURACY_METERS] or better (the bound the
 *    paused Doppler resume uses: the owner's night bursts carried 15-50 m). Such a move alone (under 30 s) never resumes:
 *    a night's 1 Hz bursts look the same at 5-12 m (2026-11-01, final wave); only a confirmed departure after it vouches
 *    for it.
 */
internal object DepartureStart {
    /** A reading under this speed is the stop (the auto-pause detector's own still threshold). */
    const val STILL_MPS = AutoPauseDetector.DOPPLER_STATIONARY_MPS

    /** Step 1: the positions must travel this share of what the readings integrate. */
    const val MIN_CHORD_TO_DOPPLER = 0.5

    /** Both steps: the displacement must exceed this many times the median accuracy of its fixes. */
    const val ACCURACY_MULTIPLIER = 2.0

    /** Step 2: the longest wait between an earlier move and the departure (the pause delay). */
    const val MAX_WAIT_MILLIS = AutoPauseDetector.DEFAULT_PAUSE_AFTER_MILLIS

    /** Step 2: the fewest consecutive moving readings of an earlier move (the paused Doppler resume's streak). */
    const val MIN_RUN_READINGS = AutoPauseDetector.PAUSED_DOPPLER_RESUME_STREAK

    /** Step 2: the least reach of an earlier move (the auto-pause drift threshold). */
    const val MIN_REACH_METERS = AutoPauseDetector.DEFAULT_DRIFT_THRESHOLD_METERS

    /** Step 2: the worst median accuracy of an earlier move's fixes. */
    const val MAX_MEDIAN_ACCURACY_METERS = AutoPauseDetector.PAUSED_DOPPLER_MAX_ACCURACY_METERS

    /** The index to release [fixes] from: [start] (the current choice) or an earlier fix, not before [floor]. */
    fun extend(
        fixes: List<TrackPointProcessor.RawFix>,
        start: Int,
        floor: Int,
    ): Int {
        if (start <= floor || start >= fixes.size) return start
        var begin = start
        val still = (start - 1 downTo floor).firstOrNull { fixes[it].speedMps?.let { speed -> speed < STILL_MPS } == true }
        if (still != null && still < start - 1 && confirmsDeparture(fixes.subList(still, start + 1))) begin = still
        while (!moving(fixes[begin])) {
            val runEnd = (begin - 1 downTo floor).firstOrNull { moving(fixes[it]) } ?: break
            if (fixes[begin].ts - fixes[runEnd].ts > MAX_WAIT_MILLIS) break
            val runStart = runStart(fixes, runEnd, floor)
            if (!confirmsMove(fixes.subList(runStart, runEnd + 1))) break
            begin = if (runStart > floor) runStart - 1 else runStart
        }
        return begin
    }

    /** A reading of movement: at [STILL_MPS] or more and over its own speed accuracy (the paused detector's certain reading). */
    private fun moving(fix: TrackPointProcessor.RawFix): Boolean {
        val speed = fix.speedMps ?: return false
        return speed >= STILL_MPS && speed > (fix.speedAccuracyMps ?: 0f)
    }

    /** The first fix of the move ending at [end]: back over moving readings and still dips shorter than a walking dip. */
    private fun runStart(
        fixes: List<TrackPointProcessor.RawFix>,
        end: Int,
        floor: Int,
    ): Int {
        var first = end
        while (true) {
            val previous = (first - 1 downTo floor).firstOrNull { moving(fixes[it]) } ?: return first
            if (fixes[first].ts - fixes[previous].ts > AutoPauseDetector.WALKING_DIP_MILLIS) return first
            first = previous
        }
    }

    private fun confirmsDeparture(run: List<TrackPointProcessor.RawFix>): Boolean {
        val chord = Geo.haversineMeters(run.first().lat, run.first().lon, run.last().lat, run.last().lon)
        val doppler = run.zipWithNext().sumOf { (a, b) -> ((a.speedMps ?: 0f) + (b.speedMps ?: 0f)) / 2.0 * (b.ts - a.ts) / 1000.0 }
        return chord >= MIN_CHORD_TO_DOPPLER * doppler && chord > ACCURACY_MULTIPLIER * medianAccuracy(run)
    }

    private fun confirmsMove(run: List<TrackPointProcessor.RawFix>): Boolean {
        val median = medianAccuracy(run)
        val streak = run.runningFold(0) { n, fix -> if (moving(fix)) n + 1 else 0 }.max()
        if (streak < MIN_RUN_READINGS || 2 * run.count { moving(it) } < run.size || median > MAX_MEDIAN_ACCURACY_METERS) return false
        val reach = run.maxOf { Geo.haversineMeters(run.first().lat, run.first().lon, it.lat, it.lon) }
        return reach >= maxOf(MIN_REACH_METERS, ACCURACY_MULTIPLIER * median)
    }

    private fun medianAccuracy(run: List<TrackPointProcessor.RawFix>): Double {
        val accuracies = run.mapNotNull { it.accuracyMeters?.toDouble() }.sorted()
        return if (accuracies.isEmpty()) 0.0 else accuracies[accuracies.size / 2]
    }
}
