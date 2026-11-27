package com.personaltrack.stats.smoothing

/**
 * Bench scenarios under the fused-provider-like error model ([FlpProfile]), at 1 Hz (ultra-precision; bench
 * scenario addition of 2026-10-14) and at 3 s ([scenarios3s], addition of 2026-10-15), scored beside the
 * harsh ones. They reproduce, with no real
 * coordinate, what a real 6.9 h trip through the fused provider showed:
 *
 * - **Indoor stops** of 55 min and 5 h with a walk in and out, auto-pause off (as on that trip): fixes
 *   wandering slowly 4-9 m per axis at a constant 3.0 m accuracy, the Doppler reading its 0.07 m/s
 *   still bias; 4 minutes at a 3-8.6 s delivery cadence inside each stop.
 * - **A walk with turnarounds**: out and back three times, with a slow 0.8 m/s leg and the walking
 *   Doppler's dips to 0.
 * - **An urban drive with a U-turn** and a 40 s red light.
 *
 * Since the addition of 2026-10-21 (day trip, [DayTripScenarios]): stop-and-go with short held stops and fixes without
 * speed, a 2-3 Hz walk with a bearing bias, and a pull-away under a confident still Doppler, all at 1 Hz. Since the addition
 * of 2026-10-21 (indoor walk, [IndoorWalkScenarios]): an indoor walk to a stop point under a still Doppler (1 Hz and 3 s), and
 * a sweep of the positions under exact zeros (1 Hz). Since the addition of 2026-11-01 (night, [NightScenarios] and
 * [ArrivalScenarios]): short indoor Doppler bursts at night and laps of a 30 m circle (1 Hz), false fast fixes at a signal
 * loss (1 Hz).
 */
internal object FlpLikeScenarios {
    fun scenarios(): List<Scenario> =
        listOf(
            indoorStop("walk, FLP-like indoor stop 55 min, auto-pause off @1s", 3_300, 1_201L),
            indoorStop("walk, FLP-like indoor stop 5 h, auto-pause off @1s", 18_000, 1_211L),
            Scenario(
                "walk, FLP-like turnarounds and a slow leg @1s",
                turnaroundWalk,
                900,
                1,
                0.1,
                1_221L,
                flp = FlpProfile(),
            ),
            Scenario(
                "car, FLP-like urban U-turn and red light @1s",
                uTurnDrive,
                240,
                1,
                0.15,
                1_231L,
                stops = listOf(60.0..100.0),
                flp = FlpProfile(movingDopplerSigma = 0.15, driving = true),
            ),
        ) + DayTripScenarios.scenarios() + IndoorWalkScenarios.scenarios() + NightScenarios.scenarios() + ArrivalScenarios.scenarios()

    /**
     * The owner's second preprod setting (2026-10-15): a fix every 3 s with auto-pause on (bench scenario
     * addition of 2026-10-15). The turnaround walk and the U-turn drive at 3 s, a drive with three red
     * lights, and an indoor stop long enough to auto-pause where the provider reads a 2-fix Doppler glitch
     * (2.5 then 3.5 m/s at 3.5-3.8 m accuracy, the positions jumping 15 then 30 m) followed by exact zeros
     * with the positions slowly coming back: a real trip resumed on such a glitch and stored its indoor
     * wander; the glitch must not resume the pause. Since the scenario addition of 2026-10-20 ([PausedResumeScenarios]):
     * an indoor stop with four Doppler bursts whose speed accuracy exceeds their speed, a car pulling away
     * slowly under a rounded speed accuracy, and a walker leaving a building under a large one. Since the addition of
     * 2026-10-21 ([StartBearingScenarios]): an indoor start, a placeholder 90.0 bearing at a stop, and two eastward drives. Since
     * the addition of 2026-11-01 ([NightScenarios], [ArrivalScenarios]): coherent indoor Doppler bursts at night, a coasting
     * Doppler, a drive away under a frozen still Doppler, garbage Doppler bursts, and a short hole at a car-park arrival.
     */
    fun scenarios3s(): List<Scenario> =
        listOf(
            Scenario("walk, FLP-like turnarounds and a slow leg @3s", turnaroundWalk, 900, 3, 0.1, 3_221L, flp = FlpProfile()),
            Scenario(
                "car, FLP-like urban U-turn and red light @3s",
                uTurnDrive,
                240,
                3,
                0.15,
                3_231L,
                stops = listOf(60.0..100.0),
                flp = FlpProfile(movingDopplerSigma = 0.15, driving = true),
            ),
            Scenario(
                "car, FLP-like urban drive with three red lights @3s",
                uTurnDrive,
                360,
                3,
                0.15,
                3_241L,
                stops = listOf(40.0..70.0, 120.0..150.0, 200.0..230.0),
                flp = FlpProfile(movingDopplerSigma = 0.15, driving = true),
            ),
            glitchStop(),
        ) + PausedResumeScenarios.scenarios() + StartBearingScenarios.scenarios() + DayTripScenarios.scenarios3s() +
            IndoorWalkScenarios.scenarios3s() + NightScenarios.scenarios3s() + ArrivalScenarios.scenarios3s()

    private fun glitchStop(): Scenario {
        val stop = WALK_IN_SECONDS.toDouble()..(WALK_IN_SECONDS + GLITCH_STOP_SECONDS).toDouble()
        val glitch = WALK_IN_SECONDS + GLITCH_AFTER_SECONDS
        val zeros =
            (1..GLITCH_ZERO_FIXES).map { k ->
                FixEdit(glitch + 3 + 3 * k, GLITCH_JUMP_METERS * (1.0 - k.toDouble() / GLITCH_ZERO_FIXES), 0.0, speed = 0.0)
            }
        return Scenario(
            "walk, FLP-like indoor stop 15 min with a Doppler glitch, auto-pause on @3s",
            SyntheticRoutes.walk,
            WALK_IN_SECONDS + GLITCH_STOP_SECONDS + WALK_OUT_SECONDS,
            3,
            0.1,
            3_251L,
            stops = listOf(stop),
            edits =
                listOf(
                    FixEdit(glitch, GLITCH_JUMP_METERS / 2, 0.0, accuracy = 3.5, speed = 2.5),
                    FixEdit(glitch + 3, GLITCH_JUMP_METERS, 0.0, accuracy = 3.8, speed = 3.5),
                ) + zeros,
            flp = FlpProfile(indoor = listOf(stop)),
        )
    }

    private fun indoorStop(
        name: String,
        stopSeconds: Int,
        seed: Long,
    ): Scenario {
        val stop = WALK_IN_SECONDS.toDouble()..(WALK_IN_SECONDS + stopSeconds).toDouble()
        val slowFrom = WALK_IN_SECONDS + stopSeconds * 2 / 3.0
        return Scenario(
            name,
            SyntheticRoutes.walk,
            WALK_IN_SECONDS + stopSeconds + WALK_OUT_SECONDS,
            1,
            0.1,
            seed,
            stops = listOf(stop),
            flp = FlpProfile(indoor = listOf(stop), slowCadence = listOf(slowFrom..slowFrom + SLOW_CADENCE_SECONDS)),
            autoPause = false,
        )
    }

    private const val WALK_IN_SECONDS = 200
    private const val WALK_OUT_SECONDS = 200
    private const val SLOW_CADENCE_SECONDS = 240.0
    private const val GLITCH_STOP_SECONDS = 900
    private const val GLITCH_AFTER_SECONDS = 400
    private const val GLITCH_JUMP_METERS = 30.0
    private const val GLITCH_ZERO_FIXES = 10

    /** Out and back three times (a turnaround is a half turn of 0.4 m radius at 0.3 m/s), then a slow
     *  0.8 m/s leg round a corner. */
    private val turnaroundWalk =
        listOf(
            Straight(120.0, 1.3),
            Arc(0.4, 180.0, 0.3),
            Straight(100.0, 1.3),
            Arc(0.4, -180.0, 0.3),
            Straight(80.0, 1.3),
            Arc(4.0, 90.0, 1.1),
            Straight(150.0, 0.8),
            Arc(0.4, 180.0, 0.3),
            Straight(150.0, 0.8),
            Arc(4.0, -90.0, 1.1),
            Straight(300.0, 1.3),
        )

    /** Urban streets at 12 m/s, right-angle corners, a U-turn of 6 m radius at 2.5 m/s. */
    private val uTurnDrive =
        listOf(
            Straight(700.0, 12.0),
            Arc(8.0, 90.0, 6.0),
            Straight(300.0, 12.0),
            Arc(6.0, 180.0, 2.5),
            Straight(300.0, 12.0),
            Arc(8.0, -90.0, 6.0),
            Straight(800.0, 12.0),
        )
}
