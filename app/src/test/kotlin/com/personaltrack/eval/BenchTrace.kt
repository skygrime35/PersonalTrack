package com.personaltrack.eval

import com.personaltrack.core.LocalPlane
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.recording.PipelineEvaluationTest
import com.personaltrack.stats.smoothing.BASE_TS
import com.personaltrack.stats.smoothing.BadBearingScenarios
import com.personaltrack.stats.smoothing.BreakPatternScenarios
import com.personaltrack.stats.smoothing.FlpLikeScenarios
import com.personaltrack.stats.smoothing.Scenario
import com.personaltrack.stats.smoothing.StopPatternScenarios
import com.personaltrack.stats.smoothing.TEST_PLANE
import com.personaltrack.stats.smoothing.generate
import java.io.File

/** One trace the bench replays: the phone's fixes and the ground truth they are judged against. */
internal class BenchTrace(
    val id: String,
    /** TUNING, HOLDOUT or SYNTHETIC. */
    val set: String,
    val activity: String,
    val environment: String,
    val phone: String,
    val provider: String,
    /** Every fix the provider delivered (1 Hz for the real datasets), ts-ascending. */
    val fixes: List<TrackPointEntity>,
    val truth: Truth,
    /** Truth CSV the renderer reads (written into the run directory for synthetic traces). */
    val truthCsv: File?,
    /** Intervals to replay at; null = the bench's default list. A synthetic scenario has its own. */
    val fixedIntervalSeconds: Int? = null,
    /** [fixes] are a trip as an older recorder stored it: presented as stored, not replayed through
     *  the current recorder ([Scenario.prerecorded]). */
    val prerecorded: Boolean = false,
    /** The recorder's auto-pause setting for the replay ([Scenario.autoPause]); real traces keep it on. */
    val autoPause: Boolean = true,
)

internal object BenchTraces {
    /** Every trace of [manifest] (paths relative to its directory). */
    fun load(manifest: File): List<BenchTrace> {
        @Suppress("UNCHECKED_CAST")
        val root = BenchJson.parse(manifest.readText()) as Map<String, Any?>

        @Suppress("UNCHECKED_CAST")
        val entries = root["traces"] as List<Map<String, Any?>>
        return entries.map { entry ->
            val truthFile = File(manifest.parentFile, entry["truth"] as String)
            BenchTrace(
                id = entry["id"] as String,
                set = entry["set"] as String,
                activity = entry["activity"] as String,
                environment = entry["environment"] as String,
                phone = entry["phone"] as String,
                provider = entry["provider"] as String,
                fixes = readFixes(File(manifest.parentFile, entry["fixes"] as String)),
                truth = readTruth(truthFile),
                truthCsv = truthFile,
            )
        }
    }

    /** The scenarios `PipelineEvaluationTest` replays, then the bad-bearing ones
     *  ([BadBearingScenarios]), the break patterns ([BreakPatternScenarios]), the stop patterns
     *  ([StopPatternScenarios]) and the fused-provider-like ones ([FlpLikeScenarios], at 1 Hz and 3 s, activity
     *  suffixed `-flp` so they score as cells of their own), as bench traces (truth at 10 Hz). */
    fun synthetic(): List<BenchTrace> =
        (
            PipelineEvaluationTest.scenarios() + BadBearingScenarios.scenarios() + BreakPatternScenarios.scenarios() +
                StopPatternScenarios.scenarios() + FlpLikeScenarios.scenarios() + FlpLikeScenarios.scenarios3s()
        ).map(::synthetic)

    fun synthetic(scenario: Scenario): BenchTrace {
        val track = generate(scenario)
        val n = track.denseEast.size
        val ts = LongArray(n) { BASE_TS + it * 100L }
        val lat = DoubleArray(n) { TEST_PLANE.latFromNorth(track.denseNorth[it]) }
        val lon = DoubleArray(n) { TEST_PLANE.lonFromEast(track.denseEast[it]) }
        val name = scenario.name
        return BenchTrace(
            id = "synthetic-" + name.substringBefore(" @").replace(Regex("[^A-Za-z0-9.]+"), "-").trim('-'),
            set = "SYNTHETIC",
            activity =
                when {
                    name.startsWith("car") -> "car"
                    name.startsWith("bike") -> "bike"
                    else -> "walk"
                } + if (scenario.flp != null) "-flp" else "",
            environment = "synthetic",
            phone = "model",
            provider = "model",
            fixes = track.fixes,
            truth = Truth(ts, lat, lon),
            truthCsv = null,
            fixedIntervalSeconds = scenario.intervalSeconds,
            prerecorded = scenario.prerecorded,
            autoPause = scenario.autoPause,
        )
    }

    private fun readFixes(file: File): List<TrackPointEntity> {
        val lines = file.readLines()
        val column = lines.first().split(',').withIndex().associate { it.value to it.index }
        return lines.drop(1).filter { it.isNotBlank() }.map { line ->
            val f = line.split(',')

            fun double(name: String) = f[column.getValue(name)].takeIf { it.isNotEmpty() }?.toDouble()
            TrackPointEntity(
                tripId = 1L,
                ts = f[column.getValue("ts_ms")].toLong(),
                lat = f[column.getValue("lat")].toDouble(),
                lon = f[column.getValue("lon")].toDouble(),
                altitude = double("alt"),
                accuracyMeters = double("accuracy_m")?.toFloat(),
                speedMps = double("speed_mps")?.toFloat(),
                speedAccuracyMps = double("speed_acc_mps")?.toFloat(),
                bearingDeg = double("bearing_deg")?.toFloat(),
                provider = f[column.getValue("provider")],
            )
        }
    }

    private fun readTruth(file: File): Truth {
        val rows = file.readLines().drop(1).filter { it.isNotBlank() }.map { it.split(',') }
        return Truth(
            LongArray(rows.size) { rows[it][0].toLong() },
            DoubleArray(rows.size) { rows[it][1].toDouble() },
            DoubleArray(rows.size) { rows[it][2].toDouble() },
        )
    }
}

/**
 * Ground truth in a local metric plane, with its cumulative *moving* arc length (steps slower than
 * [STILL_SPEED] add nothing, so a reference receiver's centimetre jitter at a stop neither lengthens
 * the path nor fakes corners).
 */
internal class Truth(val ts: LongArray, val lat: DoubleArray, val lon: DoubleArray) {
    val plane = LocalPlane(lat.first(), lon.first())
    val east = DoubleArray(ts.size) { plane.eastMeters(lon[it]) }
    val north = DoubleArray(ts.size) { plane.northMeters(lat[it]) }
    val arc = DoubleArray(ts.size)

    init {
        for (k in 1 until ts.size) {
            val step = kotlin.math.hypot(east[k] - east[k - 1], north[k] - north[k - 1])
            val dt = (ts[k] - ts[k - 1]) / 1000.0
            arc[k] = arc[k - 1] + if (dt > 0 && step / dt >= STILL_SPEED) step else 0.0
        }
    }

    /** Index i with ts[i] <= t < ts[i + 1], clamped to the valid range. */
    fun indexAt(t: Long): Int {
        var i = java.util.Arrays.binarySearch(ts, t)
        if (i < 0) i = -i - 2
        return i.coerceIn(0, ts.size - 2)
    }

    /** True when t falls inside the truth and not across one of its holes (> [MAX_HOLE_MS]). */
    fun covers(t: Long): Boolean {
        if (t < ts.first() || t > ts.last()) return false
        val i = indexAt(t)
        return ts[i + 1] - ts[i] <= MAX_HOLE_MS
    }

    /** (east, north) at t, linearly interpolated. */
    fun at(t: Long): DoubleArray {
        val i = indexAt(t)
        val f = ((t - ts[i]).toDouble() / (ts[i + 1] - ts[i]).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return doubleArrayOf(east[i] + f * (east[i + 1] - east[i]), north[i] + f * (north[i + 1] - north[i]))
    }

    fun arcAt(t: Long): Double {
        val i = indexAt(t)
        val f = ((t - ts[i]).toDouble() / (ts[i + 1] - ts[i]).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return arc[i] + f * (arc[i + 1] - arc[i])
    }

    /** Speed over [t - 1 s, t + 1 s], m/s. */
    fun speedAt(t: Long): Double {
        val a = at(t - 1000)
        val b = at(t + 1000)
        return kotlin.math.hypot(b[0] - a[0], b[1] - a[1]) / 2.0
    }

    /** Shortest distance from (e, n) to the truth polyline between times [from] and [to]. */
    fun distanceToPath(
        e: Double,
        n: Double,
        from: Long,
        to: Long,
    ): Double {
        var best = Double.MAX_VALUE
        val start = indexAt(from)
        val end = indexAt(to) + 1
        for (k in start until end) {
            if (ts[k + 1] - ts[k] > MAX_HOLE_MS) continue
            best = minOf(best, Geometry.pointToSegment(e, n, east[k], north[k], east[k + 1], north[k + 1]))
        }
        return best
    }

    companion object {
        const val STILL_SPEED = 0.5
        const val MAX_HOLE_MS = 2_500L
    }
}

internal object Geometry {
    fun pointToSegment(
        px: Double,
        py: Double,
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double,
    ): Double {
        val dx = bx - ax
        val dy = by - ay
        val lengthSquared = dx * dx + dy * dy
        val t = if (lengthSquared == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lengthSquared).coerceIn(0.0, 1.0)
        return kotlin.math.hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** Signed smallest difference b - a between two headings, radians in (-pi, pi]. */
    fun angleDelta(
        a: Double,
        b: Double,
    ): Double {
        var d = b - a
        while (d > Math.PI) d -= 2 * Math.PI
        while (d <= -Math.PI) d += 2 * Math.PI
        return d
    }
}
