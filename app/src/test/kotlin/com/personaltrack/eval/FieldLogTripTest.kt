package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.gpx.GpxWriter
import com.personaltrack.data.settings.RecordingSettings
import com.personaltrack.fieldlab.ExitInfo
import com.personaltrack.fieldlab.ExitReasons
import com.personaltrack.fieldlab.FieldFix
import com.personaltrack.fieldlab.FieldLabZip
import com.personaltrack.fieldlab.FieldLogRecords
import com.personaltrack.fieldlab.FixFateTracker
import com.personaltrack.recording.FixPipeline
import com.personaltrack.recording.TrackPointProcessor.RawFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [FieldLogTrip] on a synthetic field log written by the production record format, as the phone would: a walk, a stop
 * long enough to auto-pause, a departure, with a random settings change mid-way (7 s with auto-pause, then 3 s with
 * auto-pause and ultra-precision).
 */
class FieldLogTripTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val build = FieldLogRecords.BuildInfo("0.25.11-preprod", 83, "abc1234", "preprod", "Test Phone", 35, "15")
    private val t0 = 1_760_000_000_000L
    private val changeAt = t0 + 400_000

    /** Records the trip through the real pipeline, logging every record; returns the log lines and the stored points. The
     *  settings record is logged [recordLeadMillis] before the first fix that runs under the new settings. */
    private fun record(
        recordLeadMillis: Long = 500,
        autoPauseAfter: Boolean = true,
    ): Pair<List<String>, List<TrackPointEntity>> {
        val lines = arrayListOf(FieldLogRecords.session(t0 - 2, 1, build), FieldLogRecords.service(t0 - 2, "start", true))
        lines += FieldLogRecords.settings(t0 - 1, "start", RecordingSettings(7, false, true))
        val pipeline = FixPipeline()
        val tracker = FixFateTracker()
        val stored = ArrayList<TrackPointEntity>()
        var ts = t0
        var lat = 48.0
        var settingsLogged = false
        while (ts < t0 + 900_000) {
            if (!settingsLogged && ts >= changeAt - recordLeadMillis) {
                lines += FieldLogRecords.settings(ts - 100, "random", RecordingSettings(3, true, autoPauseAfter))
                settingsLogged = true
            }
            val interval = if (ts >= changeAt) 1_000L else 7_000L
            pipeline.autoPauseEnabled = ts < changeAt || autoPauseAfter
            val moving = ts < t0 + 200_000 || ts > t0 + 500_000
            if (moving) lat += 1.4 * interval / 1_000 / 111_000
            val fix = FieldFix(ts, ts * 1_000, lat, 2.0, accuracy = 4f, speed = if (moving) 1.4f else 0f, speedAccuracy = 0.3f)
            val outcome =
                pipeline.onFix(
                    RawFix(fix.lat, fix.lon, fix.time, fix.accuracy, speedMps = fix.speed, speedAccuracyMps = 0.3f),
                    interval,
                )
            outcome.pauseAnchorTs?.let { anchor ->
                val safe = pipeline.safePurgeAfterTs(stored.toList(), anchor)
                lines += FieldLogRecords.purge(ts, safe, stored.count { it.ts > safe })
                stored.removeAll { it.ts > safe }
                pipeline.onPurged(stored.toList())
            }
            stored += outcome.stored.map { it.point.copy(tripId = 1L) }
            val result = tracker.classify(ts, fix.accuracy, outcome)
            lines += FieldLogRecords.fix(ts + 200, fix, interval, result)
            if (result.paused) lines += FieldLogRecords.pause(ts + 200, result.pauseAnchorTs)
            if (result.resumed) lines += FieldLogRecords.resume(ts + 200, result.released)
            ts += interval
        }
        lines += FieldLogRecords.service(ts, "destroy")
        return lines to stored
    }

    private fun archive(
        recordLeadMillis: Long = 500,
        autoPauseAfter: Boolean = true,
    ): File {
        val (lines, stored) = record(recordLeadMillis, autoPauseAfter)
        val log = File(tmp.root, "1.ndjson").apply { writeText(lines.joinToString("\n", postfix = "\n")) }
        val trip = TripEntity(id = 1, name = "synthetic", startTs = t0)
        val zip = File(tmp.root, "trip.zip")
        zip.outputStream().use { out ->
            FieldLabZip.writeTrip(out, { GpxWriter.writeTrip(trip, stored, emptyList(), it) }, log, "{}\n")
        }
        return zip
    }

    @Test
    fun `reads delivered fixes, decisions and the logged schedule from the archive`() {
        val trip = FieldLogTrip.read(archive())
        assertTrue(trip.delivered.size > trip.gpx!!.points.size)
        assertTrue(trip.delivered.any { it.result == "held" })
        assertEquals(1, trip.counts["pause"])
        assertEquals(1, trip.counts["resume"])
        assertEquals(1, trip.counts["sticky_restart"])
        val schedule = trip.schedule()
        assertEquals("fieldlog", schedule.source)
        assertEquals(2, schedule.entries.size)
        assertEquals(trip.delivered.first { it.point.ts >= changeAt }.point.ts, schedule.entries[1].fromTs)
        assertEquals(1_000L, schedule.entries[1].effectiveIntervalMillis)
        assertEquals(0, trip.intervalMismatches())
    }

    @Test
    fun `a change logged before the recorder applies it takes effect at the first fix under the new interval`() {
        val trip = FieldLogTrip.read(archive(recordLeadMillis = 7_000))
        val firstNew = trip.delivered.first { it.point.ts >= changeAt }.point.ts
        val lagging = trip.delivered.last { it.point.ts < changeAt }
        assertTrue("the record precedes a fix still run at 7 s", lagging.receivedAt > trip.settings.last().at)
        assertEquals(firstNew, trip.schedule().entries[1].fromTs)
        assertEquals(7_000L, trip.settingsPerFix()[trip.delivered.indexOf(lagging)].effectiveIntervalMillis)
        assertEquals(0, trip.intervalMismatches())
        val schedule = trip.schedule()
        val comparison = FieldLogComparison(trip, schedule)
        val metrics = OwnerTripReplay(trip.gpx!!, schedule, emptyList(), File(tmp.root, "lag"), fieldLog = comparison).run()

        @Suppress("UNCHECKED_CAST")
        val f = metrics["fieldlog"] as Map<String, Any?>
        assertEquals(trip.delivered.size, f["agree"])
    }

    @Test
    fun `replaying the log under its schedule reproduces every decision and the stored set`() {
        val trip = FieldLogTrip.read(archive())
        val schedule = trip.schedule()
        val out = File(tmp.root, "replay")
        val metrics = OwnerTripReplay(trip.gpx!!, schedule, emptyList(), out, fieldLog = FieldLogComparison(trip, schedule)).run()

        @Suppress("UNCHECKED_CAST")
        val f = metrics["fieldlog"] as Map<String, Any?>
        assertEquals(trip.delivered.size, f["agree"])
        assertEquals(f["app_stored_final"], f["replay_stored_final"])
        assertEquals(0, f["stored_app_only"])
        assertEquals(0, f["stored_replay_only"])
        assertEquals(0, f["release_mismatches"])
        assertTrue((f["released_app"] as Int) > 0)
        assertEquals(trip.delivered.size + 1, File(out, "fieldlog_compare.csv").readLines().size)
    }

    @Test
    fun `auto-pause switched off while paused releases nothing, on the phone and in the replay`() {
        val trip = FieldLogTrip.read(archive(autoPauseAfter = false))
        assertEquals(1, trip.counts["resume"])
        assertEquals(0, trip.delivered.sumOf { it.released })
        val schedule = trip.schedule()
        val metrics =
            OwnerTripReplay(
                trip.gpx!!,
                schedule,
                emptyList(),
                File(tmp.root, "off"),
                fieldLog = FieldLogComparison(trip, schedule),
            ).run()

        @Suppress("UNCHECKED_CAST")
        val f = metrics["fieldlog"] as Map<String, Any?>
        assertEquals(trip.delivered.size, f["agree"])
        assertEquals(0, f["release_mismatches"])
        assertEquals(0, f["stored_app_only"])
        assertEquals(0, f["stored_replay_only"])
    }

    @Test
    fun `exit records are counted and otherwise ignored`() {
        val exit = ExitReasons.record(5, ExitInfo(4, 10, 0, 100, 1, 2, null, "p"))
        val log = FieldLogTrip.parse(sequenceOf(exit), null)
        assertEquals(1, log.counts["exit"])
        assertTrue(log.delivered.isEmpty())
    }
}
