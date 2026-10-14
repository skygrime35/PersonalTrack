package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.core.movingTimeContributionMillis
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.map.TrackCurves
import com.personaltrack.map.toTrackPoint
import com.personaltrack.recording.baseline.Baseline020AutoPause
import com.personaltrack.recording.baseline.Baseline020Processor
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.smoothing.LegacyTrackSmoother
import com.personaltrack.stats.smoothing.SmoothedTotals

/** What one recording pipeline made of a fix stream. */
internal class ReplayResult(
    /** The trip's points as the database holds them at stop (purges applied). */
    val stored: List<TrackPointEntity>,
    /** What a map draws with the default "Smoothed tracks" setting: the presented points, one per
     *  stored point. */
    val drawn: List<TrackPointEntity>,
    /** The live figures just before stop (notification, Record screen). */
    val liveDistanceMeters: Double,
    val liveMovingMillis: Long,
    /** The figures stored at stop. */
    val finalDistanceMeters: Double,
    val finalMovingMillis: Long,
    /** Live dot position after each delivered fix, in delivery order (lat, lon pairs). */
    val dotLat: DoubleArray,
    val dotLon: DoubleArray,
    /** The line the map hands MapLibre: [drawn] plus the vertices [TrackCurves] inserts between two
     *  of its points. */
    val line: List<TrackPointEntity> = drawnLine(drawn),
)

/**
 * The 0.21 recorder, driven the way [RecordingService.handleFix] and `cleanUpStationaryJitter`
 * drive it: the production [FixPipeline] for every decision, a plain list standing in for Room,
 * the purge applied at the pause edge (synchronously: the service's is asynchronous, but no fix is
 * stored while paused, so the order is the same), [TripFinalizer] at stop and the production
 * [TrackPresenter] for the drawn trace.
 *
 * [releaseDeparture] false emulates 0.21.0, which stored nothing of what was received while
 * auto-paused: only the resuming fix of an [FixPipeline.Outcome.stored] is kept. [autoPause] is the
 * user setting ([FixPipeline.autoPauseEnabled]).
 */
internal fun replayCurrent(
    fixes: List<TrackPointEntity>,
    intervalMillis: Long,
    releaseDeparture: Boolean = true,
    autoPause: Boolean = true,
): ReplayResult {
    val pipeline = FixPipeline().apply { autoPauseEnabled = autoPause }
    val db = ArrayList<TrackPointEntity>()
    val dotLat = DoubleArray(fixes.size)
    val dotLon = DoubleArray(fixes.size)
    fixes.forEachIndexed { index, fix ->
        val outcome = pipeline.onFix(fix.toRawFix(), intervalMillis)
        dotLat[index] = outcome.display.lat
        dotLon[index] = outcome.display.lon
        outcome.pauseAnchorTs?.let { anchorTs ->
            val safeAfterTs = pipeline.safePurgeAfterTs(db.toList(), anchorTs)
            db.removeAll { it.ts > safeAfterTs }
            pipeline.onPurged(db.toList())
        }
        val stored = if (releaseDeparture) outcome.stored else outcome.stored.takeLast(1)
        stored.forEach { db += it.point.copy(tripId = 1L) }
    }
    val final = TripFinalizer.finalize(fixes.first().ts, db)
    return ReplayResult(
        stored = db.toList(),
        drawn = TrackPresenter().present(db, smoothed = true),
        liveDistanceMeters = pipeline.processor.currentDistanceMeters,
        liveMovingMillis = pipeline.processor.currentMovingTimeMillis,
        finalDistanceMeters = final.distanceMeters,
        finalMovingMillis = final.movingTimeMillis,
        dotLat = dotLat,
        dotLon = dotLon,
    )
}

/**
 * A trip as an older recorder stored it ([stored], one trip, ts-ascending), as the app shows it now:
 * the production [TrackPresenter] for the drawn trace, and the totals a trip operation (crop, split,
 * merge) would recompute and store ([SmoothedTotals]), reported as both live and final.
 */
internal fun presentStored(stored: List<TrackPointEntity>): ReplayResult {
    val totals = SmoothedTotals.of(stored)
    return ReplayResult(
        stored = stored,
        drawn = TrackPresenter().present(stored, smoothed = true),
        liveDistanceMeters = totals.distanceMeters,
        liveMovingMillis = totals.movingTimeMillis,
        finalDistanceMeters = totals.distanceMeters,
        finalMovingMillis = totals.movingTimeMillis,
        dotLat = DoubleArray(stored.size) { stored[it].lat },
        dotLon = DoubleArray(stored.size) { stored[it].lon },
    )
}

/** [presented] as the map's line geometry ([TrackCurves]), back as entities for the metrics. */
internal fun drawnLine(presented: List<TrackPointEntity>): List<TrackPointEntity> =
    TrackCurves.densify(presented.map { it.toTrackPoint() }).map {
        TrackPointEntity(
            tripId = 1L,
            ts = requireNotNull(it.ts),
            lat = it.lat,
            lon = it.lon,
            segment = it.segment,
            speedMps = it.speedMps,
            altitude = it.altitude,
        )
    }

/**
 * The 0.20.0 recorder (production 0.18.0's), driven the way 0.20.0's `handleFix` drove it: accuracy
 * ceiling first (the dot froze there), auto-pause, stationary escape hatch, processor, the per-fix
 * anchor resync of a segment entered through a break, and 0.20.0's purge rule. Distance and moving
 * time are 0.20.0's raw fix-to-fix sums (its `TripFinalizer`); the drawn trace is its display
 * smoother ([LegacyTrackSmoother]).
 */
internal fun replayBaseline020(
    fixes: List<TrackPointEntity>,
    intervalMillis: Long,
    ultra: Boolean,
): ReplayResult {
    val processor = Baseline020Processor(ultra)
    val autoPause = Baseline020AutoPause()
    val displayGate = DisplayPositionGate()
    val db = ArrayList<TrackPointEntity>()
    val dotLat = DoubleArray(fixes.size)
    val dotLon = DoubleArray(fixes.size)
    var dot: DisplayPositionGate.DisplayPosition? = null
    var wasPaused = false
    var segmentNeedingAnchorSync = -1
    fixes.forEachIndexed { index, fix ->
        val accuracy = fix.accuracyMeters
        if (accuracy == null || accuracy <= processor.maxAccuracyMeters) {
            val paused = autoPause.onFix(fix.lat, fix.lon, fix.ts, accuracy, fix.speedMps)
            val justPaused = paused && !wasPaused
            wasPaused = paused
            dot = displayGate.update(fix.lat, fix.lon, accuracy, fix.speedMps)
            if (paused) {
                if (justPaused) {
                    val safeAfterTs = baseline020SafeAfterTs(db, autoPause.anchorTimestampMillis)
                    db.removeAll { it.ts > safeAfterTs }
                    processor.seed(db)
                }
            } else if (!autoPause.isWithinStationaryEscapeHatch(fix.lat, fix.lon, accuracy)) {
                val segmentBefore = processor.activeSegment
                processor.process(fix.lat, fix.lon, fix.ts, accuracy, fix.speedMps, intervalMillis)?.let { segment ->
                    if (segment != segmentBefore) segmentNeedingAnchorSync = segment
                    if (segment == segmentNeedingAnchorSync) autoPause.forceAnchor(fix.lat, fix.lon, fix.ts)
                    db += fix.copy(segment = segment)
                }
            }
        }
        dotLat[index] = dot?.lat ?: Double.NaN
        dotLon[index] = dot?.lon ?: Double.NaN
    }
    val (distance, moving) = baseline020Totals(db)
    return ReplayResult(
        db.toList(),
        LegacyTrackSmoother.smooth(db),
        processor.currentDistanceMeters,
        moving,
        distance,
        moving,
        dotLat,
        dotLon,
    )
}

/** 0.20.0's `StationaryPurgeAnchor`: the current-segment protection only. */
private fun baseline020SafeAfterTs(
    points: List<TrackPointEntity>,
    anchorTs: Long,
): Long {
    val currentSegment = points.lastOrNull()?.segment ?: return anchorTs
    val segmentPoints = points.filter { it.segment == currentSegment }
    return if (anchorTs < segmentPoints.first().ts) segmentPoints.last().ts else anchorTs
}

/** 0.20.0's `TripFinalizer`: plausible fix-to-fix distance and gap-rule moving time, per segment. */
private fun baseline020Totals(points: List<TrackPointEntity>): Pair<Double, Long> {
    var distance = 0.0
    var moving = 0L
    for (i in 1 until points.size) {
        val a = points[i - 1]
        val b = points[i]
        if (a.segment != b.segment) continue
        distance += Geo.plausibleDistanceMeters(a.lat, a.lon, a.ts, b.lat, b.lon, b.ts)
        moving += movingTimeContributionMillis(b.ts - a.ts)
    }
    return distance to moving
}

internal fun TrackPointEntity.toRawFix() =
    TrackPointProcessor.RawFix(
        lat = lat,
        lon = lon,
        ts = ts,
        accuracyMeters = accuracyMeters,
        altitude = altitude,
        speedMps = speedMps,
        speedAccuracyMps = speedAccuracyMps,
        bearingDeg = bearingDeg,
    )
