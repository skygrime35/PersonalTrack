package com.personaltrack.stats

import com.personaltrack.core.HudMetric
import com.personaltrack.data.db.TrackPointEntity
import java.text.NumberFormat

/**
 * One trip's (or live recording's) headline numbers, feeding both the HUD frame
 * (`ui/common/StatsHud.kt`) and the Stats "Session" card. Pure — see [TripSummaryCalculator].
 */
data class TripSummary(
    val distanceMeters: Double,
    val elapsedMillis: Long,
    val movingMillis: Long,
    val avgSpeedMps: Double,
    val topSpeedMps: Double,
    /** Null when none of [points] carried a [TrackPointEntity.altitude]. */
    val altMinMeters: Double?,
    val altMaxMeters: Double?,
    val ascentMeters: Double,
    val descentMeters: Double,
    val pointCount: Int,
)

/**
 * Pure, JVM-testable computation of [TripSummary] from raw points — no DB, no Android. Companion to
 * [SpeedEngine] (reused here for [TripSummary.topSpeedMps]) and [StatsEngine].
 */
object TripSummaryCalculator {
    /**
     * Points below this altitude change from the last accepted "anchor" don't count as ascent or
     * descent — GPS/barometer altitude jitter is routinely ±1-2 m between consecutive fixes.
     * Standard hysteresis approach: a fix only updates the anchor (and adds to D+/D-) once the
     * cumulative drift from the anchor exceeds this threshold.
     */
    private const val ALTITUDE_NOISE_THRESHOLD_METERS = 3.0

    /** Half-width of the time window averaged before the hysteresis, see [smoothedAltitudes]. */
    private const val ALTITUDE_SMOOTHING_HALF_WINDOW_MILLIS = 45_000L

    fun compute(
        points: List<TrackPointEntity>,
        distanceMeters: Double,
        elapsedMillis: Long,
        movingMillis: Long,
    ): TripSummary {
        val altitudes = points.mapNotNull { it.altitude }
        val (ascentMeters, descentMeters) = ascentDescent(smoothedAltitudes(points))
        val avgSpeedMps = if (movingMillis <= 0) 0.0 else distanceMeters / (movingMillis / 1000.0)

        return TripSummary(
            distanceMeters = distanceMeters,
            elapsedMillis = elapsedMillis,
            movingMillis = movingMillis,
            avgSpeedMps = avgSpeedMps,
            topSpeedMps = SpeedEngine.topSpeedMps(points),
            altMinMeters = altitudes.minOrNull(),
            altMaxMeters = altitudes.maxOrNull(),
            ascentMeters = ascentMeters,
            descentMeters = descentMeters,
            pointCount = points.size,
        )
    }

    /**
     * The altitudes of [points] (those that carry one), each replaced by the mean of the fixes within
     * [ALTITUDE_SMOOTHING_HALF_WINDOW_MILLIS] of its timestamp. Since 0.21 every fix is stored, and a
     * 3 m hysteresis over dense, time-correlated altitude noise counts the noise itself: on a synthetic
     * 1 Hz hour with 5 m noise (10 s correlation) a flat walk read +1940 m and a 175 m hilly one
     * +1960 m. Averaging over a time window, not a fix count, keeps the result independent of the
     * recording interval (7 s fixes within the window are few, 1 s fixes many); fixes farther apart
     * than the window are left untouched. O(n) with a moving window over prefix sums.
     */
    private fun smoothedAltitudes(points: List<TrackPointEntity>): List<Double> {
        val withAltitude = points.filter { it.altitude != null }
        val prefix = DoubleArray(withAltitude.size + 1)
        for (i in withAltitude.indices) prefix[i + 1] = prefix[i] + withAltitude[i].altitude!!
        var lo = 0
        var hi = 0
        return withAltitude.mapIndexed { i, point ->
            while (withAltitude[lo].ts < point.ts - ALTITUDE_SMOOTHING_HALF_WINDOW_MILLIS) lo++
            if (hi < i) hi = i
            while (hi + 1 < withAltitude.size && withAltitude[hi + 1].ts <= point.ts + ALTITUDE_SMOOTHING_HALF_WINDOW_MILLIS) hi++
            (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1)
        }
    }

    /**
     * Cumulative gain/loss across the smoothed [altitudes] (in point order), anchored at the first sample and
     * re-anchored only once a fix drifts past [ALTITUDE_NOISE_THRESHOLD_METERS] from the current
     * anchor — noise below the threshold is ignored rather than accumulated.
     */
    private fun ascentDescent(altitudes: List<Double>): Pair<Double, Double> {
        if (altitudes.isEmpty()) return 0.0 to 0.0
        var ascent = 0.0
        var descent = 0.0
        var anchor = altitudes.first()
        for (i in 1 until altitudes.size) {
            val diff = altitudes[i] - anchor
            when {
                diff > ALTITUDE_NOISE_THRESHOLD_METERS -> {
                    ascent += diff
                    anchor = altitudes[i]
                }
                diff < -ALTITUDE_NOISE_THRESHOLD_METERS -> {
                    descent += -diff
                    anchor = altitudes[i]
                }
            }
        }
        return ascent to descent
    }
}

/** Placeholder shown for a null altitude ([HudMetric.ALT_MIN]/[HudMetric.ALT_MAX] with no data). */
private const val NO_ALTITUDE_PLACEHOLDER = "—"

/** Formats one [metric] of this [TripSummary] with [fmt] — the single source of HUD/legend text. */
fun TripSummary.format(
    metric: HudMetric,
    fmt: MeasureFormatter,
): String =
    when (metric) {
        HudMetric.DURATION -> fmt.duration(elapsedMillis)
        HudMetric.DISTANCE -> fmt.distance(distanceMeters)
        HudMetric.MOVING_TIME -> fmt.duration(movingMillis)
        HudMetric.AVG_SPEED -> fmt.speed(avgSpeedMps)
        HudMetric.TOP_SPEED -> fmt.speed(topSpeedMps)
        HudMetric.ALT_MIN -> altMinMeters?.let { fmt.elevation(it) } ?: NO_ALTITUDE_PLACEHOLDER
        HudMetric.ALT_MAX -> altMaxMeters?.let { fmt.elevation(it) } ?: NO_ALTITUDE_PLACEHOLDER
        HudMetric.ASCENT -> "+${fmt.elevation(ascentMeters)}"
        HudMetric.DESCENT -> "−${fmt.elevation(descentMeters)}"
        HudMetric.POINTS -> NumberFormat.getIntegerInstance(fmt.locale).format(pointCount)
    }
