package com.personaltrack.stats.smoothing

import java.util.Random
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Synthetic reproductions of the two standstill defects a real multi-month backup still showed after
 * the break-pattern fixes (2026-10-12), as bench scenarios: no real coordinate, only the patterns. Part
 * of the bench's SYNTHETIC set since then.
 *
 * - **Dense indoor stop**: a long stop indoors with a fix every 7 s, the fixes wandering 20-60 m around
 *   the true spot (a slow, correlated wander, not white noise) while reporting an optimistic 3-8 m
 *   accuracy, and the Doppler reading still (under 0.5 m/s). Once as an old trip (no speed accuracy, no
 *   bearing), once through the current recorder.
 * - **Lone far fix at a stop between long holes**: an old trip's sparse stop (a fix every 18-200 s) where
 *   three fixes, each alone between holes of a minute or more, landed 60-95 m off, out and back, under
 *   the 100 m isolated-fix threshold.
 */
internal object StopPatternScenarios {
    fun scenarios(): List<Scenario> = denseStops() + loneFarFixes()

    private fun denseStops(): List<Scenario> =
        listOf(true, false).map { old ->
            Scenario(
                if (old) "walk, dense indoor stop, 0.18-style @7s" else "walk, dense indoor stop @7s",
                SyntheticRoutes.walk,
                2_000,
                7,
                0.15,
                if (old) 971L else 973L,
                stops = listOf(STOP_START..STOP_END),
                edits = indoorWander(if (old) 977L else 979L),
                prerecorded = old,
            )
        }

    private fun loneFarFixes(): List<Scenario> =
        listOf(
            Scenario(
                "walk, lone far fixes at a sparse stop, 0.18-style @7s",
                SyntheticRoutes.walk,
                2_000,
                7,
                0.15,
                981L,
                stops = listOf(STOP_START..STOP_END),
                extraGaps = sparseAround(LONE_FIX_SECONDS),
                edits =
                    LONE_FIX_SECONDS.zip(LONE_FIX_OFFSETS).map { (second, offset) ->
                        FixEdit(second, offset.first, offset.second, accuracy = LONE_FIX_ACCURACY, speed = 0.1)
                    },
                prerecorded = true,
            ),
        )

    /**
     * Every fix of the stop (seconds on the 7 s grid) moved by a slowly wandering offset: an AR(1)
     * process with a 120 s correlation time and a [WANDER_SIGMA_METERS] sigma per axis (so most fixes
     * sit 20-60 m off), reported at 3-8 m accuracy with a still Doppler reading.
     */
    private fun indoorWander(seed: Long): List<FixEdit> {
        val random = Random(seed)
        val decay = exp(-7.0 / WANDER_TAU_SECONDS)
        val innovation = sqrt(1.0 - decay * decay)
        var east = WANDER_SIGMA_METERS * random.nextGaussian()
        var north = WANDER_SIGMA_METERS * random.nextGaussian()
        val first = (STOP_START.toInt() + 6) / 7 * 7 + 7
        return (first..STOP_END.toInt() - 7 step 7).map { second ->
            east = decay * east + innovation * WANDER_SIGMA_METERS * random.nextGaussian()
            north = decay * north + innovation * WANDER_SIGMA_METERS * random.nextGaussian()
            val speed = hypot(0.12 * random.nextGaussian(), 0.12 * random.nextGaussian())
            FixEdit(second, east, north, accuracy = 3.0 + 5.0 * random.nextDouble(), speed = speed)
        }
    }

    /** Holes over the stop that leave a fix every 70-140 s, each of [kept] alone between two holes of
     *  at least a minute. */
    private fun sparseAround(kept: List<Int>): List<ClosedFloatingPointRange<Double>> {
        val keep = (SPARSE_KEPT + kept).sorted()
        val from = STOP_START.toInt() + 7
        val to = STOP_END.toInt() - 7
        return (listOf(from - 1) + keep + (to + 1)).zipWithNext { a, b -> (a + 1.0)..(b - 1.0) }.filter { it.start <= it.endInclusive }
    }

    private const val STOP_START = 400.0
    private const val STOP_END = 1_600.0
    private const val WANDER_SIGMA_METERS = 25.0
    private const val WANDER_TAU_SECONDS = 120.0

    /** The sound fixes of the sparse stop (on the 7 s grid). */
    private val SPARSE_KEPT = listOf(490, 588, 700, 812, 952, 1_064, 1_190, 1_302, 1_428, 1_540)

    /** The three far fixes, each between two sound fixes over a minute away (on the 7 s grid). */
    private val LONE_FIX_SECONDS = listOf(637, 1_001, 1_365)
    private val LONE_FIX_OFFSETS = listOf(62.0 to 30.0, -45.0 to -78.0, 20.0 to 92.0)
    private const val LONE_FIX_ACCURACY = 12.0
}
