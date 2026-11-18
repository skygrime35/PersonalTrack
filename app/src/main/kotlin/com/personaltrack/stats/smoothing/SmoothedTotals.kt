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
 * ([Geo.plausibleDistanceMeters]), along the curve the map draws between the two points when it draws
 * one ([HeadingCurves], from the smoothed headings): chords alone measured a 7 s urban drive 5 % short
 * through its corners and roundabout. Across a `segment` change (drawn as a straight join, see
 * `continuousLineOf` in `map/TrackGeometry.kt`) of at most [MAX_MOVING_GAP_MILLIS] (a tunnel, a
 * delivery hiccup) the straight line between its two ends is counted, since the user did travel at
 * least that far. A longer hole counts its chord and its duration only when it was crossed while moving
 * ([HoleChords], [pairTotals]: owner decision of 2026-11-18); an auto-pause, a resume, a restart or a merge counts nothing.
 *
 * **Moving time**: a pair's `dt` within [MAX_MOVING_GAP_MILLIS] (the gap rule every moving time
 * already used), counted only when the smoothed geometry moved over it at [MOVING_SPEED_MPS] or
 * more. A stop shorter than the auto-pause delay (a red light, a doorway) is therefore not moving
 * time, and distance / moving time is a speed of the same geometry; a short stop the raw positions
 * confirm ([ShortStops]) is none either, however the smoothed line coasts through it. A trip with no
 * stored Doppler speed at all (imported GPX, very old trips) falls back to the gap rule alone, what it
 * always was: without Doppler there is no zero-velocity update to pin a stop, so its smoothed jitter
 * would decide. Within a trip that carries Doppler, a pair touching a fix without speed (a fused 1 Hz
 * extra, a network fix indoors) is judged on the geometry like any other ([carriesDoppler]).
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

    /** Smoothed speed at the moving end of a stop-edge pair from which it counts half its time
     *  ([pairMovingMillis]). */
    const val STOP_EDGE_MOVING_MPS = 2.0

    /** A Doppler reading under this at both ends of a pair is a receiver at rest (a phone lying still
     *  reads 0.07 m/s with a maximum of 0.235 m/s in the owner's fused trip; a walk's median is 1.33). */
    const val DOPPLER_STILL_MAX_MPS = 0.28f

    /** The Doppler rule applies to dense pairs only: two readings 7 s apart say nothing of the 7 s
     *  between them (a walker pausing at a crossing and moving off reads low at both ends). */
    const val DOPPLER_STILL_MAX_PAIR_MILLIS = 2_000L

    /** A run of still pairs counts as a stop from this duration: past the longest dip of a walking
     *  Doppler (11 s), whose exact zeros would otherwise cost the walk its distance. */
    const val DOPPLER_STILL_MIN_RUN_MILLIS = 15_000L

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
        val resting = restingPairs(points, track)
        val dopplerKnown = carriesDoppler(points)
        val stopped = ShortStops.pairs(points, 0)
        val holes = HoleChords.contexts(points)
        for (i in 1 until points.size) {
            val end = End(track.lat[i], track.lon[i], track.headingDeg(i), track.speedMps[i])
            val start = End(track.lat[i - 1], track.lon[i - 1], track.headingDeg(i - 1), track.speedMps[i - 1])
            val pair = pairTotals(points, i, holes::get, start, end, resting[i], stopped[i], dopplerKnown)
            distance += pair.distanceMeters
            moving += pair.movingTimeMillis
        }
        return TripTotals(distance, moving)
    }

    /** One end of a pair as the smoothing draws it: position, heading ([SmoothedTrack.headingDeg]) and speed. */
    internal class End(
        val lat: Double,
        val lon: Double,
        val heading: Float?,
        val speedMps: Double,
    )

    /**
     * Counted distance and moving time of the pair (`points[index - 1]`, `points[index]`) drawn from [start] to [end], the one
     * per-pair rule of the stored ([of]) and live ([LiveSmoothedTotals]) totals: a hole crossed while moving counts its chord
     * and its span ([HoleChords]); otherwise [pairDistanceMeters] and [pairMovingMillis], none of it for a resting pair
     * ([restingPairs], or inside a frozen run, [HoleChords.Context.frozen]) and no time for a short stop ([ShortStops]).
     * [contextOf]: [HoleChords.Context] by index.
     */
    internal fun pairTotals(
        points: List<TrackPointEntity>,
        index: Int,
        contextOf: (Int) -> HoleChords.Context,
        start: End,
        end: End,
        resting: Boolean,
        stopped: Boolean,
        dopplerKnown: Boolean,
    ): TripTotals {
        val a = points[index - 1]
        val b = points[index]
        if (b.ts - a.ts > MAX_MOVING_GAP_MILLIS || contextOf(index - 1).frozen) {
            val chord = HoleChords.chordMeters(a, start.lat, start.lon, b, end.lat, end.lon)
            HoleChords.credit(points, index, contextOf, chord)?.let { return it }
        }
        val rests = resting || contextOf(index).frozen
        val pair = pairDistanceMeters(a, start.lat, start.lon, start.heading, b, end.lat, end.lon, end.heading)
        val moving = pairMovingMillis(a, b, pair, rests || stopped, start.speedMps, end.speedMps, dopplerKnown)
        return TripTotals(countedDistance(pair, rests), moving)
    }

    /**
     * Distance credited to the consecutive pair ([a], [b]) drawn at the smoothed positions and headings
     * given (`SmoothedTrack.headingDeg`): the chord ([pairDistanceMeters] without headings) stretched to
     * the length of the curve the map draws between them ([HeadingCurves.lengthRatio]).
     */
    internal fun pairDistanceMeters(
        a: TrackPointEntity,
        aLat: Double,
        aLon: Double,
        aHeading: Float?,
        b: TrackPointEntity,
        bLat: Double,
        bLon: Double,
        bHeading: Float?,
    ): Double {
        val chord = pairDistanceMeters(a, aLat, aLon, b, bLat, bLon)
        if (chord == 0.0 || aHeading == null || bHeading == null) return chord
        val from = HeadingCurves.End(aLat, aLon, aHeading, a.speedMps, a.segment, a.ts)
        val to = HeadingCurves.End(bLat, bLon, bHeading, b.speedMps, b.segment, b.ts)
        return chord * HeadingCurves.lengthRatio(from, to)
    }

    /** Distance credited to the consecutive pair ([a], [b]) drawn as a chord between the smoothed
     *  positions given. */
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

    /**
     * Moving time credited to the consecutive pair ([a], [b]) whose [pairDistanceMeters] is given, the
     * smoothed geometry moving at [aSpeedMps] and [bSpeedMps] at its ends. A moving pair at a stop's edge
     * (one end under [MOVING_SPEED_MPS], the other already at [STOP_EDGE_MOVING_MPS] or more) counts half
     * its time: the start (or the stop) lies somewhere inside the pair, half way on average, and counting
     * all of it added half an interval per stop edge, which a 3 s or 7 s cadence turns into a few percent
     * of a drive's moving time (bench: FLP-like drives at 3 s +2.4 -> +0.4 %, real drives at 7 s +1.3 ->
     * +0.1 %). Under [STOP_EDGE_MOVING_MPS] a walker's pair keeps its full time: halving there too cost
     * the FLP-like walk moving time it already lacks (-4.1 -> -4.9 % at 1 s). [dopplerKnown]: the trip carries a
     * Doppler speed somewhere ([carriesDoppler]); without one every pair keeps its whole time (the gap rule).
     */
    internal fun pairMovingMillis(
        a: TrackPointEntity,
        b: TrackPointEntity,
        pairDistanceMeters: Double,
        resting: Boolean,
        aSpeedMps: Double,
        bSpeedMps: Double,
        dopplerKnown: Boolean,
    ): Long {
        val dt = movingTimeContributionMillis(b.ts - a.ts)
        if (dt == 0L) return 0L
        if (!dopplerKnown) return dt
        if (resting || !movedOver(pairDistanceMeters, dt)) return 0L
        val stopEdge = minOf(aSpeedMps, bSpeedMps) < MOVING_SPEED_MPS && maxOf(aSpeedMps, bSpeedMps) >= STOP_EDGE_MOVING_MPS
        return if (stopEdge) dt / 2 else dt
    }

    /**
     * The part of a pair's [pairDistanceMeters] that counts: none of it for a pair at rest (see
     * [restingPairs]), all of it otherwise.
     */
    internal fun countedDistance(
        pairDistanceMeters: Double,
        resting: Boolean,
    ): Double = if (resting) 0.0 else pairDistanceMeters

    /**
     * For each point [track] covers (from its `fromIndex` on, [points] being the list it was computed
     * from), whether the pair into it is at rest: a Doppler-still run ([restingPairs] of the points), or
     * a step inside a long stillness the smoother collapsed ([SmoothedTrack.longStillStep]), whatever the
     * interval. The second covers the sparse pairs of a stop (a fused provider indoors delivers 3-9 s
     * apart at times), which the Doppler rule cannot judge: in a full smoothing their collapsed
     * distance is already near zero, while a live tail ([LiveSmoothedTotals]) collapses each window to
     * its own mean and would count the shift between two windows as distance.
     */
    internal fun restingPairs(
        points: List<TrackPointEntity>,
        track: SmoothedTrack,
    ): BooleanArray {
        val resting = restingPairs(points, track.fromIndex)
        for (k in resting.indices) resting[k] = resting[k] || track.longStillStep[k]
        return resting
    }

    /**
     * For each point [j] from [from] on, whether the pair ([j] - 1, [j]) is at rest: a pair of the dense
     * kind (at most [DOPPLER_STILL_MAX_PAIR_MILLIS] apart) whose Doppler reads below
     * [DOPPLER_STILL_MAX_MPS] at both ends, inside a run of such pairs lasting at least
     * [DOPPLER_STILL_MIN_RUN_MILLIS]. The run length is what tells a stop from a dip of a walking Doppler
     * (up to 11 s in the owner's fused trip, read at exactly 0 while the phone moved). A fix without speed passes (a
     * pair needs one reading). A pair touching a walk the positions show ([PositionWalks]) never rests: the Doppler
     * missed that walk. A pair inside a coast the positions deny ([CoastingSpeed]) rests: the Doppler invented it. The first
     * entry of the result is the pair into [from]; a run begun before it is measured from
     * [from] - 1.
     */
    internal fun restingPairs(
        points: List<TrackPointEntity>,
        from: Int,
    ): BooleanArray {
        val resting = BooleanArray(points.size - from)
        var j = maxOf(1, from)
        while (j < points.size) {
            if (!stillPair(points[j - 1], points[j])) {
                j++
                continue
            }
            var end = j
            while (end + 1 < points.size && stillPair(points[end], points[end + 1])) end++
            if (points[end].ts - points[j - 1].ts >= DOPPLER_STILL_MIN_RUN_MILLIS) {
                for (m in j..end) resting[m - from] = true
            }
            j = end + 1
        }
        val walks = PositionWalks.of(points)
        val coasts = CoastingSpeed.of(points)
        for (m in maxOf(1, from) until points.size) {
            if (coasts[m - 1] && coasts[m]) resting[m - from] = true
            if (walks[m - 1] || walks[m]) resting[m - from] = false
        }
        return resting
    }

    private fun stillPair(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ): Boolean {
        val dt = b.ts - a.ts
        val speedA = a.speedMps
        val speedB = b.speedMps
        return dt in 1..DOPPLER_STILL_MAX_PAIR_MILLIS && (speedA != null || speedB != null) &&
            (speedA ?: 0f) < DOPPLER_STILL_MAX_MPS && (speedB ?: 0f) < DOPPLER_STILL_MAX_MPS
    }

    /** Whether any of [points] carries a Doppler speed: the trip's pairs are judged on the smoothed geometry
     *  ([pairMovingMillis]), the pairs touching a fix without speed included. */
    internal fun carriesDoppler(points: List<TrackPointEntity>): Boolean = points.any { it.speedMps != null }

    /** True when [distanceMeters] covered in [dtMillis] is at least [MOVING_SPEED_MPS]. */
    internal fun movedOver(
        distanceMeters: Double,
        dtMillis: Long,
    ): Boolean = dtMillis > 0L && distanceMeters >= MOVING_SPEED_MPS * dtMillis / 1000.0
}
