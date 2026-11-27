package com.personaltrack.eval

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import java.time.Instant

/**
 * Infers an field trip's recording settings ([OwnerTripSchedule]) from what the recorder stored, when no schedule file
 * is given. Heuristic, reported with its evidence ([Result.evidence]) so the reader can check it.
 *
 * - **Cadence** (interval and ultra-precision): each stored pair inside a segment and at most [MAX_PAIR_MILLIS] apart
 *   takes the median interval of the pairs within [CADENCE_HALF_WINDOW_MILLIS] around it, classed as ultra (1 s, at
 *   most [ULTRA_MAX_MEDIAN_SECONDS]) or the nearest user choice (3, 7, 12 s). The fused provider adds sub-second
 *   extras at any setting (other apps' requests), so the median, not their share, decides. Runs of one class shorter
 *   than [MIN_RUN_MILLIS] join the run before them; each change is then moved to the pair that best splits the two
 *   classes on the raw intervals within [REFINE_MILLIS].
 * - **Auto-pause**: off wherever a still run (Doppler under 0.5 m/s or absent, no step over [MAX_PAIR_MILLIS]) is
 *   stored for [STILL_OFF_MILLIS] or more (the detector would have paused it after 2 minutes); on wherever a segment
 *   break follows a gap of [PAUSE_GAP_MILLIS] or more whose ends lie within [PAUSE_JOIN_METERS] (a pause and its
 *   resume at the same place). Each contrary piece of evidence switches the setting: at the still run's start, or at
 *   the break's last stored fix. Before the first piece of evidence, the first one's state; none at all, on.
 */
internal object OwnerTripScheduleInference {
    const val MAX_PAIR_MILLIS = 30_000L
    const val CADENCE_HALF_WINDOW_MILLIS = 150_000L
    const val ULTRA_MAX_MEDIAN_SECONDS = 1.6
    const val MIN_RUN_MILLIS = 300_000L
    const val REFINE_MILLIS = 300_000L
    const val STILL_OFF_MILLIS = 180_000L
    const val STILL_MAX_SPEED_MPS = 0.5f
    const val PAUSE_GAP_MILLIS = 120_000L
    const val PAUSE_JOIN_METERS = 100.0
    private val CHOICES = listOf(3, 7, 12)

    /** [ULTRA] stands for ultra-precision in a cadence class; the others are user intervals in seconds. */
    private const val ULTRA = 1

    class Result(val schedule: OwnerTripSchedule, val evidence: List<String>)

    fun infer(points: List<TrackPointEntity>): Result {
        require(points.isNotEmpty()) { "no points" }
        val evidence = ArrayList<String>()
        val cadence = cadenceChanges(points, evidence)
        val autoPause = autoPauseChanges(points, evidence)
        val times = (cadence.keys + autoPause.keys).toSortedSet()
        var lastInterval = CHOICES.first()
        val entries =
            times.map { ts ->
                val cls = cadence.floorValue(ts) ?: cadence.values.first()
                if (cls != ULTRA) lastInterval = cls
                OwnerTripSchedule.Entry(ts, lastInterval, autoPause.floorValue(ts) ?: autoPause.values.first(), cls == ULTRA)
            }
        val merged = entries.filterIndexed { i, e -> i == 0 || e.copy(fromTs = 0) != entries[i - 1].copy(fromTs = 0) }
        val first = merged.first().copy(fromTs = points.first().ts)
        return Result(OwnerTripSchedule(listOf(first) + merged.drop(1), "inferred"), evidence)
    }

    private fun <V> Map<Long, V>.floorValue(ts: Long): V? = entries.filter { it.key <= ts }.maxByOrNull { it.key }?.value

    private fun cadenceChanges(
        points: List<TrackPointEntity>,
        evidence: MutableList<String>,
    ): Map<Long, Int> {
        val pairs = (1 until points.size).filter { k -> samePair(points, k) }
        if (pairs.isEmpty()) return mapOf(points.first().ts to CHOICES.first())
        val classes = pairs.indices.map { i -> classOf(medianAround(points, pairs, i)) }
        val runs = runsOf(pairs, classes, points)
        val changes = linkedMapOf(points.first().ts to runs.first().second)
        for (r in 1 until runs.size) {
            val at = refine(points, pairs, runs[r].first, runs[r - 1].second, runs[r].second)
            changes[points[at].ts] = runs[r].second
            evidence += "cadence ${label(runs[r - 1].second)} -> ${label(runs[r].second)} at ${Instant.ofEpochMilli(points[at].ts)}"
        }
        evidence.add(0, "cadence first ${label(runs.first().second)}; ${runs.size - 1} change(s)")
        return changes
    }

    private fun samePair(
        points: List<TrackPointEntity>,
        k: Int,
    ) = points[k].segment == points[k - 1].segment && points[k].ts - points[k - 1].ts in 1..MAX_PAIR_MILLIS

    private fun medianAround(
        points: List<TrackPointEntity>,
        pairs: List<Int>,
        at: Int,
    ): Double {
        val k = pairs[at]
        val t = points[k].ts
        var from = at
        while (from > 0 && points[pairs[from - 1]].ts >= t - CADENCE_HALF_WINDOW_MILLIS) from--
        var until = at + 1
        while (until < pairs.size && points[pairs[until]].ts <= t + CADENCE_HALF_WINDOW_MILLIS) until++
        val dts =
            (from until until).map { pairs[it] }
                .filter { points[it].segment == points[k].segment }
                .map { (points[it].ts - points[it - 1].ts) / 1_000.0 }
                .sorted()
        return dts[dts.size / 2]
    }

    private fun classOf(seconds: Double): Int =
        if (seconds <= ULTRA_MAX_MEDIAN_SECONDS) ULTRA else CHOICES.minBy { kotlin.math.abs(it - seconds) }

    /** (index of the run's first point, class), short runs merged into the run before them. */
    private fun runsOf(
        pairs: List<Int>,
        classes: List<Int>,
        points: List<TrackPointEntity>,
    ): List<Pair<Int, Int>> {
        val raw = ArrayList<Triple<Int, Int, Long>>()
        for (i in pairs.indices) {
            val k = pairs[i]
            if (raw.isEmpty() || raw.last().second != classes[i]) raw += Triple(k, classes[i], points[k].ts)
        }
        val kept = ArrayList<Pair<Int, Int>>()
        for (i in raw.indices) {
            val end = if (i + 1 < raw.size) raw[i + 1].third else points.last().ts
            val long = end - raw[i].third >= MIN_RUN_MILLIS
            if (kept.isEmpty() || (long && kept.last().second != raw[i].second)) kept += raw[i].first to raw[i].second
        }
        return kept
    }

    /** The pair index near [start] that best splits [before] from [after] on each pair's own interval. */
    private fun refine(
        points: List<TrackPointEntity>,
        pairs: List<Int>,
        start: Int,
        before: Int,
        after: Int,
    ): Int {
        val t = points[start].ts
        val near = pairs.filter { kotlin.math.abs(points[it].ts - t) <= REFINE_MILLIS }
        if (near.isEmpty()) return start
        val own = near.map { classOf((points[it].ts - points[it - 1].ts) / 1_000.0) }
        var best = start
        var bestScore = -1
        for (split in near.indices) {
            val score = own.take(split).count { it == before } + own.drop(split).count { it == after }
            if (score > bestScore) {
                bestScore = score
                best = near[split]
            }
        }
        return best
    }

    private fun autoPauseChanges(
        points: List<TrackPointEntity>,
        evidence: MutableList<String>,
    ): Map<Long, Boolean> {
        val found = (stillRuns(points).map { it to false } + pauseBreaks(points).map { it to true }).sortedBy { it.first }
        if (found.isEmpty()) {
            evidence += "auto-pause: no evidence, assumed on"
            return mapOf(points.first().ts to true)
        }
        val changes = linkedMapOf(points.first().ts to found.first().second)
        var state = found.first().second
        for ((ts, on) in found) {
            if (on == state) continue
            state = on
            changes[ts] = on
            evidence += "auto-pause ${OwnerTripSchedule.onOff(on)} from ${Instant.ofEpochMilli(ts)}"
        }
        evidence.add(
            0,
            "auto-pause first ${OwnerTripSchedule.onOff(found.first().second)}; evidence: ${found.count { !it.second }} still runs " +
                ">= ${STILL_OFF_MILLIS / 1000} s, ${found.count { it.second }} pause-like breaks",
        )
        return changes
    }

    private fun stillRuns(points: List<TrackPointEntity>): List<Long> {
        val starts = ArrayList<Long>()
        var i = 0
        while (i < points.size) {
            if (!isStill(points[i])) {
                i++
                continue
            }
            var j = i
            while (j + 1 < points.size && isStill(points[j + 1]) && samePair(points, j + 1)) j++
            if (points[j].ts - points[i].ts >= STILL_OFF_MILLIS) starts += points[i].ts
            i = j + 1
        }
        return starts
    }

    private fun isStill(p: TrackPointEntity) = (p.speedMps ?: 0f) < STILL_MAX_SPEED_MPS

    private fun pauseBreaks(points: List<TrackPointEntity>): List<Long> =
        (1 until points.size).filter { k ->
            val a = points[k - 1]
            val b = points[k]
            a.segment != b.segment && b.ts - a.ts >= PAUSE_GAP_MILLIS &&
                Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon) <= PAUSE_JOIN_METERS
        }.map { points[it - 1].ts }

    private fun label(cls: Int) = if (cls == ULTRA) "ultra" else "${cls}s"
}
