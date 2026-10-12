package com.personaltrack.stats.smoothing

import java.util.Random

/**
 * Synthetic reproductions of the defects a real multi-month backup showed around breaks in the trace
 * (2026-10-12), as bench scenarios: no real coordinate, only the patterns. Part of the bench's
 * SYNTHETIC set since then.
 *
 * - **Isolated far fix between outages**: one fix hundreds of metres off, alone between two delivery
 *   holes, so it forms a run of its own; the continuous line drew it as an out-and-back needle.
 * - **Run-end jump at a stop**: at a standstill (Doppler near 0) the last fix before an outage, or
 *   the first after it, jumps 100-120 m; at a run end the robust reweighting had no neighbour on one
 *   side to outvote it.
 * - **Sparse 0.18-style stop**: a trip as the pre-0.21 recorder stored it, a long stop thinned to fixes
 *   18-200 s apart in one segment; each became a run of its own, copied raw, and the stop drew as a
 *   cloud of jumps.
 * - **1 s dropouts**: an ultra-precision recording whose delivery keeps pausing 4-10 s; the 3 s segment
 *   rule cut it into 1-2 point segments, each copied raw.
 */
internal object BreakPatternScenarios {
    fun scenarios(): List<Scenario> = farFix() + runEndJump() + sparseStop() + dropouts()

    private fun farFix(): List<Scenario> =
        listOf(
            Scenario(
                "walk, far fix between outages @1s",
                SyntheticRoutes.walk,
                900,
                1,
                0.3,
                911L,
                extraGaps = listOf(300.0..319.0, 321.0..345.0),
                edits = listOf(FixEdit(320, 0.0, FAR_FIX_METERS, accuracy = 12.0)),
            ),
            Scenario(
                "car urban, far fix between outages @7s",
                SyntheticRoutes.urbanCar,
                BadBearingScenarios.DURATION_SECONDS,
                7,
                0.5,
                917L,
                extraGaps = listOf(78.0..111.0, 113.0..139.0),
                edits = listOf(FixEdit(112, -FAR_FIX_METERS, 0.0, accuracy = 15.0)),
            ),
        )

    private fun runEndJump(): List<Scenario> =
        listOf(
            Scenario(
                "walk, run-end jump at a stop @1s",
                SyntheticRoutes.walk,
                700,
                1,
                0.15,
                921L,
                stops = listOf(300.0..390.0),
                extraGaps = listOf(340.0..357.0),
                edits = listOf(FixEdit(339, JUMP_METERS, 0.0, accuracy = 9.0, speed = 0.0)),
            ),
            Scenario(
                "walk, 0.18-style burst with a run-end jump @1s",
                SyntheticRoutes.walk,
                800,
                1,
                0.15,
                925L,
                stops = listOf(300.0..530.0),
                extraGaps = keepOnly(306, 529, BURST_KEPT_SECONDS),
                edits =
                    listOf(
                        FixEdit(BURST_JUMP_SECONDS[0], 0.0, JUMP_METERS, accuracy = 9.0, speed = 0.0),
                        FixEdit(BURST_JUMP_SECONDS[1], 6.0, JUMP_METERS - 7.0, accuracy = 9.0, speed = 0.0),
                    ),
                prerecorded = true,
                segmentGapSeconds = 3,
            ),
        )

    private fun sparseStop(): List<Scenario> =
        listOf(
            Scenario(
                "walk, sparse 0.18-style stop @7s",
                SyntheticRoutes.walk,
                2_500,
                7,
                0.15,
                931L,
                stops = listOf(400.0..2_200.0),
                sigmaRange = 4.0..8.0,
                extraGaps = thinnedStop(406, 2_198, 7, 937L),
                prerecorded = true,
            ),
            Scenario(
                "car, sparse 0.18-style stop @7s",
                SyntheticRoutes.car,
                1_700,
                7,
                0.15,
                941L,
                stops = listOf(200.0..1_400.0),
                sigmaRange = 4.0..8.0,
                extraGaps = thinnedStop(210, 1_399, 7, 947L),
                prerecorded = true,
            ),
        )

    private fun dropouts(): List<Scenario> =
        listOf(
            Scenario(
                "walk, 1 s dropouts 4-10 s @1s",
                SyntheticRoutes.walk,
                900,
                1,
                0.3,
                951L,
                extraGaps = dropoutGaps(200, 600, 957L),
            ),
            Scenario(
                "car, 1 s dropouts 4-10 s @1s",
                SyntheticRoutes.car,
                600,
                1,
                0.5,
                961L,
                extraGaps = dropoutGaps(100, 450, 967L),
            ),
        )

    /** The holes that leave, of the fixes a [interval]-second cadence draws in `[from, to]`, one every
     *  18-200 s: what the pre-0.21 recorder's gates kept of a stop. */
    private fun thinnedStop(
        from: Int,
        to: Int,
        interval: Int,
        seed: Long,
    ): List<ClosedFloatingPointRange<Double>> {
        val random = Random(seed)
        val gaps = ArrayList<ClosedFloatingPointRange<Double>>()
        var kept = from
        while (true) {
            val spacing = SPARSE_MIN_SECONDS + random.nextInt(SPARSE_MAX_SECONDS - SPARSE_MIN_SECONDS + 1)
            val next = (kept + spacing + interval - 1) / interval * interval
            if (next > to) {
                gaps += (kept + 1.0)..to.toDouble()
                return gaps
            }
            gaps += (kept + 1.0)..(next - 1.0)
            kept = next
        }
    }

    /** The holes that leave, in `[from, to]`, only the fixes of [kept]. */
    private fun keepOnly(
        from: Int,
        to: Int,
        kept: List<Int>,
    ): List<ClosedFloatingPointRange<Double>> =
        (listOf(from - 1) + kept + (to + 1)).zipWithNext { a, b -> (a + 1.0)..(b - 1.0) }.filter { it.start <= it.endInclusive }

    /** Between [from] and [to] s, 1-2 delivered fixes then a 4-10 s silence, over and over. */
    private fun dropoutGaps(
        from: Int,
        to: Int,
        seed: Long,
    ): List<ClosedFloatingPointRange<Double>> {
        val random = Random(seed)
        val gaps = ArrayList<ClosedFloatingPointRange<Double>>()
        var second = from
        while (second < to) {
            second += 1 + random.nextInt(2)
            val silence = 4 + random.nextInt(7)
            gaps += second.toDouble()..(second + silence - 1.0)
            second += silence
        }
        return gaps
    }

    private const val FAR_FIX_METERS = 900.0
    private const val JUMP_METERS = 120.0

    /**
     * The stop of the burst scenario as the pre-0.21 recorder kept it at 1 s: lone fixes 6-68 s apart,
     * then a burst of three 2 s apart whose first two jumped [JUMP_METERS] ([BURST_JUMP_SECONDS]) at a
     * zero Doppler speed, a 10 s hole, and fixes 1-3 s apart again. With the 3 s break rule the burst is
     * a three-point segment whose majority is the jump.
     */
    private val BURST_KEPT_SECONDS = listOf(312, 380, 414, 435, 488, 490, 492, 502, 508, 509, 511, 512, 513, 515, 518, 519)
    private val BURST_JUMP_SECONDS = listOf(488, 490)
    private const val SPARSE_MIN_SECONDS = 18
    private const val SPARSE_MAX_SECONDS = 200
}
