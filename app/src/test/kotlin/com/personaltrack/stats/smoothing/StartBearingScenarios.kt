package com.personaltrack.stats.smoothing

/**
 * FLP-like 3 s scenarios with auto-pause on (bench scenario addition of 2026-10-21) from the owner's fourth
 * preprod trip (0.25.5, 3 s, auto-pause on; private analysis, aggregates only). No real coordinate.
 *
 * - **Indoor start**: the recording starts indoors. The first fix has no speed (23 m accuracy), then the
 *   positions jump 15-20 m while the Doppler reads exactly 0 under a 0.1-rounded speed accuracy of 1.9-4.3 m/s,
 *   with a few credible low readings and one uncertain 0.75 m/s; the auto-pause engages two minutes in, and a
 *   real walk leaves 10 minutes later. The trip stored 23 fixes of that jitter (27.5 m, 41 s of moving time).
 * - **Placeholder bearing**: a walk north with a 4 min stop whose arrival and departure carry the fused
 *   provider's placeholder bearing, exactly 90.0, first on a fix with no speed, then on the next fixes with a
 *   speed (16 of the trip's 224 bearings read exactly 90.0, 26 deg median deviation from the chord heading
 *   against 1 deg for the others; 8-10 m hooks at walking arrivals and departures).
 * - **Guards, eastward drives**: a straight eastward drive with real bearings near 90 (never exactly 90.0), and
 *   the same drive whose first fixes and the fixes after a mid-drive fix without speed read exactly 90.0 while
 *   really heading east: what dropping a placeholder bearing costs when it was right.
 */
internal object StartBearingScenarios {
    fun scenarios(): List<Scenario> = listOf(indoorStart(), placeholderBearingWalk(), eastDrive(exact90 = false), eastDrive(exact90 = true))

    private fun indoorStart(): Scenario {
        val indoor = 0.0..INDOOR_START_SECONDS.toDouble()
        return Scenario(
            "walk, FLP-like indoor start with jitter then a pause, auto-pause on @3s",
            listOf(Straight(400.0, 1.3)),
            INDOOR_START_SECONDS + 330,
            3,
            0.1,
            3_301L,
            stops = listOf(indoor),
            edits = startJitter,
            flp = FlpProfile(indoor = listOf(indoor)),
        )
    }

    /** The field trip's start as edits of the drawn indoor fixes (offsets in metres, accuracy, Doppler, speed accuracy). */
    private val startJitter =
        listOf(
            FixEdit(0, 0.0, 0.0, accuracy = 23.0, noSpeed = true),
            FixEdit(3, 13.0, -10.0, accuracy = 60.0, speed = 0.0, speedAccuracy = 4.3),
            FixEdit(6, 3.0, -2.0, accuracy = 8.7, speed = 0.0, speedAccuracy = 2.9),
            FixEdit(9, 4.0, 4.0, accuracy = 9.3, speed = 0.0, speedAccuracy = 2.4),
            FixEdit(12, 9.0, 5.0, accuracy = 8.4, speed = 0.0, speedAccuracy = 1.9),
            FixEdit(15, 7.0, 5.0, accuracy = 17.7, noSpeed = true),
            FixEdit(18, 8.0, 6.0, accuracy = 25.0, speed = 0.75, speedAccuracy = 1.04),
            FixEdit(21, 9.0, 7.0, accuracy = 14.7, speed = 0.11, speedAccuracy = 0.24),
            FixEdit(24, 8.0, 6.0, accuracy = 9.6, speed = 0.075, speedAccuracy = 0.18),
            FixEdit(27, 8.0, 7.0, accuracy = 7.4, speed = 0.08, speedAccuracy = 0.19),
            FixEdit(30, 8.0, 6.0, accuracy = 6.6, speed = 0.06, speedAccuracy = 0.16),
            FixEdit(33, -5.0, 17.0, accuracy = 3.1, speed = 0.0, speedAccuracy = 2.4),
            FixEdit(36, -7.0, 19.0, accuracy = 3.1, speed = 0.0, speedAccuracy = 2.4),
            FixEdit(39, -7.0, 19.0, accuracy = 3.1, speed = 0.0, speedAccuracy = 2.5),
            FixEdit(42, -7.0, 19.0, accuracy = 3.05, speed = 0.0, speedAccuracy = 2.2),
            FixEdit(45, -7.0, 19.0, accuracy = 3.0, speed = 0.0, speedAccuracy = 2.3),
            FixEdit(48, -9.0, 21.0, accuracy = 3.1, speed = 0.0, speedAccuracy = 2.5),
            FixEdit(51, -9.0, 21.0, accuracy = 3.25, speed = 0.0, speedAccuracy = 3.3),
            FixEdit(54, -9.0, 21.0, accuracy = 3.2, speed = 0.0, speedAccuracy = 2.5),
            FixEdit(57, -9.0, 21.0, accuracy = 3.25, speed = 0.0, speedAccuracy = 2.0),
            FixEdit(60, 4.0, 13.0, accuracy = 18.5, noSpeed = true),
            FixEdit(63, 5.0, 14.0, accuracy = 28.0, speed = 0.6, speedAccuracy = 0.89),
            FixEdit(66, 3.0, 11.0, accuracy = 15.3, speed = 0.047, speedAccuracy = 0.12),
        )

    private fun placeholderBearingWalk(): Scenario {
        val arrival = STOP_FROM_SECONDS - 12
        val departure = STOP_TO_SECONDS - 3
        return Scenario(
            "walk, FLP-like stop whose arrival and departure carry a placeholder 90.0 bearing, auto-pause on @3s",
            listOf(Straight(460.0, 1.3)),
            STOP_TO_SECONDS + 200,
            3,
            0.1,
            3_313L,
            stops = listOf(STOP_FROM_SECONDS.toDouble()..STOP_TO_SECONDS.toDouble()),
            edits = arrivalChain(arrival) + departureChain(departure),
            flp = FlpProfile(speedAccuracy = 0.25),
        )
    }

    /** The field trip's walking arrival: a fix without speed reading 90.0, then three keeping it with the trip's speeds,
     *  speed accuracies and accuracies (a 2.7 m/s reading among them). */
    private fun arrivalChain(second: Int): List<FixEdit> =
        listOf(
            FixEdit(second, 0.0, 0.0, accuracy = 3.1, noSpeed = true, bearing = PLACEHOLDER_BEARING),
            FixEdit(second + 3, 0.0, 0.0, accuracy = 5.3, speed = 0.69, speedAccuracy = 0.89, bearing = PLACEHOLDER_BEARING),
            FixEdit(second + 6, 0.0, 0.0, accuracy = 5.3, speed = 0.12, speedAccuracy = 0.23, bearing = PLACEHOLDER_BEARING),
            FixEdit(second + 9, 0.0, 0.0, accuracy = 9.6, speed = 2.7, speedAccuracy = 0.25, bearing = PLACEHOLDER_BEARING),
        )

    /** The field trip's walking departure: a 90.0 bearing on the first fix with a speed (1.6 m/s, 3.8 m), here opened by a
     *  fix without speed, then one more fix keeping it. */
    private fun departureChain(second: Int): List<FixEdit> =
        listOf(
            FixEdit(second, 0.0, 0.0, accuracy = 3.1, noSpeed = true, bearing = PLACEHOLDER_BEARING),
            FixEdit(second + 3, 0.0, 0.0, accuracy = 3.8, speed = 1.6, speedAccuracy = 0.43, bearing = PLACEHOLDER_BEARING),
            FixEdit(second + 6, 0.0, 0.0, bearing = PLACEHOLDER_BEARING),
        )

    /** A fix without speed reading 90.0 at [second], then [length] - 1 fixes keeping 90.0 with their own speed. */
    private fun placeholderChain(
        second: Int,
        length: Int,
    ): List<FixEdit> =
        (0 until length).map { i ->
            FixEdit(second + 3 * i, 0.0, 0.0, noSpeed = i == 0, bearing = PLACEHOLDER_BEARING)
        }

    private fun eastDrive(exact90: Boolean): Scenario {
        val edits =
            if (exact90) {
                (0..2).map { FixEdit(3 * it, 0.0, 0.0, bearing = PLACEHOLDER_BEARING) } + placeholderChain(EAST_CHAIN_SECONDS, 4)
            } else {
                emptyList()
            }
        return Scenario(
            if (exact90) {
                "car, FLP-like eastward drive whose first fixes and a chain after a fix without speed read exactly 90.0 @3s"
            } else {
                "car, FLP-like eastward drive with real bearings near 90 @3s"
            },
            listOf(Arc(2.0, 90.0, 3.0), Straight(1_500.0, 13.0)),
            135,
            3,
            0.15,
            if (exact90) 3_331L else 3_321L,
            edits = edits,
            flp = FlpProfile(movingDopplerSigma = 0.15, driving = true),
        )
    }

    private const val INDOOR_START_SECONDS = 600
    private const val STOP_FROM_SECONDS = 165
    private const val STOP_TO_SECONDS = 405
    private const val EAST_CHAIN_SECONDS = 60
    private const val PLACEHOLDER_BEARING = 90.0
}
