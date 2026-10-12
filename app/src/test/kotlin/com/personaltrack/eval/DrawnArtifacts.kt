package com.personaltrack.eval

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity

/**
 * Reported bench metrics (not part of the composite score) for two drawing artefacts:
 *
 * - **Needles** (`needles`, `needle_max_m`): up to [NEEDLE_MAX_POINTS] consecutive drawn points the line
 *   visits out and back between their neighbours A and C (one trip, segment breaks included, since the
 *   line is continuous): both legs (A to the first, the last to C) longer than [NEEDLE_MIN_METERS] and
 *   [NEEDLE_ACCURACY_FACTOR] times the worst reported accuracy of the excursion, and A to C shorter
 *   than half the shorter leg. The value is the shorter leg.
 * - **Stationary drawn length** (`still_drawn_m`): drawn length over the pairs across which the truth
 *   did not move (a stop): ideally 0.
 */
internal object DrawnArtifacts {
    const val NEEDLE_MAX_POINTS = 3
    const val NEEDLE_MIN_METERS = 50.0
    const val NEEDLE_ACCURACY_FACTOR = 3.0
    const val STILL_ARC_METERS = 0.5

    fun of(
        drawn: List<TrackPointEntity>,
        truth: Truth,
    ): Map<String, Any?> {
        val needles = needles(drawn)
        var still = 0.0
        for (k in 1 until drawn.size) {
            val a = drawn[k - 1]
            val b = drawn[k]
            if (!truth.covers(a.ts) || !truth.covers(b.ts)) continue
            if (truth.arcAt(b.ts) - truth.arcAt(a.ts) < STILL_ARC_METERS) still += Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon)
        }
        return linkedMapOf(
            "needles" to needles.size,
            "needle_max_m" to (needles.maxOrNull() ?: 0.0),
            "still_drawn_m" to still,
        )
    }

    /** The shorter leg of every needle of [drawn], each excursion counted once. */
    fun needles(drawn: List<TrackPointEntity>): List<Double> {
        val out = ArrayList<Double>()
        var first = 1
        while (first < drawn.size - 1) {
            val leg = (1..NEEDLE_MAX_POINTS).firstNotNullOfOrNull { size -> needleLeg(drawn, first, size) }
            if (leg == null) {
                first++
            } else {
                out += leg.first
                first += leg.second
            }
        }
        return out
    }

    /** (shorter leg, size) when `drawn[first until first + size]` is a needle, else null. */
    private fun needleLeg(
        drawn: List<TrackPointEntity>,
        first: Int,
        size: Int,
    ): Pair<Double, Int>? {
        val last = first + size - 1
        if (last + 1 >= drawn.size) return null
        val a = drawn[first - 1]
        val c = drawn[last + 1]
        val leg = minOf(distance(a, drawn[first]), distance(drawn[last], c))
        val accuracy = (first..last).maxOf { drawn[it].accuracyMeters?.toDouble() ?: 0.0 }
        val isNeedle = leg > maxOf(NEEDLE_MIN_METERS, NEEDLE_ACCURACY_FACTOR * accuracy) && distance(a, c) < 0.5 * leg
        return if (isNeedle) leg to size else null
    }

    private fun distance(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ) = Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon)
}
