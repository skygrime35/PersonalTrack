package com.personaltrack.stats.smoothing

import kotlin.math.cos
import kotlin.math.sin

/**
 * FLP-like scenarios (bench scenario addition of 2026-11-01, night) from the owner's ninth preprod trip (0.25.10, 9 days,
 * 3 s then ultra 1 Hz, auto-pause on; private analysis, aggregates only, no real coordinate). Owner's ground truth: asleep at
 * home through two nights, yet the recorder resumed 44 times and stored 26 segments there.
 *
 * - **Coherent bursts at 3 s**: a 40 min indoor stop (auto-pause on) where the provider reads bursts of 1.4-3.5 m/s under a
 *   confident speed accuracy (0.5-1.3 m/s) for 18-30 s while its positions move with them (it integrates its own velocity)
 *   by 40-150 m at an indoor 20-90 m accuracy: a run that snaps back, a jump to a recurring false spot under still readings,
 *   a loop of 30 m radius at 45-55 m accuracy, a run that stays at its end, a phantom drive under speed accuracies near the
 *   speed, and a 60 m run round a bend at 6-14 m accuracy. Between bursts the Doppler reads 0.1-0.3 m/s, never exactly 0.
 * - **Short bursts at 1 Hz**: a 25 min indoor stop where 3-fix bursts at 1.8-2.4 m/s every 80 s move the fixes 6 m (they
 *   kept an unpaused detector from ever pausing: each re-anchored it), and one 20 s run of 60 m at 1.4-3.9 m/s.
 * - **A coasting Doppler** (3 s, auto-pause off): 20 minutes of readings decaying from 1.33 to 1.02 m/s under a 0.03-0.06 m/s
 *   speed accuracy, the course turning slowly, while the fixes stay in the indoor wander at a 35 m accuracy.
 * - **Guard, laps of a 30 m circle** (1 Hz, auto-pause off): a runner circling a 15 m radius at 3 m/s for six laps; the fixes
 *   stay within 30 m while the speed integrates 570 m, but they follow it.
 */
internal object NightScenarios {
    fun scenarios(): List<Scenario> = listOf(shortBursts1s(), laps())

    fun scenarios3s(): List<Scenario> = listOf(coherentBursts3s(), coastingStop())

    private fun coherentBursts3s(): Scenario {
        val stop = WALK_IN.toDouble()..(WALK_IN + NIGHT_3S).toDouble()
        val runBack = run(501, listOf(3.5, 3.4, 2.7, 2.9, 1.9, 1.6, 1.4, 1.6), 134.0, listOf(20, 28, 31, 30, 29, 25, 19, 18), 0.95)
        val snap = listOf(FixEdit(525, 6.0, -6.0, accuracy = 15.6, speed = 0.48, speedAccuracy = 0.68)) + still(528, 3, 0.0, 0.0, 12.0)
        val falseSpot = still(900, 5, 120.0, 100.0, 9.0) + still(915, 2, 60.0, 50.0, 30.0)
        val loop =
            (0 until 10).map { i ->
                val angle = Math.toRadians(36.0 * i)
                FixEdit(
                    1_200 + 3 * i,
                    LOOP_RADIUS * sin(angle),
                    LOOP_RADIUS * (1.0 - cos(angle)),
                    accuracy = 44.0 + i % 4 * 3.5,
                    speed = 1.85,
                    speedAccuracy = 0.5,
                    bearing = (90.0 - 36.0 * i + 360.0) % 360.0,
                )
            }
        val stay = run(1_500, List(6) { 2.4 }, 60.0, listOf(25, 27, 29, 31, 33, 35), 0.6)
        val (stayEast, stayNorth) = stay.last().east to stay.last().north
        val stayStill = still(1_518, 12, stayEast, stayNorth, 11.0) + drift(1_554, 10, stayEast, stayNorth)
        val drive =
            run(
                1_800,
                listOf(2.0, 2.6, 3.3, 5.1, 7.2, 9.2, 11.6, 13.5, 16.2, 17.4),
                40.0,
                listOf(21, 26, 29, 37, 45, 53, 63, 77, 85, 95),
                0.5,
            )
        val driveEnd = drive.last()
        val atSpot =
            (1..3).map {
                FixEdit(
                    1_827 + 3 * it,
                    driveEnd.east + 2.0 * it,
                    driveEnd.north + 2.0 * it,
                    accuracy = 8.0 + it,
                    speed = 2.5,
                    speedAccuracy = 0.85,
                )
            }
        val bend = run(2_100, listOf(1.4, 2.0, 3.1, 3.9, 2.8, 2.3, 2.7, 1.8), 62.0, listOf(6, 7, 10, 14, 13, 11, 9, 8), 0.6, turnDeg = 7.0)
        val bendEnd = bend.last()
        val bendStill = still(2_124, 10, bendEnd.east, bendEnd.north, 8.0) + drift(2_154, 10, bendEnd.east, bendEnd.north)
        return Scenario(
            "walk, FLP-like night indoors with coherent Doppler bursts, 40 min, auto-pause on @3s",
            SyntheticRoutes.walk,
            WALK_IN + NIGHT_3S + WALK_OUT,
            3,
            0.1,
            3_601L,
            stops = listOf(stop),
            edits = runBack + snap + falseSpot + loop + stay + stayStill + drive + atSpot + bend + bendStill,
            flp = FlpProfile(indoor = listOf(stop)),
        )
    }

    private fun shortBursts1s(): Scenario {
        val stop = WALK_IN.toDouble()..(WALK_IN + NIGHT_1S).toDouble()
        val bursts =
            (0 until BURSTS_1S).flatMap { b ->
                val start = WALK_IN + 20 + 80 * b
                val out = run(start, listOf(1.8, 2.4, 2.1), 70.0 * b, listOf(6, 6, 7), 0.5, stepSeconds = 1)
                val end = out.last()
                out +
                    (1..3).map {
                            k ->
                        FixEdit(start + 2 + k, end.east * (1.0 - k / 3.0), end.north * (1.0 - k / 3.0), speed = 0.15, speedAccuracy = 0.3)
                    }
            }
        val long =
            run(
                900,
                listOf(1.4, 2.0, 2.1, 2.3, 3.1, 3.2, 3.3, 3.9, 3.8, 2.8, 2.3, 2.3, 2.2, 2.8, 2.3, 1.8, 1.6, 2.1, 1.7, 1.3),
                65.0,
                listOf(6, 6, 6, 7, 9, 10, 12, 13, 14, 14, 14, 13, 11, 10, 9, 8, 8, 8, 8, 8),
                0.6,
                stepSeconds = 1,
                turnDeg = 2.5,
            )
        val longEnd = long.last()
        val longStill = still(920, 60, longEnd.east, longEnd.north, 7.5, stepSeconds = 1)
        return Scenario(
            "walk, FLP-like night indoors with short Doppler bursts, 25 min, auto-pause on @1s",
            SyntheticRoutes.walk,
            WALK_IN + NIGHT_1S + WALK_OUT,
            1,
            0.1,
            1_601L,
            stops = listOf(stop),
            edits = bursts.filter { it.second < 900 || it.second > 980 } + long + longStill,
            flp = FlpProfile(indoor = listOf(stop)),
        )
    }

    private fun coastingStop(): Scenario {
        val stop = WALK_IN.toDouble()..(WALK_IN + COASTING_STOP).toDouble()
        val coastFrom = WALK_IN + 201
        val coasting =
            (0 until COASTING_SECONDS / 3).map { i ->
                val share = i * 3.0 / COASTING_SECONDS
                FixEdit(
                    coastFrom + 3 * i,
                    0.0,
                    0.0,
                    accuracy = 35.0,
                    speed = 1.33 - 0.31 * share,
                    speedAccuracy = 0.03 + 0.03 * share,
                    bearing = (340.0 + 0.4 * 3 * i) % 360.0,
                )
            }
        return Scenario(
            "walk, FLP-like indoor stop under a coasting Doppler, 20 min, auto-pause off @3s",
            SyntheticRoutes.walk,
            WALK_IN + COASTING_STOP + WALK_OUT,
            3,
            0.1,
            3_611L,
            stops = listOf(stop),
            edits = coasting,
            flp = FlpProfile(indoor = listOf(stop)),
            autoPause = false,
        )
    }

    private fun laps(): Scenario =
        Scenario(
            "run, FLP-like six laps of a 30 m circle at 3 m/s, auto-pause off @1s",
            listOf(Straight(100.0, 3.0), Arc(LAP_RADIUS, 360.0 * LAPS, 3.0), Straight(100.0, 3.0)),
            300,
            1,
            0.15,
            1_611L,
            flp = FlpProfile(),
            autoPause = false,
        )

    /** Fixes from [start] every [stepSeconds] moving with their own [speeds] along a course starting at [headingDeg] and
     *  turning [turnDeg] per fix: the provider's positions integrating its own velocity. */
    private fun run(
        start: Int,
        speeds: List<Double>,
        headingDeg: Double,
        accuracies: List<Int>,
        speedAccuracy: Double,
        stepSeconds: Int = 3,
        turnDeg: Double = 0.0,
    ): List<FixEdit> {
        var east = 0.0
        var north = 0.0
        return speeds.mapIndexed { i, speed ->
            val heading = headingDeg + turnDeg * i
            east += speed * stepSeconds * sin(Math.toRadians(heading))
            north += speed * stepSeconds * cos(Math.toRadians(heading))
            FixEdit(
                start + stepSeconds * i,
                east,
                north,
                accuracy = accuracies[i].toDouble(),
                speed = speed,
                speedAccuracy = speedAccuracy * (1.0 + 0.1 * (i % 3)),
                bearing = (heading + 360.0) % 360.0,
            )
        }
    }

    /** [count] fixes from [start] at ([east], [north]) reading a still, never exactly 0, Doppler. */
    private fun still(
        start: Int,
        count: Int,
        east: Double,
        north: Double,
        accuracy: Double,
        stepSeconds: Int = 3,
    ): List<FixEdit> =
        (0 until count).map { i ->
            FixEdit(
                start + stepSeconds * i,
                east,
                north,
                accuracy = accuracy,
                speed = 0.12 + 0.03 * (i % 4),
                speedAccuracy = 0.3,
                bearing = 95.0,
            )
        }

    /** [count] fixes from [start] drifting back from ([east], [north]) to the stop under still readings. */
    private fun drift(
        start: Int,
        count: Int,
        east: Double,
        north: Double,
    ): List<FixEdit> =
        (1..count).map { k ->
            val left = 1.0 - k.toDouble() / count
            FixEdit(start + 3 * (k - 1), east * left, north * left, accuracy = 10.0, speed = 0.2, speedAccuracy = 0.35, bearing = 265.0)
        }

    private const val WALK_IN = 201
    private const val WALK_OUT = 200
    private const val NIGHT_3S = 2_400
    private const val NIGHT_1S = 1_500
    private const val BURSTS_1S = 18
    private const val LOOP_RADIUS = 30.0
    private const val COASTING_STOP = 1_500
    private const val COASTING_SECONDS = 1_200
    private const val LAP_RADIUS = 15.0
    private const val LAPS = 6
}
