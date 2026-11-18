package com.personaltrack.core

/** Gap beyond which a Δt is an auto-pause/GPS hole, not time actually spent moving. Canonical value
 *  behind every moving-time computation in this codebase —
 *  [com.personaltrack.stats.smoothing.SmoothedTotals] (hence [com.personaltrack.data.trips.TripMetrics],
 *  [com.personaltrack.recording.TripFinalizer] and the live recorder) and
 *  [com.personaltrack.stats.StatsEngine] all gate their own moving-time sum on this same bound, via
 *  [movingTimeContributionMillis], so they never drift apart the way TripFinalizer and TripMetrics
 *  once did (TripFinalizer summed every Δt unconditionally). */
const val MAX_MOVING_GAP_MILLIS = 60_000L

/** A consecutive pair's Δt, counted as moving time only when within [MAX_MOVING_GAP_MILLIS]; a larger
 *  gap contributes zero (it is an auto-pause/GPS hole, not movement). Shared by every moving-time sum
 *  in this codebase so the gate itself lives in exactly one place. */
fun movingTimeContributionMillis(deltaMillis: Long): Long = if (deltaMillis in 0..MAX_MOVING_GAP_MILLIS) deltaMillis else 0L

/** Step of the `segment` number at an interruption: the resume of a completed trip, a service restart on a trip
 *  already recording, a merge join. A hole the recorder broke on (an auto-pause included) steps it by one. Distance
 *  never counts the chord of an interruption longer than [MAX_MOVING_GAP_MILLIS]
 *  ([com.personaltrack.stats.smoothing.HoleChords]); every other use of `segment` only compares numbers. */
const val INTERRUPTION_SEGMENT_STEP = 2

/** True when the segment numbers of two consecutive points mark an interruption ([INTERRUPTION_SEGMENT_STEP]). */
fun isInterruption(
    fromSegment: Int,
    toSegment: Int,
): Boolean = toSegment - fromSegment >= INTERRUPTION_SEGMENT_STEP
