package com.personaltrack.stats.smoothing

/**
 * FLP-like 3 s scenarios with auto-pause on around a paused resume and the reported speed accuracy (bench
 * scenario addition of 2026-10-20). The owner's third preprod trip (3 s, auto-pause on; private analysis,
 * aggregates only) resumed four times indoors on bursts of 4-5 fixes reading 1.0-2.4 m/s for 9 s, each with a
 * speed accuracy of 2.7-7.6 m/s, i.e. at or above the speed itself: lasting past the 8 s confirmation, they
 * resumed where the 2-fix glitch of [FlpLikeScenarios.scenarios3s] did not. No real coordinate.
 *
 * - **Indoor bursts**: a 15 min indoor stop where, once paused, four bursts of 3-5 fixes read 1.2-2.5 m/s at
 *   a rounded speed accuracy of 3.5-6.9 m/s, the positions jumping 15-35 m along one axis (north, then south),
 *   each followed by exact zeros while the positions come back. None may resume.
 * - **Car pulling away**: parked 4 min (paused), then 15 m at 1.2 m/s and 20 m at 2 m/s before the street,
 *   under a rounded speed accuracy of 0.9-1.6 m/s for the first 39 s. Must resume and keep its departure.
 * - **Start from rest after a poor first fix** (addition of 2026-10-20, departure offset): 4 min standing
 *   outdoors (paused), then a walk at 1.4 m/s whose Doppler under-reads by 8.5 % while claiming 0.25 m/s, as
 *   the owner's phone does on foot; the departure's first two fixes land 12 and 6 m to the right of the path
 *   at a 16 and 9 m accuracy, their Doppler bearings 59 deg right of it. The drawn start must follow the path.
 * - **Walker leaving a building**: 5 min indoors (paused), then a walk at 1.2 m/s whose first 90 s read a
 *   rounded speed accuracy of 1.5-1.9 m/s, above every reading of the speed. Must resume on its drift
 *   before the accuracy recovers.
 */
internal object PausedResumeScenarios {
    fun scenarios(): List<Scenario> = listOf(burstStop(), carPullAway(), walkerLeaving(), poorFirstFixDeparture())

    private class Burst(
        val start: Int,
        val sign: Double,
        val offsets: List<Double>,
        val speeds: List<Double>,
        val speedAccuracies: List<Double>,
    )

    private val bursts =
        listOf(
            Burst(501, 1.0, listOf(18.0, 27.0, 33.0, 31.0, 24.0), listOf(1.6, 2.1, 2.5, 1.9, 1.4), listOf(3.9, 4.0, 4.3, 4.4, 3.8)),
            Burst(651, -1.0, listOf(16.0, 31.0, 35.0, 22.0), listOf(1.3, 1.8, 2.4, 1.2), listOf(4.4, 4.9, 5.4, 6.9)),
            Burst(801, 1.0, listOf(20.0, 34.0, 26.0), listOf(1.5, 2.2, 1.6), listOf(3.5, 5.1, 5.2)),
            Burst(951, -1.0, listOf(15.0, 26.0, 32.0, 35.0, 29.0), listOf(1.4, 1.5, 2.4, 2.3, 2.3), listOf(5.1, 5.2, 5.3, 5.8, 6.6)),
        )

    private fun burstStop(): Scenario {
        val stop = WALK_IN_SECONDS.toDouble()..(WALK_IN_SECONDS + STOP_SECONDS).toDouble()
        val edits =
            bursts.flatMap { burst ->
                val fixes =
                    burst.offsets.indices.map { i ->
                        FixEdit(
                            burst.start + 3 * i,
                            0.0,
                            burst.sign * burst.offsets[i],
                            accuracy = BURST_ACCURACY,
                            speed = burst.speeds[i],
                            speedAccuracy = burst.speedAccuracies[i],
                        )
                    }
                val back = burst.sign * burst.offsets.last()
                val end = burst.start + 3 * (burst.offsets.size - 1)
                fixes + (1..ZERO_FIXES).map { k -> FixEdit(end + 3 * k, 0.0, back * (1.0 - k.toDouble() / ZERO_FIXES), speed = 0.0) }
            }
        return Scenario(
            "walk, FLP-like indoor stop 15 min with four uncertain Doppler bursts, auto-pause on @3s",
            SyntheticRoutes.walk,
            WALK_IN_SECONDS + STOP_SECONDS + WALK_OUT_SECONDS,
            3,
            0.1,
            3_261L,
            stops = listOf(stop),
            edits = edits,
            flp = FlpProfile(indoor = listOf(stop)),
        )
    }

    private fun carPullAway(): Scenario {
        val accuracies = listOf(1.6, 1.4, 1.5, 1.2, 0.9, 1.1, 1.3, 1.0, 1.6, 1.2, 0.9, 1.4, 1.1)
        return Scenario(
            "car, FLP-like parked 4 min then pulling away slowly under a rounded speed accuracy, auto-pause on @3s",
            listOf(Straight(15.0, 1.2), Straight(20.0, 2.0), Straight(600.0, 12.0), Arc(8.0, 90.0, 6.0), Straight(400.0, 12.0)),
            PARKED_SECONDS + 150,
            3,
            0.15,
            3_272L,
            stops = listOf(0.0..PARKED_SECONDS.toDouble()),
            edits = accuracies.mapIndexed { i, accuracy -> FixEdit(PARKED_SECONDS + 3 * i, 0.0, 0.0, speedAccuracy = accuracy) },
            flp = FlpProfile(movingDopplerSigma = 0.15, driving = true),
        )
    }

    private fun walkerLeaving(): Scenario {
        val indoor = 0.0..INDOORS_SECONDS.toDouble()
        val accuracies = (0 until LARGE_ACCURACY_SECONDS / 3).map { LARGE_ACCURACIES[it % LARGE_ACCURACIES.size] }
        return Scenario(
            "walk, FLP-like 5 min indoors then leaving under a large rounded speed accuracy, auto-pause on @3s",
            listOf(Straight(400.0, 1.2)),
            INDOORS_SECONDS + 200,
            3,
            0.1,
            3_281L,
            stops = listOf(indoor),
            edits = accuracies.mapIndexed { i, accuracy -> FixEdit(INDOORS_SECONDS + 3 * i, 0.0, 0.0, speedAccuracy = accuracy) },
            flp = FlpProfile(indoor = listOf(indoor)),
        )
    }

    private fun poorFirstFixDeparture(): Scenario {
        val first = STANDING_SECONDS + 3
        return Scenario(
            "walk, FLP-like 4 min standing then leaving after a poor first fix, auto-pause on @3s",
            listOf(Straight(150.0, 1.4), Arc(4.0, 90.0, 1.2), Straight(250.0, 1.4)),
            STANDING_SECONDS + 320,
            3,
            0.1,
            3_291L,
            stops = listOf(0.0..STANDING_SECONDS.toDouble()),
            edits =
                listOf(
                    FixEdit(first, 10.3, 6.2, accuracy = 16.5, speed = 1.2),
                    FixEdit(first + 3, 5.1, 3.1, accuracy = 8.9, speed = 1.25),
                ),
            flp = FlpProfile(speedAccuracy = 0.25, movingSpeedScale = 0.915),
        )
    }

    private const val STANDING_SECONDS = 240
    private const val WALK_IN_SECONDS = 200
    private const val STOP_SECONDS = 900
    private const val WALK_OUT_SECONDS = 200
    private const val BURST_ACCURACY = 5.0
    private const val ZERO_FIXES = 6
    private const val PARKED_SECONDS = 240
    private const val INDOORS_SECONDS = 300

    private const val LARGE_ACCURACY_SECONDS = 90
    private val LARGE_ACCURACIES = listOf(1.6, 1.8, 1.5, 1.7, 1.9, 1.6, 1.5)

    /** First second the walker of [walkerLeaving] reads a credible speed accuracy again. */
    const val WALKER_CREDIBLE_FROM_SECOND = INDOORS_SECONDS + LARGE_ACCURACY_SECONDS
}
