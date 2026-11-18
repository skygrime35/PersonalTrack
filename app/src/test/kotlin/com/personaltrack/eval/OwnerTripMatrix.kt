package com.personaltrack.eval

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * The owner-trip regression matrix: every trip of [trips] (PersonalTrack GPX exports) under every settings variant its
 * fixes allow ([OwnerTripVariants]), each cell replayed through the recorder by [OwnerTripReplay] (stored path skipped)
 * on a pool of [threads] in one JVM.
 *
 * Writes `<out>/<trip>/<variant>/replay/` per cell and `<out>/matrix.json` (cells, runtimes, the variants a trip cannot
 * have and why, the source's recorded pauses); `scripts/eval/owner_matrix.py` judges and tabulates them. A trip's
 * reference schedule is `<schedules>/<trip>.txt` when present ([OwnerTripSchedule.parse]), else inferred. [cells]
 * keeps only the cells whose `<trip>/<variant>` contains one of its strings (all when empty). [extra] adds sources that are
 * not GPX exports (the settings periods of a field log, [FieldLogPeriods]).
 */
internal class OwnerTripMatrix(
    private val trips: List<File>,
    private val schedules: File?,
    private val out: File,
    private val threads: Int,
    private val cells: List<String> = emptyList(),
    private val extra: List<Source> = emptyList(),
) {
    /** One trip of the matrix: its fixes as delivered and the schedule they were recorded under. */
    class Source(val stem: String, val trip: OwnerTripGpx.Trip, val reference: OwnerTripSchedule, val scheduleSource: String)

    private class Cell(val trip: String, val variant: OwnerTripVariants.Variant, val run: () -> Map<String, Any?>)

    private fun gpxSource(gpx: File): Source {
        val stem = gpx.name.removeSuffix(".gpx")
        val trip = gpx.inputStream().buffered().use { OwnerTripGpx.parse(it) }
        val scheduleFile = schedules?.let { File(it, "$stem.txt") }?.takeIf { it.isFile }
        val reference = scheduleFile?.let { OwnerTripSchedule.parse(it.readText()) } ?: OwnerTripSchedule.infer(trip.points).schedule
        return Source(stem, trip, reference, scheduleFile?.path ?: "inferred")
    }

    fun run(): Map<String, Any?> {
        out.mkdirs()
        val started = System.currentTimeMillis()
        val tripRows = ArrayList<Map<String, Any?>>()
        val todo = ArrayList<Cell>()
        for (source in trips.sortedBy { it.name }.map(::gpxSource) + extra) {
            val stem = source.stem
            val trip = source.trip
            val reference = source.reference
            val variants = OwnerTripVariants.of(trip.points, reference).filter { v -> selected("$stem/${v.name}") }
            val pauses = OwnerTripVariants.sourcePauses(trip.points)
            tripRows +=
                mapOf(
                    "trip" to stem,
                    "points" to trip.points.size,
                    "gpx_segments" to trip.segments,
                    "schedule_source" to source.scheduleSource,
                    "schedule" to reference.entries.map { it.toString() },
                    "skipped_variants" to OwnerTripVariants.skipped(trip.points, reference),
                    "source_pauses" to pauses.map { listOf(it.fromTs, it.toTs) },
                    "source_paused_min" to pauses.sumOf { it.toTs - it.fromTs } / 60_000.0,
                )
            for (v in variants) {
                val dir = File(out, "$stem/${v.name}")
                val evidence = listOf("matrix variant ${v.name}: ${v.description}") + reference.entries.map { "reference: $it" }
                val replayTrip = OwnerTripGpx.Trip(trip.name, v.points, trip.segments, trip.skippedPoints)
                todo += Cell(stem, v) { OwnerTripReplay(replayTrip, v.schedule, evidence, File(dir, "replay"), withStored = false).run() }
            }
        }
        val rows = runAll(todo.sortedByDescending { it.variant.points.size })
        val matrix =
            mapOf(
                "trips" to tripRows,
                "cells" to rows.sortedWith(compareBy({ it["trip"] as String }, { it["variant"] as String })),
                "threads" to threads,
                "replay_seconds" to (System.currentTimeMillis() - started) / 1_000.0,
            )
        File(out, "matrix.json").writeText(BenchJson.write(matrix) + "\n")
        return matrix
    }

    private fun selected(id: String) = cells.isEmpty() || cells.any { id.contains(it) }

    private fun runAll(todo: List<Cell>): List<Map<String, Any?>> {
        val pool = Executors.newFixedThreadPool(threads.coerceAtLeast(1))
        try {
            val futures =
                todo.map { cell ->
                    pool.submit(
                        Callable {
                            val t = System.currentTimeMillis()
                            val error = runCatching { cell.run() }.exceptionOrNull()
                            val seconds = (System.currentTimeMillis() - t) / 1_000.0
                            val status = if (error == null) "done" else "FAILED $error"
                            println("owner matrix: ${cell.trip}/${cell.variant.name} $status in $seconds s")
                            mapOf(
                                "trip" to cell.trip,
                                "variant" to cell.variant.name,
                                "description" to cell.variant.description,
                                "schedule" to cell.variant.schedule.entries.map { it.toString() },
                                "delivered_fixes" to cell.variant.points.size,
                                "dir" to "${cell.trip}/${cell.variant.name}",
                                "seconds" to seconds,
                                "error" to error?.toString(),
                            )
                        },
                    )
                }
            return futures.map { it.get() }
        } finally {
            pool.shutdown()
        }
    }
}
