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
