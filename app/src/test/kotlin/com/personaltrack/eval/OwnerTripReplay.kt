package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.map.DashedJoins
import com.personaltrack.map.RenderedLine
import com.personaltrack.map.TrackCurves
import com.personaltrack.map.toTrackPoint
import com.personaltrack.recording.FixPipeline
import com.personaltrack.recording.TripFinalizer
import com.personaltrack.recording.toRawFix
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.smoothing.BearingConsistency
import com.personaltrack.stats.smoothing.BearingTally
import com.personaltrack.stats.smoothing.FakeBearing
import com.personaltrack.stats.smoothing.LiveSmoothedTotals
import com.personaltrack.stats.smoothing.PositionWalks
import com.personaltrack.stats.smoothing.RobustTrackSmoother
import com.personaltrack.stats.smoothing.ShortStops
import com.personaltrack.stats.smoothing.SmoothedTotals
import java.io.File

/**
 * One field trip (a PersonalTrack GPX export, [OwnerTripGpx]) through today's code, two ways:
 *
 * - **stored**: the points as the export holds them, presented the way the app shows an existing trip now
 *   ([TrackPresenter], [RobustTrackSmoother], [SmoothedTotals] / [TripFinalizer], [LiveSmoothedTotals] appended point by
 *   point, [TrackCurves], [RenderedLine], [DashedJoins]);
 * - **recorder**: the same points, segments erased, delivered one by one to the production [FixPipeline] with the
 *   settings of [schedule] in force at each fix (auto-pause, purge at the pause edge, departure release), the way
 *   `PipelineReplay.replayCurrent` drives it, then finalized and drawn like the stored path.
 *
 * With a preprod field log ([FieldLogComparison]) the recorder replays the fixes the phone delivered (not only the stored
 * ones), each under the settings it ran under on the phone ([FieldLogTrip.settingsPerFix]), and `fieldlog_compare.csv`
 * plus the `fieldlog` metrics set its decisions against the app's.
 *
 * Writes into [out] (never inside the repository; `scripts/eval/run_owner_trip.sh`): `input.csv`, `stored_*.csv`,
 * `recorder_*.csv` (`recorder_pairs.csv`: what the finalized totals credit each stored pair, for windowed checks),
 * `segments.csv`, `schedule.txt` and `metrics.json` (read by `scripts/eval/owner_trip.py`).
 */
internal class OwnerTripReplay(
    private val trip: OwnerTripGpx.Trip,
    private val schedule: OwnerTripSchedule,
    private val scheduleEvidence: List<String>,
    private val out: File,
    /** False skips the stored path (`stored` is then null in `metrics.json`): the matrix judges the recorder only. */
    private val withStored: Boolean = true,
    /** A preprod field log: the recorder replays its delivered fixes instead of the GPX points, compared fix by fix. */
    private val fieldLog: FieldLogComparison? = null,
) {
    private val points = trip.points

    fun run(): Map<String, Any?> {
        out.mkdirs()
        val walks = PositionWalks.of(points)
        OwnerTripOutput.writeInput(File(out, "input.csv"), points, walks, BooleanArray(points.size) { FakeBearing.isFake(points, it) })
        val stored = if (withStored) storedPath() else null
        val recorder = recorderPath()
        OwnerTripOutput.writeSegments(File(out, "segments.csv"), mapOf("input" to points, "recorder" to recorder.first))
        File(out, "schedule.txt").writeText(
            "# source: ${schedule.source}\n" + schedule.entries.joinToString("\n") + "\n" +
                scheduleEvidence.joinToString("\n") { "# $it" } + "\n",
        )
        val metrics =
            mapOf(
                "trip" to trip.name,
                "points" to points.size,
                "gpx_segments" to trip.segments,
                "skipped_points" to trip.skippedPoints,
                "first_ts" to points.first().ts,
                "last_ts" to points.last().ts,
                "schedule_source" to schedule.source,
                "schedule" to schedule.entries.map { it.toString() },
                "schedule_evidence" to scheduleEvidence,
                "position_walk_points" to walks.count { it },
                "stored" to stored,
                "recorder" to recorder.second,
                "fieldlog" to fieldLog?.metrics(out, recorder.first),
            )
        File(out, "metrics.json").writeText(BenchJson.write(metrics) + "\n")
        return metrics
    }

    private fun storedPath(): Map<String, Any?> {
        val track = RobustTrackSmoother.smooth(points)
        val presented = TrackPresenter().present(points, smoothed = true)
        val totals = SmoothedTotals.of(points, track)
        val final = TripFinalizer.finalize(points.first().ts, points)
        OwnerTripOutput.writeSmoothed(File(out, "stored_smoothed.csv"), points, presented, track)
        OwnerTripOutput.writePairs(File(out, "stored_pairs.csv"), points, track, ShortStops.pairs(points, 0))
        val live = LiveSmoothedTotals()
        val liveRows = ArrayList<LongArray>()
        points.forEachIndexed { i, p ->
            live.append(p)
            if (i == points.size - 1 || points[i + 1].ts / LIVE_STEP_MILLIS != p.ts / LIVE_STEP_MILLIS) {
                liveRows += longArrayOf(p.ts, live.distanceMeters.toLong(), live.movingTimeMillis)
            }
        }
        OwnerTripOutput.writeLive(File(out, "stored_live.csv"), liveRows)
        val tally = BearingTally().apply { advance(points, points.size) }.counts()
        return mapOf(
            "distance_m" to totals.distanceMeters,
            "moving_ms" to totals.movingTimeMillis,
            "final_distance_m" to final.distanceMeters,
            "final_moving_ms" to final.movingTimeMillis,
            "live_distance_m" to live.distanceMeters,
            "live_moving_ms" to live.movingTimeMillis,
            "bearing_tested" to tally[0],
            "bearing_rejected" to tally[1],
            "bearing_broken" to BearingConsistency.isBroken(tally),
            "fake_bearings" to points.indices.count { FakeBearing.isFake(points, it) },
        ) + drawn("stored", presented)
    }

    /** The recorder replay; returns its stored points and metrics. */
    private fun recorderPath(): Pair<List<TrackPointEntity>, Map<String, Any?>> {
        val pipeline = FixPipeline()
        val db = ArrayList<TrackPointEntity>()
        var pauses = 0
        var purged = 0
        val liveRows = ArrayList<LongArray>()
        val input = fieldLog?.delivered ?: points
        File(out, "recorder_events.csv").printWriter().use { ev ->
            ev.println("ts_ms,interval_ms,auto_pause,paused,stored_n,pause_anchor_ts,purged_n")
            input.forEachIndexed { i, raw ->
                val fix = raw.copy(segment = 0)
                val setting = fieldLog?.settingAt(i) ?: schedule.at(fix.ts)
                pipeline.autoPauseEnabled = setting.autoPause
                val o = pipeline.onFix(fix.toRawFix(), setting.effectiveIntervalMillis)
                fieldLog?.observe(i, o)
                var purgedNow = 0
                o.pauseAnchorTs?.let { anchor ->
                    val safe = pipeline.safePurgeAfterTs(db.toList(), anchor)
                    purgedNow = db.count { it.ts > safe }
                    db.removeAll { it.ts > safe }
                    pipeline.onPurged(db.toList())
                    pauses++
                }
                purged += purgedNow
                o.stored.forEach { db += it.point.copy(tripId = 1L) }
                ev.println(
                    "${fix.ts},${setting.effectiveIntervalMillis},${if (setting.autoPause) 1 else 0},${if (o.autoPaused) 1 else 0}," +
                        "${o.stored.size},${o.pauseAnchorTs ?: ""},$purgedNow",
                )
                if (i == input.size - 1 || input[i + 1].ts / LIVE_STEP_MILLIS != fix.ts / LIVE_STEP_MILLIS) {
                    val processor = pipeline.processor
                    liveRows += longArrayOf(fix.ts, processor.currentDistanceMeters.toLong(), processor.currentMovingTimeMillis)
                }
            }
        }
        OwnerTripOutput.writeLive(File(out, "recorder_live.csv"), liveRows)
        val final = TripFinalizer.finalize(input.first().ts, db)
        val presented = TrackPresenter().present(db, smoothed = true)
        OwnerTripOutput.writeStored(File(out, "recorder_stored.csv"), db, presented)
        OwnerTripOutput.writePairs(File(out, "recorder_pairs.csv"), db, RobustTrackSmoother.smooth(db), ShortStops.pairs(db, 0))
        val metrics =
            mapOf(
                "stored_points" to db.size,
                "segments" to db.map { it.segment }.distinct().size,
                "pauses" to pauses,
                "purged_points" to purged,
                "final_distance_m" to final.distanceMeters,
                "final_moving_ms" to final.movingTimeMillis,
                "live_distance_m" to pipeline.processor.currentDistanceMeters,
                "live_moving_ms" to pipeline.processor.currentMovingTimeMillis,
            ) + drawn("recorder", presented)
        return db to metrics
    }

    /** The drawn line of [presented]: full curved line and the trip detail's rendered line, written as CSVs. */
    private fun drawn(
        prefix: String,
        presented: List<TrackPointEntity>,
    ): Map<String, Any?> {
        val tps = presented.map { it.toTrackPoint() }
        val full = TrackCurves.densify(tps)
        val rendered = RenderedLine.of(tps)
        OwnerTripOutput.writeLine(File(out, "${prefix}_line.csv"), tps, full)
        OwnerTripOutput.writeLine(File(out, "${prefix}_rendered.csv"), tps, rendered)
        return mapOf(
            "segment_breaks" to (1 until tps.size).count { tps[it - 1].segment != tps[it].segment },
            "dashed_joins" to (1 until tps.size).count { DashedJoins.isDashed(tps[it - 1], tps[it]) },
            "line_vertices" to full.size,
            "rendered_vertices" to rendered.size,
        )
    }

    companion object {
        /** Live totals are sampled once per minute of trip time (and at the last point). */
        const val LIVE_STEP_MILLIS = 60_000L
    }
}
