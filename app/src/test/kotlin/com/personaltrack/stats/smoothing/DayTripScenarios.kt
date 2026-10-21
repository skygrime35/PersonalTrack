package com.personaltrack.stats.smoothing

/**
 * FLP-like 1 Hz scenarios (bench scenario addition of 2026-10-21, day trip) from the owner's fifth preprod trip (0.25.7,
 * 10.6 h, 3 s / 7 s / ultra 1 Hz with sub-second extras; private analysis, aggregates only). No real coordinate.
 *
 * - **Stop-and-go with short stops**: a walk and an urban drive at 1 Hz, auto-pause off (as in the trip's ultra part), with
 *   stops of 6-14 s where the provider reads exactly 0 and holds its position (the trip's bus stopped 5-15 s at lights and
 *   stops), and 1.1 % of the fixes followed by a sub-second fix without speed at a 13 m accuracy. The walk keeps the
 *   FLP-like model's Doppler dips, which the positions cross at walking speed: a guard against counting them as stops.
 * - **A 2-3 Hz walk with a bearing bias**: two extra fixes a second, each at its own instant, every bearing 15 deg off the
 *   path (the trip's sub-second walk read 15-20 deg off and drew up to 18 m beside its own 3-4 m fixes).
 * - **A pull-away after a confident still Doppler**: a vehicle stopped a minute (0.07 m/s) pulls away at 2 m/s round a
 *   right-angle corner, its first five seconds of motion still reading 0.04 m/s under a 0.1 m/s speed accuracy while the
 *   fixes (3.5 m) move off 9 m (the trip's boarding: the line held at the stop, then ran 14 m beside the fixes).
 */
internal object DayTripScenarios {
    fun scenarios(): List<Scenario> = listOf(stopAndGoWalk(), stopAndGoDrive(), denseBiasedWalk(), pullAway())

    private fun stopAndGoWalk(): Scenario =
        Scenario(
            "walk, FLP-like stop-and-go with short held stops and null-speed extras, auto-pause off @1s",
            listOf(Straight(200.0, 1.3), Arc(4.0, 90.0, 1.1), Straight(200.0, 1.3), Arc(4.0, -90.0, 1.1), Straight(200.0, 1.3)),
            560,
            1,
            0.1,
            1_401L,
            stops = listOf(40.0..46.0, 120.0..129.0, 220.0..232.0, 330.0..344.0),
            flp = FlpProfile(heldStops = true, nullSpeedExtraShare = NULL_EXTRA_SHARE),
            autoPause = false,
        )

    private fun stopAndGoDrive(): Scenario =
        Scenario(
            "car, FLP-like stop-and-go with short held stops and null-speed extras, auto-pause off @1s",
            listOf(Straight(600.0, 12.0), Arc(8.0, 90.0, 6.0), Straight(400.0, 12.0), Arc(8.0, -90.0, 6.0), Straight(600.0, 12.0)),
            200,
            1,
            0.15,
            1_411L,
            stops = listOf(30.0..36.0, 70.0..79.0, 110.0..123.0),
            flp =
                FlpProfile(
                    movingDopplerSigma = 0.15,
                    driving = true,
                    heldStops = true,
                    nullSpeedExtraShare = NULL_EXTRA_SHARE,
                    speedAccuracy = 1.0,
                ),
            autoPause = false,
        )

    private fun denseBiasedWalk(): Scenario =
        Scenario(
            "walk, FLP-like 2-3 Hz walk with a 15 deg bearing bias, auto-pause off @1s",
            listOf(Straight(120.0, 1.6), Arc(15.0, 90.0, 1.5), Straight(100.0, 1.6), Arc(20.0, -120.0, 1.5), Straight(150.0, 1.6)),
            300,
            1,
            0.1,
            1_421L,
            flp = FlpProfile(subSecondShare = 0.0, speedAccuracy = 0.25, denseExtras = 2, bearingBiasDeg = 15.0, walkingDips = false),
            autoPause = false,
        )

    private fun pullAway(): Scenario =
        Scenario(
            "car, FLP-like pull-away after a confident still Doppler with the fixes moving, auto-pause off @1s",
            listOf(Straight(40.0, 2.0), Arc(5.0, 90.0, 2.0), Straight(60.0, 2.0), Straight(500.0, 8.0)),
            160,
            1,
            0.15,
            1_431L,
            stops = listOf(STOP_FROM_SECONDS..STOP_TO_SECONDS),
            edits = (1..LAGGING_SECONDS).map { lagging(STOP_TO_SECONDS.toInt() + it) },
            flp = FlpProfile(movingDopplerSigma = 0.15, driving = true, speedAccuracy = 0.25),
            autoPause = false,
        )

    /** A fix at [second] whose Doppler still reads the stop (0.04 m/s under a 0.1 m/s speed accuracy), at 3.5 m. */
    private fun lagging(second: Int) = FixEdit(second, 0.0, 0.0, accuracy = 3.5, speed = 0.04, speedAccuracy = 0.1)

    private const val NULL_EXTRA_SHARE = 0.011
    private const val STOP_FROM_SECONDS = 19.0
    private const val STOP_TO_SECONDS = 79.0
    private const val LAGGING_SECONDS = 5
}
