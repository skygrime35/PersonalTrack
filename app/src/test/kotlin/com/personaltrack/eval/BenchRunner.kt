package com.personaltrack.eval

import java.io.File

/**
 * The GNSS evaluation bench: replays real smartphone traces (manifest built by
 * `scripts/eval/convert_datasets.py`) and the synthetic scenarios through the production 0.21+
 * pipeline exactly as `RecordingService` drives it ([com.personaltrack.recording.replayCurrent]:
 * `FixPipeline`, auto-pause purge, `TripFinalizer`, `TrackPresenter`), and writes a run directory
 * (results.json, summary.md, one CSV per case) that `scripts/eval/render_bench.py` turns into maps.
 *
 * Configured by system properties (forwarded from `-Pbench.*` by `app/build.gradle.kts`):
 * - `bench.manifest`: manifest.json path; omit to run the synthetic scenarios only;
 * - `bench.runDir`: output directory (created);
 * - `bench.label`, `bench.commit`: recorded in the reports;
 * - `bench.sets`: comma list among TUNING, HOLDOUT, SYNTHETIC (default: all three);
 * - `bench.intervals`: comma list of request intervals in seconds for the real traces (default
 *   1,3,7: ultra-precision, the owner's 3 s setting and the default);
 * - `bench.only`: optional substring filter on trace ids.
 */
internal class BenchRunner(
    private val manifest: File?,
    private val runDir: File,
    private val label: String,
    private val commit: String,
    private val sets: Set<String>,
    private val intervals: List<Int>,
    private val only: String?,
) {
    fun run(): List<CaseResult> {
        runDir.mkdirs()
        val real = manifest?.let { BenchTraces.load(it) }.orEmpty()
        val traces = (real + BenchTraces.synthetic()).filter { it.set in sets && (only == null || only in it.id) }
        val cases =
            traces.flatMap { trace ->
                (trace.fixedIntervalSeconds?.let { listOf(it) } ?: intervals).map { interval ->
                    BenchCase.run(trace, interval).also { println("bench ${it.key}: ${it.metrics["cross_p95_m"]} m cross p95") }
                }
            }
        BenchReport(runDir, label, commit, manifest?.absolutePath ?: "-").write(cases)
        return cases
    }

    companion object {
        fun fromSystemProperties(): BenchRunner? {
            val runDir = System.getProperty("bench.runDir") ?: return null
            return BenchRunner(
                manifest = System.getProperty("bench.manifest")?.let(::File),
                runDir = File(runDir),
                label = System.getProperty("bench.label") ?: "run",
                commit = System.getProperty("bench.commit") ?: "unknown",
                sets = (System.getProperty("bench.sets") ?: "TUNING,HOLDOUT,SYNTHETIC").split(',').map { it.trim().uppercase() }.toSet(),
                intervals = (System.getProperty("bench.intervals") ?: "1,3,7").split(',').map { it.trim().toInt() },
                only = System.getProperty("bench.only")?.takeIf { it.isNotBlank() },
            )
        }
    }
}
