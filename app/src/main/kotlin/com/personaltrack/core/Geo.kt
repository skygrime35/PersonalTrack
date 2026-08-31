package com.personaltrack.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun haversineMeters(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double,
    ): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a =
            sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
        return EARTH_RADIUS_M * 2 * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Total path length in meters over consecutive (lat, lon) pairs. */
    fun pathLengthMeters(points: List<Pair<Double, Double>>): Double =
        points.zipWithNext().sumOf { (a, b) -> haversineMeters(a.first, a.second, b.first, b.second) }

    /** ~252 km/h: generous enough for any mode of transport a personal tracker realistically sees.
     *  Canonical value behind every plausibility gate in this codebase —
     *  [com.personaltrack.recording.TrackPointProcessor.MAX_IMPLIED_SPEED_MPS] (live jump rejection)
     *  and [com.personaltrack.stats.SpeedEngine.MAX_PLAUSIBLE_SPEED_MPS] (speed-sample filtering)
     *  keep their own named constants — their call sites and KDoc read better locally-named — but
     *  both are defined in terms of this one, so the number itself lives in exactly one place. */
    const val MAX_PLAUSIBLE_SPEED_MPS = 70.0

    /** Below this, a pair with no usable Δt (see [plausibleDistanceMeters]) is trusted as harmless
     *  rounding/duplicate-fix jitter; at or above it, a "same instant, huge jump" reading is corrupt
     *  data (never real movement) and contributes nothing. */
    const val TELEPORT_DISTANCE_METERS_WITHOUT_DT = 300.0

    /**
     * Distance to attribute to one consecutive, same-segment fix pair — gated by physical
     * plausibility instead of trusted outright. Every distance-*summation* site in this codebase
     * (trip metrics recompute, GPX import, split/crop/merge, trip finalize, the live recording
     * path's own re-seed after a restart, and the stats hourly profile) used to sum raw
     * [haversineMeters] over consecutive pairs with no guard at all: a single corrupted point (a
     * stray near-(0,0) GPX fix, a lat/lon glitch, two already-stored points an implausible distance
     * apart) injected thousands of km into that one pair, which then silently propagated into
     * `distanceMeters` and, from there, into records like "biggest day" — real bug, seen on real
     * device data (a reported ~1400 km day). The live recording path was already protected by
     * [com.personaltrack.recording.TrackPointProcessor]'s own implausible-jump *rejection* (it drops
     * the whole fix, never storing it); this is the equivalent guard for code that only ever sees
     * points already persisted, so it can only choose whether to *count* a pair, never un-store it.
     *
     * Two cases:
     *  - **usable Δt** (`ts2 > ts1`): the pair's implied speed (`distance / Δt` seconds) must not
     *    exceed [maxSpeedMps] — UNLESS [distance] itself is still under
     *    [TELEPORT_DISTANCE_METERS_WITHOUT_DT], see below.
     *  - **no usable Δt** (`ts2 <= ts1` — equal or, from unordered/duplicate timestamps, reversed):
     *    speed is undefined, so distance alone decides.
     *
     * Both cases share the same [TELEPORT_DISTANCE_METERS_WITHOUT_DT] backstop: kept when under it
     * (ordinary rounding/duplicate-fix jitter for the no-Δt case; for the usable-Δt case, a stored pair
     * a few hundred metres apart that merely reads "too fast" is far more likely a **decimation
     * artifact** — the anchored minimum-displacement gate, provider-side update throttling, or a
     * temporary GPS gap can all silently drop one or more real fixes *between* two points that DO get
     * stored, stretching their distance without proportionally stretching Δt, since a fix's timestamp
     * reflects when it was captured/delivered, not how many prior fixes were skipped to reach it — than
     * a genuinely implausible one), dropped above it (a several-hundred-metre-plus jump reading faster
     * than [maxSpeedMps] is corrupted data — e.g. the "biggest day: 1400 km" bug this guard exists for —
     * not decimated real movement, no matter which case produced it.
     */
    fun plausibleDistanceMeters(
        lat1: Double,
        lon1: Double,
        ts1: Long,
        lat2: Double,
        lon2: Double,
        ts2: Long,
        maxSpeedMps: Double = MAX_PLAUSIBLE_SPEED_MPS,
    ): Double {
        val distance = haversineMeters(lat1, lon1, lat2, lon2)
        val dtSeconds = (ts2 - ts1) / 1000.0
        val impliesTooFast = dtSeconds <= 0.0 || distance / dtSeconds > maxSpeedMps
        return if (impliesTooFast && distance > TELEPORT_DISTANCE_METERS_WITHOUT_DT) 0.0 else distance
    }
}
