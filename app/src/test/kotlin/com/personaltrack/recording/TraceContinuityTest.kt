package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.map.continuousLineOf
import com.personaltrack.map.toTrackPoints
import com.personaltrack.stats.smoothing.BASE_TS
import com.personaltrack.stats.smoothing.Piece
import com.personaltrack.stats.smoothing.Scenario
import com.personaltrack.stats.smoothing.SyntheticRoutes
import com.personaltrack.stats.smoothing.SyntheticTrack
import com.personaltrack.stats.smoothing.TEST_PLANE
import com.personaltrack.stats.smoothing.generate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * A recording that was never stopped must draw as one continuous trace (owner report on 0.21.0:
 * "empty space between two traces although I never stopped the app"). Each scenario is replayed
 * through the production [FixPipeline] ([replayCurrent]) and drawn through the renderer's own
 * geometry ([continuousLineOf]), against a 0.21.0 emulation that drops the departure fixes held back
 * during an auto-pause.
 *
 * Columns: segments (= empty spaces + 1 in 0.21.0's per-segment drawing), drawn line parts now, the
 * longest bridge across a segment break, the truth path travelled across that bridge (what the trace
 * cannot show there), and the stored distance error.
 */
class TraceContinuityTest {
    private class Case(
        val scenario: Scenario,
        /** Seconds during which no usable fix reached the recorder (provider silence or ceiling). */
        val holeSeconds: ClosedFloatingPointRange<Double>? = null,
        val ceilingRefused: Boolean = false,
    )

    private class Measured(
        val segments: Int,
        val parts: Int,
        val maxBridge: Double,
        val maxBridgeTruthTravel: Double,
        val maxBridgeSeconds: Double,
        val distanceErrorPercent: Double,
    )

    private class Row(val case: Case, val track: SyntheticTrack, val before: Measured, val now: Measured)

    private val rows: List<Row> by lazy {
        cases().map { case ->
            val track = withCeilingBurst(generate(case.scenario), case)
            val interval = case.scenario.intervalSeconds * 1_000L
            Row(
                case,
                track,
                measure(track, replayCurrent(track.fixes, interval, releaseDeparture = false)),
                measure(track, replayCurrent(track.fixes, interval)),
            )
        }
    }

    @Test
    fun `prints the continuity table`() {
        println(table())
    }

    @Test
    fun `every scenario draws one line through every drawn point`() {
        rows.forEach { row -> assertEquals(row.case.scenario.name, 1, row.now.parts) }
    }

    @Test
    fun `after an auto-pause the new run starts where the user left, so the join hides no travel`() {
        rows.filter { it.case.scenario.stops.isNotEmpty() }.forEach { row ->
            val name = row.case.scenario.name
            assertTrue("$name segments ${row.now.segments}", row.now.segments == 2)
            val travel = row.now.maxBridgeTruthTravel
            assertTrue("$name bridge travel $travel m", travel <= MAX_PAUSE_BRIDGE_TRAVEL_METERS)
            assertTrue("$name bridge ${row.now.maxBridge} m", row.now.maxBridge <= MAX_PAUSE_BRIDGE_METERS)
            assertTrue(
                "$name now ${row.now.maxBridgeTruthTravel} m vs 0.21.0 ${row.before.maxBridgeTruthTravel} m",
                row.now.maxBridgeTruthTravel < row.before.maxBridgeTruthTravel,
            )
        }
    }

    @Test
    fun `a provider silence or a ceiling-refused burst is bridged from the last fix before it to the first after`() {
        rows.filter { it.case.holeSeconds != null }.forEach { row ->
            val name = row.case.scenario.name
            val hole = row.case.holeSeconds!!
            val interval = row.case.scenario.intervalSeconds
            assertTrue("$name segments ${row.now.segments}", row.now.segments == 2)
            // The bridge spans the hole and at most one delivery interval on each side: nothing
            // recorded around the hole is missing from the drawn line.
            val longest = hole.endInclusive - hole.start + 2.0 * interval + 1.0
            assertTrue("$name bridge spans ${row.now.maxBridgeSeconds} s", row.now.maxBridgeSeconds <= longest)
        }
    }

    @Test
    fun `releasing the departure keeps the stored distance within 3 percent of the truth`() {
        rows.forEach { row ->
            val name = row.case.scenario.name
            val holeless = row.case.holeSeconds == null
            val error = row.now.distanceErrorPercent
            if (holeless) assertTrue("$name distance error $error %", abs(error) <= 3.0)
        }
    }

    @Test
    fun `a hole crossed while moving counts its chord, so the trip loses only the path beside it`() {
        rows.filter { it.case.holeSeconds != null }.forEach { row ->
            val name = row.case.scenario.name
            // Short of the truth by at most the path the straight join cannot show (the walk winds: -14 % before the chord).
            val missing = 100.0 * (row.now.maxBridgeTruthTravel - row.now.maxBridge) / row.track.truthLength
            assertTrue("$name distance error ${row.now.distanceErrorPercent} %", row.now.distanceErrorPercent >= -missing - 3.0)
        }
    }

    private fun measure(
        track: SyntheticTrack,
        result: ReplayResult,
    ): Measured {
        val drawn = result.drawn
        val line = continuousLineOf(drawn.toTrackPoints())
        val parts = if (line != null && passesThroughInOrder(line.coordinates(), drawn)) 1 else 0
        var maxBridge = 0.0
        var maxTravel = 0.0
        var maxSeconds = 0.0
        for (i in 1 until drawn.size) {
            if (drawn[i].segment == drawn[i - 1].segment) continue
            maxBridge = max(maxBridge, chord(drawn[i - 1], drawn[i]))
            maxTravel = max(maxTravel, truthTravel(track, drawn[i - 1].ts, drawn[i].ts))
            maxSeconds = max(maxSeconds, (drawn[i].ts - drawn[i - 1].ts) / 1000.0)
        }
        val segments = 1 + (1 until drawn.size).count { drawn[it].segment != drawn[it - 1].segment }
        return Measured(
            segments = segments,
            parts = parts,
            maxBridge = maxBridge,
            maxBridgeTruthTravel = maxTravel,
            maxBridgeSeconds = maxSeconds,
            distanceErrorPercent = 100.0 * (result.finalDistanceMeters - track.truthLength) / track.truthLength,
        )
    }

    /** Every drawn point is a vertex of [coordinates], in order (curves may add vertices between them). */
    private fun passesThroughInOrder(
        coordinates: List<org.maplibre.geojson.Point>,
        drawn: List<TrackPointEntity>,
    ): Boolean {
        var next = 0
        for (coordinate in coordinates) {
            if (next < drawn.size && coordinate.longitude() == drawn[next].lon && coordinate.latitude() == drawn[next].lat) next++
        }
        return next == drawn.size
    }

    private fun chord(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ) = hypot(TEST_PLANE.eastMeters(b.lon) - TEST_PLANE.eastMeters(a.lon), TEST_PLANE.northMeters(b.lat) - TEST_PLANE.northMeters(a.lat))

    /** Truth path length between two fix timestamps (the truth is simulated at 10 Hz from [BASE_TS]). */
    private fun truthTravel(
        track: SyntheticTrack,
        fromTs: Long,
        toTs: Long,
    ): Double {
        val from = ((fromTs - BASE_TS) / 100L).toInt()
        val to = ((toTs - BASE_TS) / 100L).toInt()
        var length = 0.0
        for (k in from + 1..to) {
            length += hypot(track.denseEast[k] - track.denseEast[k - 1], track.denseNorth[k] - track.denseNorth[k - 1])
        }
        return length
    }

    /** Replaces every fix inside [Case.holeSeconds] by a cell-grade fix 400 m off, past the 100 m ceiling. */
    private fun withCeilingBurst(
        track: SyntheticTrack,
        case: Case,
    ): SyntheticTrack {
        if (!case.ceilingRefused) return track
        val window = case.holeSeconds!!
        val fixes =
            track.fixes.map { fix ->
                val second = (fix.ts - BASE_TS) / 1000.0
                if (second in window) fix.copy(lat = fix.lat + 400.0 / 111_195.0, accuracyMeters = 400f) else fix
            }
        return SyntheticTrack(
            track.scenario,
            fixes,
            track.truthEast,
            track.truthNorth,
            track.stationary,
            track.nearTurn,
            track.outlier,
            track.truthLength,
            track.denseEast,
            track.denseNorth,
            track.truthMovingMillis,
        )
    }

    private fun table(): String {
        val header =
            "| scenario | segments | parts now | max bridge (m) 0.21.0 / now | truth travel across it (m) | " +
                "distance err (%) 0.21.0 / now |"
        val lines =
            rows.map { row ->
                val (b, n) = row.before to row.now
                "| ${row.case.scenario.name} | ${n.segments} | ${n.parts} | ${f(b.maxBridge)} / ${f(n.maxBridge)} | " +
                    "${f(b.maxBridgeTruthTravel)} / ${f(n.maxBridgeTruthTravel)} | " +
                    "${f(b.distanceErrorPercent)} / ${f(n.distanceErrorPercent)} |"
            }
        return (listOf(header, "|" + "---|".repeat(6)) + lines).joinToString("\n")
    }

    private fun f(value: Double) = String.format(Locale.ROOT, "%.1f", value)

    private companion object {
        /** Truth travel a pause join may hide: the last metres of braking and the first of the departure,
         *  at most one sampling interval each (a car pulling away covers about 18 m at 7 s; 0.21.0 hid
         *  about 100 m there). */
        const val MAX_PAUSE_BRIDGE_TRAVEL_METERS = 25.0

        /** Straight join across a pause: two noisy fixes at the same stop. */
        const val MAX_PAUSE_BRIDGE_METERS = 25.0

        fun cases(): List<Case> =
            listOf(1, 7).flatMap { interval ->
                fun scenario(
                    name: String,
                    pieces: List<Piece>,
                    seconds: Int,
                    seed: Long,
                    stops: List<ClosedFloatingPointRange<Double>> = emptyList(),
                    gap: ClosedFloatingPointRange<Double>? = null,
                ) = Scenario("$name @${interval}s", pieces, seconds, interval, 0.3, seed + interval, stops = stops, gapSeconds = gap)
                listOf(
                    Case(scenario("walk + 4 min stop", SyntheticRoutes.walk, 1_400, 606L, stops = listOf(400.0..640.0))),
                    Case(scenario("car + 3 min stop", SyntheticRoutes.car, 700, 808L, stops = listOf(200.0..380.0))),
                    Case(scenario("car, 30 s tunnel", SyntheticRoutes.car, 600, 909L, gap = 300.0..330.0), holeSeconds = 300.0..330.0),
                    Case(
                        scenario("walk, 3 min silence", SyntheticRoutes.walk, 1_200, 111L, gap = 400.0..580.0),
                        holeSeconds = 400.0..580.0,
                    ),
                    Case(
                        scenario("walk, 60 s past the ceiling", SyntheticRoutes.walk, 1_200, 222L),
                        holeSeconds = 300.0..360.0,
                        ceilingRefused = true,
                    ),
                )
            }
    }
}
