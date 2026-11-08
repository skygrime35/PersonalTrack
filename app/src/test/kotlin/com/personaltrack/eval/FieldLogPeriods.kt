package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import java.io.File

/**
 * The settings periods of a preprod field log ([FieldLogTrip]) as regression-matrix sources ([OwnerTripMatrix.Source]):
 * the fixes the phone delivered while one logged setting was in force, each period a trip of its own whose reference
 * schedule is that setting, so [OwnerTripVariants] replays it under its own setting (`ref`) and under every other one its
 * fixes can stand for (never upsampled). A random settings mode run then compares the settings on identical ground, one
 * period at a time, each period starting from a fresh recorder.
 *
 * A delivered fix whose time is not after the previous one's is left out (the recorder refuses it as a duplicate, and
 * [OwnerTripVariants.resample] needs ascending times); a period with fewer than [MIN_FIXES] fixes is skipped.
 */
internal object FieldLogPeriods {
    const val MIN_FIXES = 10

    class Period(
        val index: Int,
        val entry: OwnerTripSchedule.Entry,
        val fixes: List<TrackPointEntity>,
    ) {
        /** `p<NN>-<interval>s[U]<+ap|-ap>`: the period's position in the log and its setting. */
        val tag: String
            get() =
                "p%02d-%ds%s%s".format(index, entry.intervalSeconds, if (entry.ultra) "U" else "", if (entry.autoPause) "+ap" else "-ap")
    }

    /** One period per run of delivered fixes under the same settings ([FieldLogTrip.settingsPerFix]), numbered in order. */
    fun of(log: FieldLogTrip): List<Period> {
        val perFix = log.settingsPerFix()
        val runs = ArrayList<IntRange>()
        var start = 0
        for (i in 1..perFix.size) {
            if (i == perFix.size || perFix[i].copy(fromTs = 0) != perFix[start].copy(fromTs = 0)) {
                runs += start until i
                start = i
            }
        }
        return runs.mapIndexedNotNull { k, run ->
            val fixes = ascending(run.map { log.delivered[it].point.copy(segment = 0) })
            if (fixes.size < MIN_FIXES) null else Period(k, perFix[run.first].copy(fromTs = fixes.first().ts), fixes)
        }
    }

    /** The matrix sources of [file] (a trip archive or a bare log), named `<stem>-<period tag>`. */
    fun sources(file: File): List<OwnerTripMatrix.Source> {
        val stem = file.name.substringBeforeLast('.')
        return of(FieldLogTrip.read(file)).map { p ->
            OwnerTripMatrix.Source(
                stem = "$stem-${p.tag}",
                trip = OwnerTripGpx.Trip("$stem ${p.tag}", p.fixes, 1, 0),
                reference = OwnerTripSchedule(listOf(p.entry), "fieldlog period"),
                scheduleSource = "field log $file, period ${p.index}",
            )
        }
    }

    private fun ascending(points: List<TrackPointEntity>): List<TrackPointEntity> {
        val out = ArrayList<TrackPointEntity>(points.size)
        for (p in points) if (out.isEmpty() || p.ts > out.last().ts) out += p
        return out
    }
}
