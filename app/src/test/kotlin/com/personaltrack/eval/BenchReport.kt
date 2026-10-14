package com.personaltrack.eval

import java.io.File
import java.util.Locale

/** Pooled figures over a group of cases (a set, an activity, an environment, at one interval). */
internal object BenchAggregate {
    fun groups(cases: List<CaseResult>): List<Pair<Map<String, Any?>, List<CaseResult>>> {
        val keys: List<(CaseResult) -> Map<String, Any?>> =
            listOf(
                { c -> linkedMapOf("set" to c.trace.set, "activity" to "all", "environment" to "all", "interval_s" to c.intervalSeconds) },
                {
                        c ->
                    linkedMapOf(
                        "set" to c.trace.set,
                        "activity" to c.trace.activity,
                        "environment" to "all",
                        "interval_s" to c.intervalSeconds,
                    )
                },
                { c ->
                    linkedMapOf(
                        "set" to c.trace.set,
                        "activity" to c.trace.activity,
                        "environment" to c.trace.environment,
                        "interval_s" to c.intervalSeconds,
                    )
                },
            )
        return keys.flatMap { key -> cases.groupBy(key).entries.map { it.key to it.value } }.distinctBy { it.first }
            .sortedWith(compareBy({ it.first["set"].toString() }, { it.first["interval_s"] as Int }))
    }

    fun summarize(cases: List<CaseResult>): LinkedHashMap<String, Any?> {
        val timed = cases.flatMap { it.timedErrors.toList() }
        val cross = cases.flatMap { it.crossErrors.toList() }
        val rawCross = cases.flatMap { it.rawCrossErrors.toList() }
        val corners = cases.flatMap { c -> c.corners.map { it.value }.filter { !it.isNaN() } }
        val zigzags = cases.flatMap { c -> c.zigzags.map { it.value } }
        val heading = cases.flatMap { it.headingErrors.toList() }
        val distance = cases.map { it.metrics["distance_err_pct"] as Double }.filter { !it.isNaN() }
        val runtime = cases.sumOf { it.metrics["runtime_ms"] as Double }
        return linkedMapOf(
            "traces" to cases.size,
            "truth_km" to cases.sumOf { it.truthMeters } / 1000,
            "timed_rms_m" to BenchCase.rms(timed),
            "cross_rms_m" to BenchCase.rms(cross),
            "cross_p50_m" to Stats.percentile(cross, 0.5),
            "cross_p95_m" to Stats.percentile(cross, 0.95),
            "raw_cross_p95_m" to Stats.percentile(rawCross, 0.95),
            "corners" to corners.size,
            "corner_mean_m" to (corners.average().takeIf { corners.isNotEmpty() } ?: Double.NaN),
            "corner_p95_m" to Stats.percentile(corners, 0.95),
            "zigzag_index_pct" to ShapeMetrics.zigzagIndex(zigzags),
            "zigzag_pos_pct" to ShapeMetrics.zigzagPositiveIndex(zigzags),
            "zigzag_p95_pct" to Stats.percentile(zigzags, 0.95),
            "heading_jitter_rms_deg" to BenchCase.rms(heading),
            "distance_err_mean_abs_pct" to (distance.map { kotlin.math.abs(it) }.average().takeIf { distance.isNotEmpty() } ?: Double.NaN),
            "distance_err_max_abs_pct" to BenchCase.absMax(distance),
            "live_vs_final_max_abs_pct" to BenchCase.absMax(cases.map { it.metrics["live_vs_final_pct"] as Double }),
            "moving_gaps" to cases.sumOf { it.metrics["moving_gaps"] as Int },
            "spurious_breaks" to cases.sumOf { it.metrics["spurious_breaks"] as Int },
            "needles" to cases.sumOf { it.metrics["needles"] as Int },
            "needle_max_m" to cases.maxOf { it.metrics["needle_max_m"] as Double },
            "still_drawn_m" to cases.sumOf { it.metrics["still_drawn_m"] as Double },
            "line_vertices" to cases.sumOf { it.metrics["line_vertices"] as Int },
            "rendered_vertices" to cases.sumOf { it.metrics["rendered_vertices"] as Int },
            "rendered_dev_max_m" to metricMax(cases, "rendered_dev_max_m"),
            "line_corner_max_m" to metricMax(cases, "corner_max_m"),
            "rendered_corner_max_m" to metricMax(cases, "rendered_corner_max_m"),
            "line_cross_max_m" to metricMax(cases, "line_cross_max_m"),
            "rendered_cross_max_m" to metricMax(cases, "rendered_cross_max_m"),
            "runtime_us_per_fix" to 1000.0 * runtime / cases.sumOf { it.delivered.size },
        )
    }
}

/** Largest known value of [metric] over [cases], NaN when none is known. */
private fun metricMax(
    cases: List<CaseResult>,
    metric: String,
): Double = cases.mapNotNull { (it.metrics[metric] as? Double)?.takeIf { v -> !v.isNaN() } }.maxOrNull() ?: Double.NaN

/** Writes a run directory: results.json, summary.md and one CSV per case for the renderer. */
internal class BenchReport(private val runDir: File, private val label: String, private val commit: String, private val manifest: String) {
    fun write(cases: List<CaseResult>) {
        File(runDir, "tracks").mkdirs()
        File(runDir, "truth").mkdirs()
        val caseEntries = cases.map { caseEntry(it) }
        val aggregates =
            BenchAggregate.groups(cases).map {
                    (group, members) ->
                LinkedHashMap(group).apply { putAll(BenchAggregate.summarize(members)) }
            }
        val results =
            linkedMapOf(
                "label" to label,
                "created" to java.time.Instant.now().toString(),
                "commit" to commit,
                "manifest" to manifest,
                "cases" to caseEntries,
                "aggregates" to aggregates,
            )
        File(runDir, "results.json").writeText(BenchJson.write(results) + "\n")
        File(runDir, "summary.md").writeText(BenchMarkdown(label, commit, manifest).render(cases, aggregates))
    }

    private fun caseEntry(case: CaseResult): Map<String, Any?> {
        val trackCsv = "tracks/${case.key}.csv"
        writeTrack(File(runDir, trackCsv), case)
        val truthCsv =
            case.trace.truthCsv?.absolutePath ?: "truth/${case.key}.csv".also { writeTruth(File(runDir, it), case.trace.truth) }
        return linkedMapOf(
            "key" to case.key,
            "id" to case.trace.id,
            "set" to case.trace.set,
            "activity" to case.trace.activity,
            "environment" to case.trace.environment,
            "phone" to case.trace.phone,
            "provider" to case.trace.provider,
            "interval_s" to case.intervalSeconds,
            "metrics" to case.metrics,
            "worst_corners" to
                case.corners.filter { !it.value.isNaN() }.sortedByDescending { it.value }.take(WORST).map { spot(it, "turn_deg") },
            "worst_zigzags" to case.zigzags.sortedByDescending { kotlin.math.abs(it.value) }.take(WORST).map { spot(it, "drawn_m") },
            "track_csv" to trackCsv,
            "truth_csv" to truthCsv,
        )
    }

    private fun spot(
        spot: Spot,
        detailName: String,
    ) = linkedMapOf(
        "ts0" to spot.ts0,
        "ts1" to spot.ts1,
        "lat" to spot.lat,
        "lon" to spot.lon,
        "value" to spot.value,
        detailName to spot.detail,
    )

    /**
     * Every delivered fix, the stored ones with their drawn (smoothed) position and segment (`stored`
     * 1), merged in time order with the vertices the map's curves insert between them (`stored` 2, no
     * raw position).
     */
    private fun writeTrack(
        file: File,
        case: CaseResult,
    ) {
        val drawnByTs = case.replay.drawn.associateBy { it.ts }
        val deliveredTs = case.delivered.mapTo(HashSet()) { it.ts }
        val rows = ArrayList<Pair<Long, String>>()
        case.delivered.forEach { fix ->
            val drawn = drawnByTs[fix.ts]
            rows +=
                fix.ts to "${fix.ts},${fix.lat},${fix.lon},${fix.accuracyMeters ?: ""},${if (drawn != null) 1 else 0}," +
                "${drawn?.lat ?: ""},${drawn?.lon ?: ""},${drawn?.segment ?: ""}\n"
        }
        case.replay.line.filter { it.ts !in deliveredTs }.forEach { vertex ->
            rows += vertex.ts to "${vertex.ts},,,,2,${vertex.lat},${vertex.lon},${vertex.segment}\n"
        }
        file.bufferedWriter().use { out ->
            out.write("ts_ms,raw_lat,raw_lon,accuracy_m,stored,drawn_lat,drawn_lon,segment\n")
            rows.sortedBy { it.first }.forEach { out.write(it.second) }
        }
    }

    private fun writeTruth(
        file: File,
        truth: Truth,
    ) {
        file.bufferedWriter().use { out ->
            out.write("ts_ms,lat,lon\n")
            truth.ts.indices.forEach { out.write("${truth.ts[it]},${truth.lat[it]},${truth.lon[it]}\n") }
        }
    }

    companion object {
        const val WORST = 3
    }
}

/** summary.md: the aggregate tables, every case, and the worst cases per owner priority. */
internal class BenchMarkdown(private val label: String, private val commit: String, private val manifest: String) {
    private val aggregateColumns =
        listOf(
            "traces", "truth_km", "cross_rms_m", "cross_p95_m", "raw_cross_p95_m", "timed_rms_m", "corners", "corner_mean_m",
            "corner_p95_m", "zigzag_index_pct", "zigzag_pos_pct", "heading_jitter_rms_deg", "distance_err_mean_abs_pct",
            "distance_err_max_abs_pct", "live_vs_final_max_abs_pct", "moving_gaps", "spurious_breaks", "needles", "needle_max_m",
            "still_drawn_m", "rendered_vertices", "rendered_dev_max_m", "line_corner_max_m", "rendered_corner_max_m",
            "line_cross_max_m", "rendered_cross_max_m", "runtime_us_per_fix",
        )
    private val caseColumns =
        listOf(
            "truth_km", "truth_coverage", "stored", "cross_rms_m", "cross_p95_m", "cross_max_m", "raw_cross_p95_m", "corners",
            "corner_mean_m", "corner_max_m", "zigzag_index_pct", "heading_jitter_rms_deg", "distance_err_pct", "moving_time_err_pct",
            "live_vs_final_pct", "segments", "moving_gaps", "spurious_breaks", "needles", "needle_max_m", "still_drawn_m",
            "line_vertices", "rendered_vertices", "rendered_dev_max_m", "rendered_corner_max_m", "rendered_cross_p95_m",
            "rendered_cross_max_m", "line_cross_max_m", "runtime_us_per_fix",
        )

    fun render(
        cases: List<CaseResult>,
        aggregates: List<Map<String, Any?>>,
    ): String {
        val out = StringBuilder()
        out.append("# GNSS bench run: $label\n\n")
        out.append("Commit `$commit`, manifest `$manifest`, ${cases.size} cases, ${java.time.Instant.now()}.\n")
        out.append("Metric definitions: `DOCS/research/tracking-precision-2/bench.md`.\n\n")
        out.append("## Aggregates\n\n")
        out.append(table(listOf("set", "activity", "environment", "interval_s") + aggregateColumns, aggregates))
        out.append("\n## Worst real cases\n\n")
        val real = cases.filter { it.trace.set != "SYNTHETIC" }
        for ((metric, title) in listOf(
            "cross_p95_m" to "offset from the road",
            "corner_max_m" to "corners",
            "zigzag_index_pct" to "zigzag",
        )) {
            out.append("- **$title** (`$metric`): ")
            out.append(
                real.sortedByDescending { (it.metrics[metric] as? Number)?.toDouble()?.takeIf { v -> !v.isNaN() } ?: -1.0 }.take(5)
                    .joinToString(", ") { "${it.key} ${fmt(it.metrics[metric])}" },
            )
            out.append("\n")
        }
        out.append("\n## Cases\n\n")
        val rows =
            cases.sortedWith(compareBy({ it.trace.set }, { it.trace.activity }, { it.trace.id }, { it.intervalSeconds })).map { c ->
                linkedMapOf<String, Any?>("case" to c.key, "set" to c.trace.set, "env" to c.trace.environment).apply { putAll(c.metrics) }
            }
        out.append(table(listOf("case", "set", "env") + caseColumns, rows))
        return out.toString()
    }

    private fun table(
        columns: List<String>,
        rows: List<Map<String, Any?>>,
    ): String {
        val sb = StringBuilder("| " + columns.joinToString(" | ") + " |\n|" + "---|".repeat(columns.size) + "\n")
        rows.forEach { row -> sb.append("| " + columns.joinToString(" | ") { fmt(row[it]) } + " |\n") }
        return sb.toString()
    }

    private fun fmt(value: Any?): String =
        when (value) {
            null -> "-"
            is Int, is Long -> value.toString()
            is Double ->
                if (value.isNaN()) {
                    "-"
                } else {
                    String.format(
                        Locale.ROOT,
                        if (kotlin.math.abs(value) >= 100) "%.0f" else "%.2f",
                        value,
                    )
                }
            else -> value.toString()
        }
}
