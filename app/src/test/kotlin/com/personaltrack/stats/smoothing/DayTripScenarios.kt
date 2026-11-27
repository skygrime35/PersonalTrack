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

    /**
     * At 3 s with auto-pause off: a 3-minute indoor stop whose Doppler reads exact zeros under a 0.1-rounded speed accuracy of
     * 3.1-6.4 m/s, interrupted by two runs of fixes without speed at 17-52 m (network fixes scattered 6-20 m), then a walk out
     * whose first three fixes still read exact zeros under that accuracy (the day trip's short indoor visit: 3 min of moving
     * time and 84 m counted while standing, a 24 m scribble).
     */
    fun scenarios3s(): List<Scenario> = listOf(networkFixStop())

    private fun networkFixStop(): Scenario {
        val stopEnd = NETWORK_STOP_FROM + NETWORK_STOP_SECONDS
        val zeros =
            (NETWORK_STOP_FROM + 3 until stopEnd step 3).map {
                FixEdit(it, 0.0, 0.0, accuracy = 5.5, speed = 0.0, speedAccuracy = 3.1 + 3.3 * ((it / 3) % 7) / 6.0)
            }
        val network =
            NETWORK_OFFSETS.mapIndexed { i, (east, north) ->
                val second = NETWORK_STOP_FROM + if (i < 4) 12 + 3 * i else 96 + 3 * (i - 4)
                FixEdit(second, east, north, accuracy = 17.0 + 35.0 * ((i * 7) % 10) / 9.0, noSpeed = true)
            }
        val leaving = (1..3).map { FixEdit(stopEnd + 3 * it, 0.0, 0.0, speed = 0.0, speedAccuracy = 3.5) }
        val stop = NETWORK_STOP_FROM.toDouble()..stopEnd.toDouble()
        return Scenario(
            "walk, FLP-like 3 min indoor stop with uncertain zeros and runs of fixes without speed, auto-pause off @3s",
            listOf(Straight(150.0, 1.2), Straight(250.0, 1.2)),
            stopEnd + 210,
            3,
            0.1,
            3_401L,
            stops = listOf(stop),
            edits = zeros.filter { z -> network.none { it.second == z.second } } + network + leaving,
            flp = FlpProfile(indoor = listOf(stop), speedAccuracy = 0.25),
            autoPause = false,
        )
    }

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
    private const val NETWORK_STOP_FROM = 120
    private const val NETWORK_STOP_SECONDS = 198

    /** Offsets (east, north; m) of the network fixes: four, then nine, as on the trip. */
    private val NETWORK_OFFSETS =
        listOf(
            6.0 to 14.0, -9.0 to 18.0, 4.0 to -12.0, 12.0 to 6.0,
            -15.0 to -6.0, 8.0 to 16.0, -6.0 to -18.0, 20.0 to 2.0, -12.0 to 9.0, 3.0 to -14.0, 16.0 to -9.0, -18.0 to 4.0, 7.0 to 12.0,
        )
    private const val STOP_FROM_SECONDS = 19.0
    private const val STOP_TO_SECONDS = 79.0
    private const val LAGGING_SECONDS = 5
}
