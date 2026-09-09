package com.personaltrack.stats

import com.personaltrack.core.HudMetric
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.stats.elevation.AscentDescent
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
     * For a caller with no presentation to hand: every altitude in [points] is taken for a bare GNSS
     * fix, so [AscentDescent] applies its GPS noise floor throughout. Anything that displays a stored
     * track goes through the overload below instead.
     */
    fun compute(
        points: List<TrackPointEntity>,
        distanceMeters: Double,
        elapsedMillis: Long,
        movingMillis: Long,
    ): TripSummary = compute(points, PresentedTrack.raw(points), distanceMeters, elapsedMillis, movingMillis)

    /**
     * The summary of a track that is being displayed: the numbers split by where they legitimately
     * come from.
     *
     * - **Distance, elapsed and moving time** are the caller's ([TripEntity]'s stored fields, a live
     *   [com.personaltrack.recording.RecordingSnapshot], or a [com.personaltrack.data.trips.TripMetrics]
     *   recompute over [rawPoints]). Never re-derived here, and never from presented geometry: what
     *   the recording measured is not a display preference.
     * - **Top speed and point count** come from [rawPoints] for the same reason — [SpeedEngine] falls
     *   back to distance over time between fixes when a fix carries no Doppler speed, so smoothed
     *   geometry would quietly move the record.
     * - **Altitude min/max and ascent/descent** come from [presented], sources included: that is the
     *   whole point of correcting altitudes, and [AscentDescent] needs the sources to pick a 2 m
     *   hysteresis on DEM/barometric data instead of the 8 m one GNSS noise requires.
     *
     * [rawPoints] and [presented] must be the same track in the same order — presentation preserves
     * both size and index.
     */
    fun compute(
        rawPoints: List<TrackPointEntity>,
        presented: PresentedTrack,
        distanceMeters: Double,
        elapsedMillis: Long,
        movingMillis: Long,
    ): TripSummary {
        require(rawPoints.size == presented.points.size) {
            "raw (${rawPoints.size}) and presented (${presented.points.size}) point counts must match"
        }
        // Nulls kept so the list stays parallel to the sources; AscentDescent skips them itself.
        val altitudes = presented.points.map { it.altitude }
        val (ascentMeters, descentMeters) = AscentDescent.compute(altitudes, presented.sources)
        val known = altitudes.filterNotNull()
        val avgSpeedMps = if (movingMillis <= 0) 0.0 else distanceMeters / (movingMillis / 1000.0)

        return TripSummary(
            distanceMeters = distanceMeters,
            elapsedMillis = elapsedMillis,
            movingMillis = movingMillis,
            avgSpeedMps = avgSpeedMps,
            topSpeedMps = SpeedEngine.topSpeedMps(rawPoints),
            altMinMeters = known.minOrNull(),
            altMaxMeters = known.maxOrNull(),
            ascentMeters = ascentMeters,
            descentMeters = descentMeters,
            pointCount = rawPoints.size,
        )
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
