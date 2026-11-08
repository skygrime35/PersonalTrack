package com.personaltrack.eval

import com.personaltrack.data.settings.RecordingSettings
import com.personaltrack.fieldlab.FieldFix
import com.personaltrack.fieldlab.FieldLogRecords
import com.personaltrack.fieldlab.FixFateTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** [FieldLogPeriods] on a synthetic log: 7 s with auto-pause, then ultra-precision without, then a period too short. */
class FieldLogPeriodsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1_760_000_000_000L
    private val stored = FixFateTracker.Result(FixFateTracker.Fate.STORED, 0, paused = false, resumed = false, pauseAnchorTs = null)

    private fun log(): File {
        val lines = arrayListOf(FieldLogRecords.settings(t0 - 1, "start", RecordingSettings(7, false, true)))
        var ts = t0

        fun fix(interval: Long) {
            lines += FieldLogRecords.fix(ts + 50, FieldFix(ts, ts * 1_000, 48.0 + (ts - t0) / 1e9, 2.0, accuracy = 4f), interval, stored)
        }
        repeat(40) {
            fix(7_000)
            ts += 7_000
        }
        lines += FieldLogRecords.settings(ts - 100, "random", RecordingSettings(12, true, false))
        repeat(300) {
            fix(1_000)
            if (it == 100) {
                ts -= 500
                fix(1_000)
                ts += 500
            }
            ts += 1_000
        }
        lines += FieldLogRecords.settings(ts - 100, "random", RecordingSettings(3, false, true))
        repeat(3) {
            fix(3_000)
            ts += 3_000
        }
        return tmp.newFile("17.ndjson").apply { writeText(lines.joinToString("\n") + "\n") }
    }

    @Test
    fun `splits the delivered fixes by logged setting and skips short periods`() {
        val periods = FieldLogPeriods.of(FieldLogTrip.read(log()))
        assertEquals(listOf("p00-7s+ap", "p01-12sU-ap"), periods.map { it.tag })
        assertEquals(40, periods[0].fixes.size)
        assertEquals("the fix going back in time is left out", 300, periods[1].fixes.size)
        assertTrue(periods.all { p -> p.fixes.zipWithNext().all { (a, b) -> b.ts > a.ts } })
        assertEquals(periods[1].fixes.first().ts, periods[1].entry.fromTs)
    }

    @Test
    fun `each period becomes a matrix source with its own setting as reference`() {
        val sources = FieldLogPeriods.sources(log())
        assertEquals(listOf("17-p00-7s+ap", "17-p01-12sU-ap"), sources.map { it.stem })
        val names = sources.map { s -> OwnerTripVariants.of(s.trip.points, s.reference).map { it.name } }
        assertEquals(listOf("ref", "7s-ap", "7s-noap", "12s-ap", "12s-noap"), names[0])
        assertEquals(listOf("ref", "3s-ap", "3s-noap", "7s-ap", "7s-noap", "12s-ap", "12s-noap", "ultra-ap", "ultra-noap"), names[1])
    }
}
