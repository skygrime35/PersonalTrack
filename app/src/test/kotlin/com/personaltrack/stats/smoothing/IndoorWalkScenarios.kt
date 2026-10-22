package com.personaltrack.stats.smoothing

/**
 * FLP-like scenarios (bench scenario addition of 2026-10-21, indoor walk) from the owner's climbing-gym visits of 2026-10-13
 * (1 Hz, auto-pause off) and 2026-10-21 (ultra 1 Hz with 2-3 Hz extras, auto-pause off); private analysis, aggregates
 * only, no real coordinate. Ground truth from the owner: he walks in, crosses to the changing room and leaves the phone in
 * a locker for the session.
 *
 * - **Walk to a locker under a still Doppler**: a walk outdoors, then about 40 m indoors at 1 m/s round a corner while the
 *   Doppler reads about 0.1 m/s (never exactly 0, course along the path) at a constant 3.0 m accuracy, then 20 minutes in
 *   the locker with the indoor wander, then the same walk out. On the trips the indoor fixes walked 15-30 m at 0.6-1.1 m/s
 *   over 20-35 s while the Doppler read 0.06-0.15 m/s; the drawn line cut the walk and held the stop 15-20 m off it.
 * - **Guard, a sweep under exact zeros**: a 10-minute indoor stop whose Doppler reads exactly 0 throughout while the
 *   positions sweep 40 m out and back at 2 m/s (the 2026-10-13 trip's home evening: exact zeros at every fix while the
 *   fixes swept 25-90 m at 1.3-4.5 m/s, drift the drawn line must keep ignoring).
 */
internal object IndoorWalkScenarios {
    fun scenarios(): List<Scenario> = listOf(lockerWalk(1, 1_501L), zeroSweepStop())

    fun scenarios3s(): List<Scenario> = listOf(lockerWalk(3, 3_501L))

    private fun lockerWalk(
        interval: Int,
        seed: Long,
    ): Scenario {
        val stop = LOCKER_FROM.toDouble()..(LOCKER_FROM + LOCKER_SECONDS).toDouble()
        val walkIn = INDOOR_FROM.toDouble()..LOCKER_FROM.toDouble()
        val walkOut = stop.endInclusive..(stop.endInclusive + INDOOR_WALK_SECONDS)
        return Scenario(
            "walk, FLP-like indoor walk to a locker under a still Doppler, 20 min stop, auto-pause off @${interval}s",
            listOf(
                Straight(OUTDOOR_METERS, 1.3),
                Straight(15.0, 1.0),
                Arc(2.0, 90.0, 0.8),
                Straight(25.0, 1.0),
                Straight(25.0, 1.0),
                Arc(2.0, -90.0, 0.8),
                Straight(15.0, 1.0),
                Straight(OUTDOOR_METERS, 1.3),
            ),
            walkOut.endInclusive.toInt() + OUTDOOR_SECONDS,
            interval,
            0.1,
            seed,
            stops = listOf(stop),
            flp =
                FlpProfile(
                    indoor = listOf(walkIn.start..walkOut.endInclusive),
                    quietWalking = listOf(walkIn, walkOut),
                    speedAccuracy = 0.2,
                ),
            autoPause = false,
        )
    }

    private fun zeroSweepStop(): Scenario {
        val stopEnd = SWEEP_STOP_FROM + SWEEP_STOP_SECONDS
        val sweepFrom = SWEEP_STOP_FROM + SWEEP_AFTER_SECONDS
        val edits =
            (SWEEP_STOP_FROM + 1 until stopEnd).map { second ->
                val t = second - sweepFrom
                val offset =
                    when {
                        t < 0 || t >= 2 * SWEEP_LEG_SECONDS -> 0.0
                        t < SWEEP_LEG_SECONDS -> SWEEP_METERS * t / SWEEP_LEG_SECONDS
                        else -> SWEEP_METERS * (2 * SWEEP_LEG_SECONDS - t) / SWEEP_LEG_SECONDS
                    }
                FixEdit(second, offset, 0.0, speed = 0.0)
            }
        val stop = SWEEP_STOP_FROM.toDouble()..stopEnd.toDouble()
        return Scenario(
            "walk, FLP-like indoor stop with a 40 m sweep under exact zeros, auto-pause off @1s",
            listOf(Straight(OUTDOOR_METERS, 1.3), Straight(OUTDOOR_METERS, 1.3)),
            stopEnd + OUTDOOR_SECONDS,
            1,
            0.1,
            1_511L,
            stops = listOf(stop),
            edits = edits,
            flp = FlpProfile(indoor = listOf(stop)),
            autoPause = false,
        )
    }

    private const val OUTDOOR_METERS = 150.0
    private const val OUTDOOR_SECONDS = 130
    private const val INDOOR_FROM = 118
    private const val INDOOR_WALK_SECONDS = 45
    private const val LOCKER_FROM = INDOOR_FROM + INDOOR_WALK_SECONDS
    private const val LOCKER_SECONDS = 1_200
    private const val SWEEP_STOP_FROM = 120
    private const val SWEEP_STOP_SECONDS = 600
    private const val SWEEP_AFTER_SECONDS = 240
    private const val SWEEP_LEG_SECONDS = 20
    private const val SWEEP_METERS = 40.0
}
