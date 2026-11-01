package com.personaltrack.fieldlab

import com.personaltrack.recording.FixPipeline
import com.personaltrack.recording.TrackPointProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

class FieldLogWriterTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 0L

    private fun writer(
        file: File,
        cap: Long = FieldLogWriter.DEFAULT_CAP_BYTES,
    ) = FieldLogWriter(file, cap, flushEveryMillis = 30_000, clock = { now })

    @Test
    fun `records are one JSON object per line, nulls omitted, non-ASCII escaped`() {
        val file = File(tmp.root, "1.ndjson")
        val fix = FieldFix(time = 1_000, elapsedRealtimeNanos = 5, lat = 48.5, lon = 2.25, accuracy = 4f, provider = "fué\"d")
        val result = FixFateTracker.Result(FixFateTracker.Fate.STORED, released = 0, paused = false, resumed = false, pauseAnchorTs = null)
        writer(file).apply {
            append(FieldLogRecords.fix(7, fix, 3_000, result), essential = false)
            append(FieldLogRecords.settings(8, "random", com.personaltrack.data.settings.RecordingSettings(12, true, false)))
            close()
        }
        val lines = file.readLines()
        assertEquals(
            "{\"t\":\"fix\",\"w\":7,\"time\":1000,\"ern\":5,\"lat\":48.5,\"lon\":2.25,\"acc\":4.0,\"prov\":\"fu\\u00e9\\\"d\"," +
                "\"int\":3000,\"res\":\"stored\"}",
            lines[0],
        )
        assertEquals("{\"t\":\"settings\",\"w\":8,\"src\":\"random\",\"interval\":12,\"ultra\":true,\"autopause\":false}", lines[1])
    }

    @Test
    fun `buffered until the flush period, a flush or a close`() {
        val file = File(tmp.root, "2.ndjson")
        val w = writer(file)
        w.append(FieldLogRecords.service(0, "create"))
        assertEquals(0L, file.length())
        now = 29_999
        w.append(FieldLogRecords.service(now, "start", false))
        assertEquals(0L, file.length())
        now = 30_000
        w.append(FieldLogRecords.battery(now, 80, false, false))
        assertEquals(3, file.readLines().size)
        w.append(FieldLogRecords.pause(now, 1L))
        w.flush()
        assertEquals(4, file.readLines().size)
        w.append(FieldLogRecords.resume(now, 2))
        w.close()
        assertEquals(5, file.readLines().size)
    }

    @Test
    fun `cap drops fix records with one cap record, keeps essential ones, and counts what a reopened file holds`() {
        val file = File(tmp.root, "3.ndjson")
        val fix = FieldFix(time = 1, elapsedRealtimeNanos = 1, lat = 1.0, lon = 1.0)
        val held = FixFateTracker.Result(FixFateTracker.Fate.HELD, 0, false, false, null)
        val w = writer(file, cap = 1_000)
        repeat(50) { w.append(FieldLogRecords.fix(it.toLong(), fix, 1_000, held), essential = false) }
        assertTrue(w.capped)
        w.append(FieldLogRecords.service(1, "destroy"))
        w.close()
        val lines = file.readLines()
        assertEquals(1, lines.count { it.startsWith("{\"t\":\"cap\"") })
        assertTrue(lines.last().contains("destroy"))
        assertTrue(file.length() <= 1_000 + FieldLogWriter.ESSENTIAL_RESERVE_BYTES)
        assertTrue(lines.count { it.contains("\"fix\"") } in 1 until 50)
        assertEquals(50L - lines.count { it.contains("\"fix\"") }, w.droppedFixes)

        val reopened = writer(file, cap = 1_000)
        reopened.append(FieldLogRecords.fix(99, fix, 1_000, held), essential = false)
        reopened.close()
        assertTrue(reopened.capped)
        assertFalse(file.readLines().any { it.contains("\"w\":99") })
    }

    /** 10 h at 1 Hz through the real pipeline: what the log adds per fix (classification, formatting, buffered write). */
    @Test
    fun `ten hours at 1 Hz stay small and cheap`() {
        val file = File(tmp.root, "10h.ndjson")
        val pipeline = FixPipeline()
        val fates = FixFateTracker()
        val w = FieldLogWriter(file, flushEveryMillis = 30_000, clock = { now })
        var logNanos = 0L
        val n = 36_000
        for (i in 0 until n) {
            now = 1_700_000_000_000L + i * 1_000L
            // A loop of 5 km walked at 1.4 m/s with a 10-minute stop every hour.
            val stopped = i % 3_600 < 600
            val angle = (if (stopped) 0 else i) * 1.4 / 5_000.0 * 2 * Math.PI
            val fix =
                FieldFix(
                    time = now,
                    elapsedRealtimeNanos = i * 1_000_000_000L,
                    lat = 48.0 + 0.007 * sin(angle),
                    lon = 2.0 + 0.01 * cos(angle),
                    altitude = 120.0,
                    accuracy = 4f + (i % 7),
                    verticalAccuracy = 6f,
                    speed = if (stopped) 0.1f else 1.4f,
                    speedAccuracy = 0.5f,
                    bearing = (i % 360).toFloat(),
                    bearingAccuracy = 10f,
                    provider = "fused",
                )
            val outcome = pipeline.onFix(TrackPointProcessor.RawFix(fix.lat, fix.lon, fix.time, fix.accuracy, speedMps = fix.speed), 1_000L)
            val t0 = System.nanoTime()
            val result = fates.classify(fix.time, fix.accuracy, outcome)
            w.append(FieldLogRecords.fix(now, fix, 1_000L, result), essential = false)
            if (result.paused) {
                w.append(FieldLogRecords.pause(now, result.pauseAnchorTs))
                w.flush()
            }
            logNanos += System.nanoTime() - t0
        }
        w.close()
        val bytes = file.length()
        val perFixMicros = logNanos / 1_000.0 / n
        println("field log 10 h at 1 Hz: $bytes bytes (${bytes / n} per fix), ${logNanos / 1_000_000} ms total, $perFixMicros us per fix")
        assertEquals(n, file.readLines().count { it.startsWith("{\"t\":\"fix\"") })
        assertTrue("10 h at 1 Hz must stay well under the cap: $bytes", bytes < 20L * 1024 * 1024)
        // Generous bound for a loaded CI host; the phone budget is 1 s per fix.
        assertTrue("logging must stay cheap: $perFixMicros us per fix", perFixMicros < 500)
    }
}
