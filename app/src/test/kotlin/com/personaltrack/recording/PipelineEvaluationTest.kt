package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.smoothing.Scenario
import com.personaltrack.stats.smoothing.SyntheticRoutes
import com.personaltrack.stats.smoothing.SyntheticTrack
import com.personaltrack.stats.smoothing.TEST_PLANE
import com.personaltrack.stats.smoothing.generate
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * End-to-end evaluation of the 0.21 pipeline against 0.20.0's (= production 0.18.0's recorder with
 * the 0.20 display smoother): synthetic ground truth ([generate]) fed fix by fix through each
 * recorder ([replayCurrent] runs the production [FixPipeline]; [replayBaseline020] the 0.20.0
 * logic), then presented and finalized as the app does. The table is printed (JUnit XML report)
 * and copied into `DOCS/research/tracking-precision-2/pipeline-0.21-evaluation.md`.
 *
 * Columns: stored point count, segments, drawn trace RMS / p95 (each drawn vertex against the truth
 * at its own timestamp), longest drawn chord inside a segment, stored distance and moving time
 * against the truth, live distance against the stored one, and the live dot's largest error.
 */
class PipelineEvaluationTest {
    internal class Row(val track: SyntheticTrack, val intervalMillis: Long, val baseline: Measured, val current: Measured)

    internal class Measured(
        val stored: Int,
        val segments: Int,
        val rms: Double,
        val p95: Double,
        val maxChord: Double,
        val distanceErrorPercent: Double,
        val movingErrorPercent: Double,
        val liveGapPercent: Double,
        val dotMax: Double,
    )

    private val rows: List<Row> by lazy {
        scenarios().map { scenario ->
            val track = generate(scenario)
            val interval = scenario.intervalSeconds * 1_000L
            Row(
                track,
                interval,
                measure(track, replayBaseline020(track.fixes, interval, ultra = scenario.intervalSeconds == 1)),
                measure(track, replayCurrent(track.fixes, interval)),
            )
        }
    }

    @Test
    fun `prints the evaluation table`() {
        println(table())
    }

    @Test
    fun `the drawn trace is at least as close to the truth as 0_20_0 in every scenario`() {
        rows.forEach { row ->
            val name = row.track.scenario.name
            assertTrue("$name RMS ${row.current.rms} vs ${row.baseline.rms}", row.current.rms <= row.baseline.rms + TIE_METERS)
            assertTrue("$name p95 ${row.current.p95} vs ${row.baseline.p95}", row.current.p95 <= row.baseline.p95 + TIE_METERS)
        }
    }

    @Test
    fun `the stored distance is at least as close to the truth as 0_20_0 and within 3 percent`() {
        rows.forEach { row ->
            val name = row.track.scenario.name
            val current = abs(row.current.distanceErrorPercent)
            assertTrue(
                "$name distance error $current % vs ${row.baseline.distanceErrorPercent} %",
                current <= abs(row.baseline.distanceErrorPercent) + TIE_PERCENT,
            )
            assertTrue("$name distance error $current %", current <= 3.0)
        }
    }

    @Test
    fun `the live distance at stop is within 2 percent of the stored one`() {
        rows.forEach {
                row ->
            assertTrue("${row.track.scenario.name} live gap ${row.current.liveGapPercent} %", abs(row.current.liveGapPercent) <= 2.0)
        }
    }

    @Test
    fun `a trace is only cut where fixes really stopped arriving`() {
        rows.forEach { row ->
            val name = row.track.scenario.name
            // The dropout (9 s) is under the segment gap floor (15 s): no cut at any interval.
            val expected = 1
            val pause = row.track.scenario.stops.any { it.endInclusive - it.start > AUTO_PAUSE_SECONDS }
            assertTrue("$name segments ${row.current.segments}", row.current.segments == expected + (if (pause) 1 else 0))
        }
    }

    private fun measure(
        track: SyntheticTrack,
        result: ReplayResult,
    ): Measured {
        val truthIndex = HashMap<Long, Int>(track.fixes.size * 2)
        track.fixes.forEachIndexed { index, fix -> truthIndex[fix.ts] = index }
        val errors = result.drawn.map { errorAt(track, truthIndex.getValue(it.ts), it.lat, it.lon) }.sorted()
        var dotMax = 0.0
        for (k in track.fixes.indices) {
            if (!result.dotLat[k].isNaN()) dotMax = max(dotMax, errorAt(track, k, result.dotLat[k], result.dotLon[k]))
        }
        return Measured(
            stored = result.stored.size,
            segments =
                if (result.stored.isEmpty()) {
                    0
                } else {
                    1 +
                        (1 until result.stored.size).count {
                            result.stored[it].segment != result.stored[it - 1].segment
                        }
                },
            rms = sqrt(errors.sumOf { it * it } / errors.size),
            p95 = errors[max(0, ceil(0.95 * errors.size).toInt() - 1)],
            maxChord = maxChord(result.drawn),
            distanceErrorPercent = 100.0 * (result.finalDistanceMeters - track.truthLength) / track.truthLength,
            movingErrorPercent = 100.0 * (result.finalMovingMillis - track.truthMovingMillis) / track.truthMovingMillis,
            liveGapPercent = 100.0 * (result.liveDistanceMeters - result.finalDistanceMeters) / result.finalDistanceMeters,
            dotMax = dotMax,
        )
    }

    private fun errorAt(
        track: SyntheticTrack,
        index: Int,
        lat: Double,
        lon: Double,
    ) = hypot(TEST_PLANE.eastMeters(lon) - track.truthEast[index], TEST_PLANE.northMeters(lat) - track.truthNorth[index])

    private fun maxChord(points: List<TrackPointEntity>): Double {
        var longest = 0.0
        for (i in 1 until points.size) {
            if (points[i].segment == points[i - 1].segment) {
                longest = max(longest, Geo.haversineMeters(points[i - 1].lat, points[i - 1].lon, points[i].lat, points[i].lon))
            }
        }
        return longest
    }

    private fun table(): String {
        val header =
            "| scenario | stored 0.20 / 0.21 | segments | drawn RMS (m) | drawn p95 (m) | max chord (m) | " +
                "distance err (%) | moving time err (%) | live vs stored (%) | dot max err (m) |"
        val lines =
            rows.map { row ->
                val (b, c) = row.baseline to row.current
                "| ${row.track.scenario.name} | ${b.stored} / ${c.stored} | ${b.segments} / ${c.segments} | ${f(b.rms)} / ${f(c.rms)} | " +
                    "${f(b.p95)} / ${f(c.p95)} | ${f(b.maxChord)} / ${f(c.maxChord)} | " +
                    "${f(b.distanceErrorPercent)} / ${f(c.distanceErrorPercent)} | " +
                    "${f(b.movingErrorPercent)} / ${f(c.movingErrorPercent)} | ${f(b.liveGapPercent, 2)} / ${f(c.liveGapPercent, 2)} | " +
                    "${f(b.dotMax)} / ${f(c.dotMax)} |"
            }
        return (listOf(header, "|" + "---|".repeat(10)) + lines).joinToString("\n")
    }

    private fun f(
        value: Double,
        decimals: Int = 1,
    ) = if (value.isNaN()) "-" else String.format(Locale.ROOT, "%.${decimals}f", value)

    internal companion object {
        /** Below this, two RMS/p95 values are a tie: the noise of one seeded draw. */
        const val TIE_METERS = 0.1
        const val TIE_PERCENT = 0.5
        const val AUTO_PAUSE_SECONDS = 120.0

        fun scenarios(): List<Scenario> =
            listOf(1, 7).flatMap { interval ->
                listOf(
                    Scenario("walk 1.3 m/s @${interval}s", SyntheticRoutes.walk, 1_200, interval, 0.3, 101L + interval),
                    Scenario(
                        "slow walk 0.8 m/s @${interval}s",
                        SyntheticRoutes.slow(SyntheticRoutes.walk),
                        1_200,
                        interval,
                        0.25,
                        202L + interval,
                    ),
                    Scenario(
                        "stop-and-go 4x60 s @${interval}s",
                        SyntheticRoutes.walk,
                        1_100,
                        interval,
                        0.3,
                        303L + interval,
                        stops = SyntheticRoutes.minuteStops,
                    ),
                    Scenario(
                        "walk + 4 min stop @${interval}s",
                        SyntheticRoutes.walk,
                        1_400,
                        interval,
                        0.3,
                        606L + interval,
                        stops = listOf(400.0..640.0),
                    ),
                    Scenario("bike 5 m/s @${interval}s", SyntheticRoutes.bike, 600, interval, 0.4, 404L + interval),
                    Scenario(
                        "car 15 m/s @${interval}s",
                        SyntheticRoutes.car,
                        600,
                        interval,
                        0.5,
                        505L + interval,
                        gapSeconds = 300.0..309.0,
                    ),
                    Scenario(
                        "car, accuracy 12-42 m @${interval}s",
                        SyntheticRoutes.car,
                        600,
                        interval,
                        0.5,
                        707L + interval,
                        sigmaRange = 8.0..28.0,
                    ),
                )
            }
    }
}
