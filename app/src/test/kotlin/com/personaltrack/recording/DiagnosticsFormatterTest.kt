package com.personaltrack.recording

import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsFormatterTest {
    private val labels =
        DiagnosticsFormatter.Labels(gnss = "GNSS", cap = "cap", jump = "jump", still = "still", longestGap = "max")

    @Test
    fun `the line groups every reason behind the decision it points to`() {
        val diagnostics =
            RecordingDiagnostics(
                fixesSeen = 1_800,
                storedCount = 1_199,
                ceiling = 300,
                accuracyCap = 55,
                warmup = 5,
                gnssSatellites = 300,
                gnssCn0 = 48,
                bearing = 10,
                jumpOrInnovation = 2,
                longestRejectionRunMillis = 6_400L,
            )
        assertEquals("1199/1800 · GNSS 348 · cap 360 · jump 12 · max 6 s", DiagnosticsFormatter.format(diagnostics, labels))
    }

    @Test
    fun `the still group counts both kinds of stationary skip and sits before the longest gap`() {
        // The fixes no gate ever saw: auto-pause swallowed them, or its stationary escape hatch did.
        // A non-zero count while the owner is moving is the signature of the stationary state having
        // latched onto real travel, which nothing else on this line can show.
        val diagnostics =
            RecordingDiagnostics(fixesSeen = 100, storedCount = 40, pausedSkips = 12, escapeHatchSkips = 30)
        assertEquals("40/100 · GNSS 0 · cap 0 · jump 0 · still 42 · max 0 s", DiagnosticsFormatter.format(diagnostics, labels))
    }

    @Test
    fun `the still group disappears when nothing was skipped, which is the normal case`() {
        assertEquals("0/0 · GNSS 0 · cap 0 · jump 0 · max 0 s", DiagnosticsFormatter.format(RecordingDiagnostics(), labels))
    }

    @Test
    fun `the longest gap is floored to the second, never rounded up`() {
        val almostTwoSeconds = RecordingDiagnostics(longestRejectionRunMillis = 1_999L)
        assertEquals("0/0 · GNSS 0 · cap 0 · jump 0 · max 1 s", DiagnosticsFormatter.format(almostTwoSeconds, labels))
    }

    @Test
    fun `labels are taken from the caller, never hard-coded`() {
        val french =
            DiagnosticsFormatter.Labels(gnss = "GNSS", cap = "plafond", jump = "saut", still = "immobile", longestGap = "max")
        val line = DiagnosticsFormatter.format(RecordingDiagnostics(storedCount = 3, fixesSeen = 4, pausedSkips = 1), french)
        assertEquals("3/4 · GNSS 0 · plafond 0 · saut 0 · immobile 1 · max 0 s", line)
    }
}
