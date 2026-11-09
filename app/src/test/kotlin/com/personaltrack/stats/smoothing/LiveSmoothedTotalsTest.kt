package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LiveSmoothedTotalsTest {
    private fun scenarioFixes(
        interval: Int,
        seed: Long,
    ): List<TrackPointEntity> =
        generate(
            Scenario("stop-and-go @${interval}s", SyntheticRoutes.walk, 1_100, interval, 0.3, seed, stops = SyntheticRoutes.minuteStops),
        ).fixes

    @Test
    fun `appended one by one, the totals end where a one-shot smoothing of the same points does`() {
        listOf(1 to 11L, 7 to 12L).forEach { (interval, seed) ->
            val fixes = scenarioFixes(interval, seed)
            val live = LiveSmoothedTotals()
            fixes.forEach { live.append(it) }
            val oneShot = SmoothedTotals.of(fixes)
            val gap = abs(live.distanceMeters - oneShot.distanceMeters) / oneShot.distanceMeters
            assertTrue("@${interval}s live ${live.distanceMeters} vs ${oneShot.distanceMeters}", gap < 0.005)
            assertEquals(
                "@${interval}s moving",
                oneShot.movingTimeMillis.toDouble(),
                live.movingTimeMillis.toDouble(),
                3.0 * interval * 1_000.0,
            )
        }
    }

    @Test
    fun `memory stays bounded by the window, not the trip`() {
        val fixes = generate(Scenario("walk @1s", SyntheticRoutes.walk, 3_000, 1, 0.3, 13L)).fixes
        val live = LiveSmoothedTotals()
        var largest = 0
        fixes.forEach {
            live.append(it)
            largest = maxOf(largest, live.bufferedPoints)
        }
        // Freeze age (60 s) + the smoother's overlap (60 s) + the stop context before it (120 s, StillStops.contextStart,
        // which holds the bearing tally's 45 s too), at 1 Hz.
        assertTrue("held $largest points", largest <= 241)
    }

    @Test
    fun `reset matches a one-shot smoothing exactly and appending continues from there`() {
        val fixes = scenarioFixes(1, 14L)
        val live = LiveSmoothedTotals()
        live.reset(fixes.subList(0, 600))
        val atReset = SmoothedTotals.of(fixes.subList(0, 600))
        assertEquals(atReset.distanceMeters, live.distanceMeters, 1e-9)
        assertEquals(atReset.movingTimeMillis, live.movingTimeMillis)

        fixes.subList(600, fixes.size).forEach { live.append(it) }
        val oneShot = SmoothedTotals.of(fixes)
        assertTrue(abs(live.distanceMeters - oneShot.distanceMeters) / oneShot.distanceMeters < 0.005)
    }

    @Test
    fun `reset to nothing, then the first point`() {
        val live = LiveSmoothedTotals()
        live.reset(emptyList())
        assertEquals(0.0, live.distanceMeters, 0.0)
        live.append(scenarioFixes(1, 15L).first())
        assertEquals(0.0, live.distanceMeters, 0.0)
        assertEquals(0L, live.movingTimeMillis)
    }

    @Test
    fun `an append costs a window's smoothing, whatever the trip length`() {
        val fixes = generate(Scenario("walk @1s", SyntheticRoutes.walk, 3_600, 1, 0.3, 16L)).fixes
        val warmup = LiveSmoothedTotals()
        fixes.take(600).forEach { warmup.append(it) }
        val live = LiveSmoothedTotals()
        val start = System.nanoTime()
        fixes.forEach { live.append(it) }
        val microsPerAppend = (System.nanoTime() - start) / 1_000.0 / fixes.size
        val resetStart = System.nanoTime()
        LiveSmoothedTotals().reset(fixes)
        val resetMillis = (System.nanoTime() - resetStart) / 1e6
        println("LiveSmoothedTotals: $microsPerAppend us per append at 1 Hz, reset of ${fixes.size} points $resetMillis ms")
        assertTrue("$microsPerAppend us per append", microsPerAppend < 5_000.0)
    }
}
