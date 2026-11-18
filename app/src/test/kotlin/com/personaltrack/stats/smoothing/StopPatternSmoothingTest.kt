package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertTrue
import org.junit.Test

/** [RobustTrackSmoother] at the standstills of [StopPatternScenarios]. */
class StopPatternSmoothingTest {
    private fun length(
        lat: List<Double>,
        lon: List<Double>,
    ) = (1 until lat.size).sumOf { Geo.haversineMeters(lat[it - 1], lon[it - 1], lat[it], lon[it]) }

    /** Raw and drawn length over the fixes the truth spent stopped. */
    private fun stopLengths(
        fixes: List<TrackPointEntity>,
        stationary: BooleanArray,
    ): Pair<Double, Double> {
        val track = RobustTrackSmoother.smooth(fixes)
        val stop = fixes.indices.filter { stationary[it] }
        return length(stop.map { fixes[it].lat }, stop.map { fixes[it].lon }) to
            length(stop.map { track.lat[it] }, stop.map { track.lon[it] })
    }

    @Test
    fun `a dense stop the Doppler reports still is held, however far its fixes wander`() {
        StopPatternScenarios.scenarios().filter { "dense" in it.name }.forEach { scenario ->
            val track = generate(scenario)
            val (raw, drawn) = stopLengths(track.fixes, track.stationary)
            // Without the Doppler-still window 46 % (old trip) and 36 % of the raw wander were drawn;
            // with it 28 % and 24 %.
            assertTrue("${scenario.name}: drawn $drawn m of $raw m", drawn < 0.3 * raw)
        }
    }

    @Test
    fun `a long indoor stop of a fused provider collapses to a point`() {
        val scenario = FlpLikeScenarios.scenarios().first { "55 min" in it.name }
        val track = generate(scenario)
        // The walk starts from rest outdoors: only the indoor stop after it is measured.
        val indoor = BooleanArray(track.fixes.size) { track.stationary[it] && track.fixes[it].ts - BASE_TS > 60_000L }
        val (raw, drawn) = stopLengths(track.fixes, indoor)
        // 0.24.0 drew 210 m of the 55 minutes' wander (the raw fixes: 1.4 km).
        assertTrue("drawn $drawn m of $raw m", drawn < 20.0)
    }
}
