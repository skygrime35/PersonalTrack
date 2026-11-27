package com.personaltrack.stats.smoothing

/**
 * FLP-like scenarios (bench scenario addition of 2026-11-01, departures and arrivals) from the owner's ninth preprod trip
 * (0.25.10; private analysis, aggregates only, no real coordinate):
 *
 * - **A drive away under a frozen still Doppler** (3 s, auto-pause on): parked 3 minutes, then the first 120 m at 6 m/s read
 *   0.05-0.09 m/s under a 0.1 m/s speed accuracy while the fixes (3.7-4.5 m) step 14-27 m apart, then real readings (the
 *   trip's drive of 2026-10-23: the line held at the car park and cut 79 m).
 * - **Garbage Doppler bursts indoors** (3 s, auto-pause on): the 2026-10-20 burst stop with readings of 5.8-8.3 m/s under a
 *   speed accuracy of 5.0-7.0 m/s (above the accuracy, under twice it) while the positions jump 60-240 m, each burst
 *   followed by exact zeros under a 4.5 m/s accuracy (the trip's 2026-10-27 early morning during a long indoor stay).
 * - **False fast fixes at a signal loss** (1 Hz, auto-pause off): a car parked after a drive, whose fixes then jump 59 m, 15 m
 *   and 110 m away and 177 m back within 20 s under readings of 11-16 m/s, two of them after 7 s holes (the trip's arrival of
 *   2026-10-30).
 * - **A short hole at a car-park arrival** (3 s, auto-pause on): the arrival's last fix moves 10 m under an uncertain reading,
 *   then 18 s without a fix, then still network-grade fixes (13 m, 0.02-0.33 m/s under a 1.5 m/s accuracy) 6 m away (the
 *   trip's 2026-10-27 car park: a 15.2 s hole opened a 5-fix segment).
 */
internal object ArrivalScenarios {
    fun scenarios(): List<Scenario> = listOf(signalLossArrival())

    fun scenarios3s(): List<Scenario> = listOf(frozenDeparture(), garbageBursts(), carParkHole())

    private fun frozenDeparture(): Scenario {
        val frozen =
            (0 until FROZEN_FIXES).map { i ->
                FixEdit(PARKED + 3 * (i + 1), 0.0, 0.0, accuracy = 3.7 + 0.2 * (i % 5), speed = 0.05 + 0.01 * (i % 5), speedAccuracy = 0.1)
            }
        return Scenario(
            "car, FLP-like parked 3 min then driving away under a frozen still Doppler, auto-pause on @3s",
            listOf(Straight(120.0, 6.0), Straight(600.0, 12.0), Arc(10.0, 90.0, 6.0), Straight(400.0, 12.0)),
            PARKED + 150,
            3,
            0.15,
            3_621L,
            stops = listOf(0.0..PARKED.toDouble()),
            edits = frozen,
            flp = FlpProfile(movingDopplerSigma = 0.15, driving = true, heldStops = true),
        )
    }

    private fun garbageBursts(): Scenario {
        val stop = WALK_IN.toDouble()..(WALK_IN + STOP).toDouble()
        val bursts =
            listOf(
                Triple(501, 1.0, listOf(60.0, 130.0, 210.0, 240.0, 200.0)),
                Triple(651, -1.0, listOf(80.0, 160.0, 230.0, 170.0)),
                Triple(801, 1.0, listOf(70.0, 150.0, 120.0)),
                Triple(951, -1.0, listOf(65.0, 140.0, 220.0, 235.0, 180.0)),
            )
        val edits =
            bursts.flatMap { (start, sign, offsets) ->
                val fixes =
                    offsets.mapIndexed { i, offset ->
                        val speed = 5.8 + 2.5 * ((i * 3) % 5) / 4.0
                        FixEdit(start + 3 * i, 0.0, sign * offset, accuracy = 8.5, speed = speed, speedAccuracy = 5.0 + 2.0 * (i % 3) / 2.0)
                    }
                val back = sign * offsets.last()
                val end = start + 3 * (offsets.size - 1)
                fixes +
                    (1..ZEROS).map {
                            k ->
                        FixEdit(end + 3 * k, 0.0, back * (1.0 - k.toDouble() / ZEROS), accuracy = 8.5, speed = 0.0, speedAccuracy = 4.5)
                    }
            }
        return Scenario(
            "walk, FLP-like indoor stop 15 min with garbage Doppler bursts under 5-7 m/s speed accuracies, auto-pause on @3s",
            SyntheticRoutes.walk,
            WALK_IN + STOP + WALK_OUT,
            3,
            0.1,
            3_631L,
            stops = listOf(stop),
            edits = edits,
            flp = FlpProfile(indoor = listOf(stop)),
        )
    }

    private fun signalLossArrival(): Scenario {
        val t = SIGNAL_LOSS_AT
        val edits =
            listOf(
                FixEdit(t, 0.0, -59.0, accuracy = 6.6, speed = 13.1, speedAccuracy = 7.2, bearing = 174.0),
                FixEdit(t + 1, 0.0, -74.0, accuracy = 7.3, speed = 16.0, speedAccuracy = 1.5, bearing = 174.0),
                FixEdit(t + 9, -3.0, -184.0, accuracy = 90.0, speed = 14.5, speedAccuracy = 1.5, bearing = 173.0),
                FixEdit(t + 17, -2.0, -7.0, accuracy = 13.7, speed = 11.1, speedAccuracy = 1.5, bearing = 352.0),
                FixEdit(t + 18, -1.0, -3.0, accuracy = 13.5, speed = 2.8, speedAccuracy = 1.5, bearing = 352.0),
                FixEdit(t + 19, 0.0, -1.0, accuracy = 12.4, speed = 1.0, speedAccuracy = 1.5, bearing = 353.0),
            )
        return Scenario(
            "car, FLP-like arrival then false fast fixes at a signal loss, auto-pause off @1s",
            listOf(Straight(900.0, 12.0), Straight(200.0, 12.0)),
            ARRIVAL_STOP_END + 30,
            1,
            0.15,
            1_641L,
            stops = listOf(ARRIVAL_STOP_FROM.toDouble()..ARRIVAL_STOP_END.toDouble()),
            extraGaps = listOf((t + 2).toDouble()..(t + 8).toDouble(), (t + 10).toDouble()..(t + 16).toDouble()),
            edits = edits,
            flp = FlpProfile(movingDopplerSigma = 0.15, driving = true, heldStops = true),
            autoPause = false,
        )
    }

    private fun carParkHole(): Scenario {
        val last = HOLE_AFTER
        val arrival =
            (0 until 8).map { i -> FixEdit(last - 24 + 3 * i, 0.0, 0.0, accuracy = 2.0, speed = 0.0, speedAccuracy = 0.7 + 0.85 * i) } +
                FixEdit(last, 6.6, -8.0, accuracy = 5.7, speed = 1.05, speedAccuracy = 6.9, bearing = 139.0)
        val network =
            listOf(0.33, 0.21, 0.12, 0.02, 0.02).mapIndexed { i, speed ->
                FixEdit(
                    last + HOLE_SECONDS + 3 * i,
                    7.1,
                    -2.2,
                    accuracy = 13.0,
                    speed = speed,
                    speedAccuracy = 1.5,
                    bearing = if (speed >= 0.1) 10.0 else null,
                )
            }
        return Scenario(
            "car, FLP-like car-park arrival with an 18 s hole then still network fixes, auto-pause on @3s",
            listOf(Straight(600.0, 10.0), Straight(400.0, 10.0)),
            CAR_PARK_END + 80,
            3,
            0.15,
            3_651L,
            stops = listOf(CAR_PARK_FROM.toDouble()..CAR_PARK_END.toDouble()),
            extraGaps = listOf((last + 1).toDouble()..(last + HOLE_SECONDS - 1).toDouble()),
            edits = arrival + network,
            flp = FlpProfile(movingDopplerSigma = 0.15, driving = true, heldStops = true),
        )
    }

    private const val PARKED = 180
    private const val FROZEN_FIXES = 9
    private const val WALK_IN = 200
    private const val STOP = 900
    private const val WALK_OUT = 200
    private const val ZEROS = 6
    private const val SIGNAL_LOSS_AT = 130
    private const val ARRIVAL_STOP_FROM = 90
    private const val ARRIVAL_STOP_END = 260
    private const val CAR_PARK_FROM = 72
    private const val CAR_PARK_END = 420
    private const val HOLE_AFTER = 120
    private const val HOLE_SECONDS = 18
}
