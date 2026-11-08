package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.fieldlab.FixFateTracker
import com.personaltrack.recording.FixPipeline
import java.io.File

/**
 * What the app decided on the phone (the field log, [FieldLogTrip]) against what today's recorder decides on the same
 * delivered fixes under the same logged schedule ([OwnerTripReplay]'s recorder path, observed fix by fix through
 * [observe]). Both sides are classified by the production [FixFateTracker]. Writes `fieldlog_compare.csv`
 * (`ts_ms,received_ms,interval_ms,app,replay`) and returns the `fieldlog` block of `metrics.json`: per-fate counts on
 * each side, the confusion pairs where they differ, and the final stored sets (the archive's GPX against the replay's
 * stored points, by fix time).
 */
internal class FieldLogComparison(
    private val log: FieldLogTrip,
    private val schedule: OwnerTripSchedule,
) {
    val delivered: List<TrackPointEntity> = log.delivered.map { it.point }

    /** The settings each delivered fix is replayed under: as it ran on the phone ([FieldLogTrip.settingsPerFix]), unless
     *  a schedule file replaced the logged timeline. */
    private val perFix: List<OwnerTripSchedule.Entry> =
        if (schedule.source == "fieldlog") log.settingsPerFix() else log.delivered.map { schedule.at(it.point.ts) }

    fun settingAt(index: Int): OwnerTripSchedule.Entry = perFix[index]

    private val tracker = FixFateTracker()
    private val replayFates = arrayOfNulls<String>(log.delivered.size)

    fun observe(
        index: Int,
        outcome: FixPipeline.Outcome,
    ) {
        val p = delivered[index]
        replayFates[index] = tracker.classify(p.ts, p.accuracyMeters, outcome).fate.code
    }

    fun metrics(
        out: File,
        replayStored: List<TrackPointEntity>,
    ): Map<String, Any?> {
        File(out, "fieldlog_compare.csv").printWriter().use { w ->
            w.println("ts_ms,received_ms,interval_ms,app,replay")
            for ((i, f) in log.delivered.withIndex()) {
                w.println("${f.point.ts},${f.receivedAt},${f.intervalMillis},${f.result},${replayFates[i] ?: ""}")
            }
        }
        val pairs = log.delivered.indices.map { log.delivered[it].result to (replayFates[it] ?: "none") }
        val appStored = log.gpx?.points?.map { it.ts }?.toSet()
        val replayTs = replayStored.map { it.ts }.toSet()
        return mapOf(
            "delivered" to log.delivered.size,
            "records" to log.counts.toSortedMap(),
            "settings_changes" to log.settings.map { "${it.source} ${it.intervalSeconds}s ultra=${it.ultra} autopause=${it.autoPause}" },
            "interval_mismatches" to log.delivered.indices.count { perFix[it].effectiveIntervalMillis != log.delivered[it].intervalMillis },
            "app_fates" to pairs.groupingBy { it.first }.eachCount().toSortedMap(),
            "replay_fates" to pairs.groupingBy { it.second }.eachCount().toSortedMap(),
            "agree" to pairs.count { it.first == it.second },
            "disagree" to pairs.filter { it.first != it.second }.groupingBy { "${it.first}>${it.second}" }.eachCount().toSortedMap(),
            "app_stored_final" to appStored?.size,
            "replay_stored_final" to replayTs.size,
            "stored_both" to appStored?.count { it in replayTs },
            "stored_app_only" to appStored?.count { it !in replayTs },
            "stored_replay_only" to appStored?.let { app -> replayTs.count { it !in app } },
        )
    }
}
