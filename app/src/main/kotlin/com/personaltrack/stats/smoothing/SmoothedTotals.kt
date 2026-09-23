package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.core.MAX_MOVING_GAP_MILLIS
import com.personaltrack.core.movingTimeContributionMillis
import com.personaltrack.data.db.TrackPointEntity

/** One trip's (or one trip part's) distance and moving time. */
data class TripTotals(
    val distanceMeters: Double,
    val movingTimeMillis: Long,
) {
    companion object {
        val ZERO = TripTotals(0.0, 0L)
    }
}

/**
 * The single definition of a trip's distance and moving time since 0.21: both are read off the
 * [RobustTrackSmoother] geometry, never off the raw fixes. Every stored figure
 * ([com.personaltrack.recording.TripFinalizer], [com.personaltrack.data.trips.TripMetrics]) and the
 * live one ([LiveSmoothedTotals], fed by the recorder) goes through [pairDistanceMeters] and
 * [pairMovingMillis], so the number shown while recording is the number stored at stop.
 *
 * **Why not the raw fixes.** The recorder stores every fix the fused provider delivers (ADR 0006).
 * Summing noisy positions fix to fix is a random walk: every pair adds its noise as distance, so a
 * 1 Hz walk with 4-5 m of noise measures several times its length, and a phone at rest keeps
 * "moving". The smoothed geometry carries the same path without that noise (within 3 % of the truth
 * in `PipelineEvaluationTest`), and its zero-velocity update pins a stop in place.
 *
 * **Distance**: every consecutive pair, through the plausibility gate of every stored distance
 * ([Geo.plausibleDistanceMeters]). A `segment` change is a hole in the *drawing* (the owner prefers
 * a gap to a straight line across it), not in the distance: across a hole of at most
 * [MAX_MOVING_GAP_MILLIS] (a tunnel, a delivery hiccup) the straight line between its two ends is
 * counted, since the user did travel at least that far. A longer hole (an auto-pause, which lasts at
 * least two minutes, or the resume of a completed trip) counts nothing.
 *
 * **Moving time**: a pair's `dt` within [MAX_MOVING_GAP_MILLIS] (the gap rule every moving time
 * already used), counted only when the smoothed geometry moved over it at [MOVING_SPEED_MPS] or
 * more. A stop shorter than the auto-pause delay (a red light, a doorway) is therefore not moving
 * time, and distance / moving time is a speed of the same geometry. A pair touching a point without
 * a stored Doppler speed (imported GPX, very old trips) falls back to the gap rule alone, what it
 * always was: without Doppler there is no zero-velocity update to pin a stop, so its smoothed jitter
 * would decide.
 */
object SmoothedTotals {
    /**
     * Speed of the smoothed geometry over a pair from which the pair counts as moving. A stop's
     * zero-velocity update keeps its smoothed displacement to a few centimetres per second (stop drift
     * in `SmootherEvaluationTest`), while the slowest scenario walks at 0.8 m/s; 0.3 m/s leaves margin
     * on both sides, keeps a steep uphill hike (about 0.4-0.6 m/s horizontal) moving, and matches the
     * smoother's own stillness bound ([SmoothingModel.STILL_MAX_SPEED_MPS]).
     */
    const val MOVING_SPEED_MPS = 0.3

    /** Totals of one trip's points (ts-ascending), from one [RobustTrackSmoother.smooth]. */
    fun of(points: List<TrackPointEntity>): TripTotals = of(points, RobustTrackSmoother.smooth(points))

    /** Totals of [points] from their already computed full smoothing [track] (`fromIndex` 0). */
    fun of(
        points: List<TrackPointEntity>,
        track: SmoothedTrack,
    ): TripTotals {
        require(track.fromIndex == 0 && track.size == points.size) { "track does not cover the points" }
        var distance = 0.0
        var moving = 0L
        for (i in 1 until points.size) {
            val pair = pairDistanceMeters(points[i - 1], track.lat[i - 1], track.lon[i - 1], points[i], track.lat[i], track.lon[i])
            distance += pair
            moving += pairMovingMillis(points[i - 1], points[i], pair)
        }
        return TripTotals(distance, moving)
    }

    /** Distance credited to the consecutive pair ([a], [b]) drawn at the smoothed positions given. */
    internal fun pairDistanceMeters(
        a: TrackPointEntity,
        aLat: Double,
        aLon: Double,
        b: TrackPointEntity,
        bLat: Double,
        bLon: Double,
    ): Double {
        if (a.segment != b.segment && b.ts - a.ts !in 1..MAX_MOVING_GAP_MILLIS) return 0.0
        return Geo.plausibleDistanceMeters(aLat, aLon, a.ts, bLat, bLon, b.ts)
    }

    /** Moving time credited to the consecutive pair ([a], [b]) whose [pairDistanceMeters] is given. */
    internal fun pairMovingMillis(
        a: TrackPointEntity,
        b: TrackPointEntity,
        pairDistanceMeters: Double,
    ): Long {
        val dt = movingTimeContributionMillis(b.ts - a.ts)
        if (dt == 0L || a.speedMps == null || b.speedMps == null) return dt
        return if (movedOver(pairDistanceMeters, dt)) dt else 0L
    }

    /** True when [distanceMeters] covered in [dtMillis] is at least [MOVING_SPEED_MPS]. */
    internal fun movedOver(
        distanceMeters: Double,
        dtMillis: Long,
    ): Boolean = dtMillis > 0L && distanceMeters >= MOVING_SPEED_MPS * dtMillis / 1000.0
}
