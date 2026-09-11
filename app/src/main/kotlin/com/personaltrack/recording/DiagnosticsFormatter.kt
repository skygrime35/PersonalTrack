package com.personaltrack.recording

/**
 * Renders [RecordingDiagnostics] as the ongoing notification's second line, e.g.
 * `1199/1800 · GNSS 348 · cap 360 · jump 12 · max 6 s`.
 *
 * Pure and Android-free so it is JUnit-testable: the caller supplies the already-localised [Labels]
 * (read from the string resources) and this only assembles them. Numbers are never localised —
 * grouping separators would push the line past what a notification shows, and these are raw counts
 * being read off a screen, not measures.
 *
 * The reasons are grouped rather than listed one by one: the line has to stay readable at a glance,
 * and each group is one *decision* a field test can act on — the sky (GNSS), the reported accuracy
 * (cap), the geometry (jump), and the worst hole so far (max). The ungrouped per-reason counters
 * stay available in [RecordingDiagnostics] itself.
 */
object DiagnosticsFormatter {
    /** The four localised labels of the line; see the class doc for what each group means. */
    data class Labels(
        val gnss: String,
        val cap: String,
        val jump: String,
        val longestGap: String,
    )

    fun format(
        diagnostics: RecordingDiagnostics,
        labels: Labels,
    ): String {
        val gnss = diagnostics.gnssSatellites + diagnostics.gnssCn0
        val cap = diagnostics.ceiling + diagnostics.accuracyCap + diagnostics.warmup
        val jump = diagnostics.bearing + diagnostics.jumpOrInnovation
        val longestGapSeconds = diagnostics.longestRejectionRunMillis / MILLIS_PER_SECOND
        return "${diagnostics.storedCount}/${diagnostics.fixesSeen}" +
            " $SEPARATOR ${labels.gnss} $gnss" +
            " $SEPARATOR ${labels.cap} $cap" +
            " $SEPARATOR ${labels.jump} $jump" +
            " $SEPARATOR ${labels.longestGap} $longestGapSeconds s"
    }

    private const val SEPARATOR = "·"
    private const val MILLIS_PER_SECOND = 1_000L
}
