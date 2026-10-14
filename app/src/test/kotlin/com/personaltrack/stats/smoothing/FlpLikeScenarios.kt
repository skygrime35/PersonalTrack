package com.personaltrack.stats.smoothing

/**
 * Bench scenarios under the fused-provider-like error model ([FlpProfile]), all at 1 Hz (ultra-precision),
 * scored beside the harsh ones (bench scenario addition of 2026-10-14). They reproduce, with no real
 * coordinate, what a real 6.9 h trip through the fused provider showed:
 *
 * - **Indoor stops** of 55 min and 5 h with a walk in and out, auto-pause off (as on that trip): fixes
 *   wandering slowly 4-9 m per axis at a constant 3.0 m accuracy, the Doppler reading its 0.07 m/s
 *   still bias; 4 minutes at a 3-8.6 s delivery cadence inside each stop.
 * - **A walk with turnarounds**: out and back three times, with a slow 0.8 m/s leg and the walking
 *   Doppler's dips to 0.
 * - **An urban drive with a U-turn** and a 40 s red light.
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
        )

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
