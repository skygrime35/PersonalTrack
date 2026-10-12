package com.personaltrack.stats.smoothing

/**
 * The emulator defect of 0.22.0 as synthetic scenarios: the urban car route ([SyntheticRoutes.urbanCar])
 * with a 20 s stop at a light and a 12 s outage after the roundabout, at 1 s and 7 s, once with a
 * sound bearing and once per [BearingFault]. Speed, speed accuracy and positions are those of a
 * healthy device (and identical across the fault variants of one interval); only the bearing lies.
 * Part of the bench's SYNTHETIC set since the bearing-robustness fix.
 */
internal object BadBearingScenarios {
    fun scenarios(): List<Scenario> =
        listOf(1, 7).flatMap { interval ->
            BearingFault.entries.map { fault ->
                Scenario(
                    "car urban, bearing ${fault.name.lowercase()} @${interval}s",
                    SyntheticRoutes.urbanCar,
                    DURATION_SECONDS,
                    interval,
                    0.5,
                    808L + interval,
                    stops = listOf(STOP),
                    gapSeconds = GAP,
                    bearingFault = fault,
                )
            }
        }

    const val DURATION_SECONDS = 205
    val STOP = 62.0..82.0
    val GAP = 150.0..161.0
}
