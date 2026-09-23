package com.personaltrack.stats.smoothing

import com.personaltrack.stats.TrackSmoother
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs

/**
 * Evaluation harness: raw fixes vs the legacy [TrackSmoother] vs [RobustTrackSmoother] on synthetic
 * ground truth (see [generate]), five motion profiles at 1 s and 7 s sampling. Prints the table
 * (visible in the JUnit XML report) and asserts the robust smoother's claims with margins.
 */
class SmootherEvaluationTest {
    private class Row(val track: SyntheticTrack, val raw: TrackMetrics, val legacy: TrackMetrics, val robust: TrackMetrics)

    private val rows: List<Row> by lazy {
        scenarios().map { scenario ->
            val track = generate(scenario)
            val legacy = TrackSmoother.smooth(track.fixes)
            val robust = RobustTrackSmoother.smooth(track.fixes)
            Row(
                track,
                measure(track, latitudes(track.fixes), longitudes(track.fixes)),
                measure(track, latitudes(legacy), longitudes(legacy)),
                measure(track, robust.lat, robust.lon, robust.positionWeight),
            )
        }
    }

    @Test
    fun `prints the evaluation table`() {
        println(table())
    }

    @Test
    fun `the robust smoother beats raw fixes and the legacy smoother on RMS and p95 in every scenario`() {
        rows.forEach { row ->
            val name = row.track.scenario.name
            assertTrue("$name RMS ${row.robust.rms} vs raw ${row.raw.rms}", row.robust.rms < row.raw.rms)
            assertTrue("$name RMS ${row.robust.rms} vs legacy ${row.legacy.rms}", row.robust.rms < row.legacy.rms)
            assertTrue("$name p95 ${row.robust.p95} vs raw ${row.raw.p95}", row.robust.p95 < row.raw.p95)
            assertTrue("$name p95 ${row.robust.p95} vs legacy ${row.legacy.p95}", row.robust.p95 < row.legacy.p95)
        }
    }

    @Test
    fun `the smoothed path length stays within 3 percent of the truth`() {
        rows.forEach { row ->
            val error = row.robust.lengthErrorPercent
            assertTrue("${row.track.scenario.name} length error $error %", abs(error) <= 3.0)
        }
    }

    @Test
    fun `stops drift far less than with either baseline and multipath outliers lose their influence`() {
        rows.forEach { row ->
            val name = row.track.scenario.name
            val drift = row.robust.stopDriftMeters
            if (row.track.stationary.count { it } > 10) {
                assertTrue("$name drift $drift vs raw ${row.raw.stopDriftMeters}", drift < row.raw.stopDriftMeters / 5.0)
                assertTrue("$name drift $drift vs legacy ${row.legacy.stopDriftMeters}", drift < row.legacy.stopDriftMeters / 3.0)
            }
            if (!row.robust.outlierWeight.isNaN()) {
                assertTrue("$name outlier weight ${row.robust.outlierWeight}", row.robust.outlierWeight < 0.3)
            }
        }
    }

    @Test
    fun `turns are never much further off than the raw fixes near them`() {
        rows.forEach { row ->
            val name = row.track.scenario.name
            val turn = row.robust.turnMaxMeters
            assertTrue("$name turn $turn vs raw ${row.raw.turnMaxMeters}", turn <= 1.25 * row.raw.turnMaxMeters)
        }
    }

    private fun table(): String {
        val header =
            "| scenario | fixes | RMS raw / legacy / robust (m) | p95 raw / legacy / robust (m) | length err raw / legacy / robust (%) | " +
                "stop drift raw / legacy / robust (m) | turn max raw / legacy / robust (m) | outlier weight |"
        val lines =
            rows.map { row ->
                val (raw, legacy, robust) = Triple(row.raw, row.legacy, row.robust)
                "| ${row.track.scenario.name} | ${row.track.fixes.size} | ${f(raw.rms)} / ${f(legacy.rms)} / ${f(robust.rms)} | " +
                    "${f(raw.p95)} / ${f(legacy.p95)} / ${f(robust.p95)} | " +
                    "${f(raw.lengthErrorPercent)} / ${f(legacy.lengthErrorPercent)} / ${f(robust.lengthErrorPercent)} | " +
                    "${f(raw.stopDriftMeters)} / ${f(legacy.stopDriftMeters)} / ${f(robust.stopDriftMeters)} | " +
                    "${f(raw.turnMaxMeters)} / ${f(legacy.turnMaxMeters)} / ${f(robust.turnMaxMeters)} | ${f(robust.outlierWeight, 2)} |"
            }
        return (listOf(header, "|" + "---|".repeat(8)) + lines).joinToString("\n")
    }

    private fun f(
        value: Double,
        decimals: Int = 1,
    ) = if (value.isNaN()) "-" else String.format(Locale.ROOT, "%.${decimals}f", value)

    companion object {
        private val walkRoute =
            listOf(
                Straight(250.0, 1.3),
                Arc(4.0, 90.0, 1.1),
                Straight(180.0, 1.3),
                Arc(4.0, -90.0, 1.1),
                Straight(220.0, 1.3),
                Arc(25.0, 180.0, 1.3),
                Straight(200.0, 1.3),
                Arc(4.0, 90.0, 1.1),
                Straight(600.0, 1.3),
            )

        private fun slow(route: List<Piece>) =
            route.map {
                when (it) {
                    is Straight -> Straight(it.length, 0.8)
                    is Arc -> Arc(it.radius, it.angleDeg, 0.7)
                }
            }

        private val bikeRoute =
            listOf(
                Straight(400.0, 5.0),
                Arc(8.0, 90.0, 4.0),
                Straight(300.0, 5.0),
                Arc(8.0, -90.0, 4.0),
                Straight(350.0, 5.0),
                Arc(8.0, 90.0, 4.0),
                Straight(250.0, 5.0),
                Arc(40.0, -120.0, 5.0),
                Straight(1_500.0, 5.0),
            )

        private val carRoute =
            listOf(
                Straight(1_200.0, 15.0),
                Arc(30.0, -270.0, 10.0),
                Straight(1_500.0, 15.0),
                Arc(15.0, 90.0, 8.0),
                Straight(1_500.0, 15.0),
                Arc(200.0, -60.0, 15.0),
                Straight(3_000.0, 15.0),
            )

        private val stops = listOf(150.0..210.0, 390.0..450.0, 630.0..690.0, 870.0..930.0)

        internal fun scenarios(): List<Scenario> =
            listOf(1, 7).flatMap { interval ->
                listOf(
                    Scenario("walk 1.3 m/s @${interval}s", walkRoute, 1_200, interval, 0.3, 101L + interval),
                    Scenario("slow walk 0.8 m/s @${interval}s", slow(walkRoute), 1_200, interval, 0.25, 202L + interval),
                    Scenario("stop-and-go 4x60 s @${interval}s", walkRoute, 1_100, interval, 0.3, 303L + interval, stops = stops),
                    Scenario("bike 5 m/s @${interval}s", bikeRoute, 600, interval, 0.4, 404L + interval),
                    Scenario("car 15 m/s @${interval}s", carRoute, 600, interval, 0.5, 505L + interval, gapSeconds = 300.0..309.0),
                )
            }
    }
}
