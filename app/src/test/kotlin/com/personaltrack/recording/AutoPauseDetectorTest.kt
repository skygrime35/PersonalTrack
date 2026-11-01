package com.personaltrack.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPauseDetectorTest {
    private val detector = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)

    // Rough meters-per-degree at lat 45 (matches the approximation used throughout the recording tests).
    private val metersPerLonDegree = 78_710.0

    private fun lonOffsetMeters(meters: Double) = meters / metersPerLonDegree

    // --- Pre-existing flat-radius behaviour (accuracy/speed omitted => identical to before) -----------

    @Test
    fun `first fix is never paused`() {
        assertFalse(detector.onFix(45.0, 5.0, 0L))
    }

    @Test
    fun `stays not paused while under the duration threshold`() {
        detector.onFix(45.0, 5.0, 0L)
        assertFalse(detector.onFix(45.0, 5.0, 90_000L))
    }

    @Test
    fun `enters pause once stationary for at least the threshold duration`() {
        detector.onFix(45.0, 5.0, 0L)
        detector.onFix(45.0, 5.00001, 60_000L)
        assertTrue(detector.onFix(45.0, 5.00001, 120_001L))
    }

    @Test
    fun `a paused detector resumes once a drift past twice the radius has lasted 30 s`() {
        detector.onFix(45.0, 5.0, 0L)
        assertTrue(detector.onFix(45.0, 5.0, 130_000L))
        val paused = (0..8).map { detector.onFix(45.0, 5.01 + 0.0001 * it, 131_000L + 4_000L * it) }
        // The streak starts at 131 s and lasts 30 s on the fix at 163 s.
        assertEquals(List(8) { true } + false, paused)
    }

    @Test
    fun `before a pause one fix past twice the radius still re-anchors at once`() {
        detector.onFix(45.0, 5.0, 0L)
        assertFalse(detector.onFix(45.0, 5.01, 100_000L))
        assertFalse(detector.onFix(45.0, 5.01, 219_000L))
    }

    // --- Paused: a provider glitch does not resume (2026-10-15 owner trip, 3 s interval) -----------------

    private fun pausedAt3s(): Long {
        var ts = 0L
        while (!detector.onFix(45.0, 5.0, ts, accuracyMeters = 3f, speedMps = 0.07f)) ts += 3_000L
        return ts
    }

    @Test
    fun `a 3-fix Doppler glitch with jumping positions then exact zeros does not resume a pause`() {
        var ts = pausedAt3s()
        // 2-4 m/s for 6 s while the positions jump 15, 31 and 45 m, then exact zeros 44-35 m away.
        val glitch = listOf(15.0 to 2.0f, 31.0 to 3.2f, 45.0 to 4.2f, 44.0 to 0f, 44.0 to 0f, 39.0 to 0f, 35.0 to 0f, 35.0 to 0f)
        glitch.forEach { (east, speed) ->
            ts += 3_000L
            assertTrue(detector.onFix(45.0, 5.0 + lonOffsetMeters(east), ts, accuracyMeters = 3.5f, speedMps = speed))
        }
    }

    @Test
    fun `a walk away from a pause at 3 s resumes once it has lasted 30 s`() {
        var ts = pausedAt3s()
        val paused =
            (1..11).map {
                ts += 3_000L
                detector.onFix(45.0, 5.0 + lonOffsetMeters(4.0 * it), ts, accuracyMeters = 3f, speedMps = 1.3f)
            }
        // The Doppler streak starts on the first fix and lasts 30 s on the eleventh.
        assertEquals(List(10) { true } + false, paused)
    }

    @Test
    fun `a sustained Doppler run whose fixes do not move past twice their accuracy does not resume a pause`() {
        var ts = pausedAt3s()
        // 40 s at 2-3 m/s under a confident speed accuracy (the owner's nights), the fixes 25-35 m away at an
        // indoor 25 m accuracy: their displacement since the run began stays under 50 m.
        (0 until 14).forEach { i ->
            ts += 3_000L
            val east = 25.0 + 10.0 * ((i % 3) - 1) / 2
            assertTrue(
                detector.onFix(45.0, 5.0 + lonOffsetMeters(east), ts, accuracyMeters = 25f, speedMps = 2.5f, speedAccuracyMps = 0.6f),
            )
        }
    }

    @Test
    fun `an exact-zero walking dip does not restart a paused confirmation`() {
        var ts = pausedAt3s()
        // A walk away at 1.3 m/s whose Doppler drops to exactly 0 for 6 s (fixes 4 and 5), the positions going on.
        val paused =
            (1..11).map {
                ts += 3_000L
                val speed = if (it == 4 || it == 5) 0f else 1.3f
                detector.onFix(45.0, 5.0 + lonOffsetMeters(4.0 * it), ts, accuracyMeters = 3f, speedMps = speed)
            }
        assertEquals(List(10) { true } + false, paused)
    }

    @Test
    fun `while paused a fix reading a still Doppler breaks the drift streak`() {
        var ts = pausedAt3s()
        // Past twice the radius, but the third fix reads 0.2 m/s: no resume until the restarted streak lasts 30 s.
        val speeds = listOf(1.5f, 0.8f, 0.2f) + List(11) { 0.8f }
        val paused =
            speeds.mapIndexed { i, speed ->
                ts += 3_000L
                detector.onFix(45.0, 5.0 + lonOffsetMeters(40.0 + i), ts, accuracyMeters = 3f, speedMps = speed)
            }
        assertEquals(List(13) { true } + false, paused)
    }

    // --- Paused: a Doppler reading within its own accuracy is no evidence (2026-10-19 owner trip, 3 s) -------

    @Test
    fun `a burst whose speed accuracy exceeds its speed does not resume a pause, without it it does`() {
        // 1.4-2.5 m/s over 33 s, the positions moving 2 m per fix but within twice the radius: only the Doppler
        // streak could resume.
        val burst = List(12) { i -> (1.4f + 0.1f * (i % 5)) to (3.8f + 0.1f * (i % 4)) }
        var ts = pausedAt3s()
        burst.forEachIndexed { i, (speed, speedAccuracy) ->
            ts += 3_000L
            assertTrue(
                detector.onFix(
                    45.0,
                    5.0 + lonOffsetMeters(2.0 * i),
                    ts,
                    accuracyMeters = 5f,
                    speedMps = speed,
                    speedAccuracyMps = speedAccuracy,
                ),
            )
        }
        val unqualified = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)
        var t = 0L
        while (!unqualified.onFix(45.0, 5.0, t, accuracyMeters = 3f, speedMps = 0.07f)) t += 3_000L
        val paused =
            burst.mapIndexed { i, (speed, _) ->
                t += 3_000L
                unqualified.onFix(45.0, 5.0 + lonOffsetMeters(2.0 * i), t, accuracyMeters = 5f, speedMps = speed)
            }
        // Without the speed accuracy, the run lasts 30 s on the 11th fix, the fixes 20 m from its first one.
        assertEquals(List(10) { true } + listOf(false, false), paused)
    }

    @Test
    fun `an uncertain reading neither counts toward nor breaks the Doppler streak, and starts the departure`() {
        var ts = pausedAt3s()
        val start = ts + 3_000L
        // A car pulling away: 1.2 m/s under a rounded 1.4-1.5 m/s accuracy, then readings above theirs, the
        // fixes 1.2 m apart (within the radius: no drift resume, and they leave it only through the run).
        val readings = listOf(1.2f to 1.5f, 1.2f to 1.4f, 1.3f to 0.9f, 1.4f to 1.5f) + List(11) { 2.1f to 1.0f }
        val paused =
            readings.mapIndexed { i, (speed, speedAccuracy) ->
                ts += 3_000L
                val east = if (i < 12) 1.2 * i else 14.0 + 10.0 * (i - 11)
                detector.onFix(
                    45.0,
                    5.0 + lonOffsetMeters(east),
                    ts,
                    accuracyMeters = 3f,
                    speedMps = speed,
                    speedAccuracyMps = speedAccuracy,
                )
            }
        // Certain readings from +9 s: the streak lasts 30 s on the 13th fix (+39 s), 24 m past the run's first fix.
        assertEquals(List(12) { true } + listOf(false, false, false), paused)
        assertEquals(start, detector.departureStartMillis)
    }

    @Test
    fun `within twice the radius an uncertain reading vetoes the drift streak like a still one`() {
        var ts = pausedAt3s()
        // 20-28 m away (radius 15 m, band 30 m) for 12 s, every reading uncertain: no resume.
        listOf(20.0, 24.0, 28.0, 26.0, 22.0).forEach { east ->
            ts += 3_000L
            assertTrue(detector.onFix(45.0, 5.0 + lonOffsetMeters(east), ts, accuracyMeters = 3f, speedMps = 1.2f, speedAccuracyMps = 1.6f))
        }
    }

    @Test
    fun `past twice the radius uncertain readings still resume on the drift`() {
        var ts = pausedAt3s()
        // A walker leaving a building at 1.2 m/s, every reading under a rounded 1.6 m/s accuracy.
        val paused =
            (0 until 14).map { i ->
                ts += 3_000L
                detector.onFix(
                    45.0,
                    5.0 + lonOffsetMeters(32.0 + 3.6 * i),
                    ts,
                    accuracyMeters = 3f,
                    speedMps = 1.2f,
                    speedAccuracyMps = 1.6f,
                )
            }
        // The stop's still Doppler median vetoes the first two fixes; the streak starts on the third (+9 s)
        // and lasts 30 s on the thirteenth (+39 s).
        assertEquals(List(12) { true } + listOf(false, false), paused)
    }

    @Test
    fun `before a pause an uncertain reading still re-anchors`() {
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = 3f, speedMps = 0.07f)
        // Crossing the anchor: 8 m west, then 7.5 m east (within the radius), 15.5 m apart within 20 s.
        detector.onFix(45.0, 5.0 + lonOffsetMeters(-8.0), 50_000L, accuracyMeters = 3f, speedMps = 0.07f)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(7.5), 60_000L, accuracyMeters = 3f, speedMps = 1.6f, speedAccuracyMps = 4f)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(7.5), 63_000L, accuracyMeters = 3f, speedMps = 1.6f, speedAccuracyMps = 4f)
        // Re-anchored at 63 s: still running 120 s after the first fix.
        assertFalse(detector.onFix(45.0, 5.0, 130_000L, accuracyMeters = 3f, speedMps = 0.07f))
    }

    @Test
    fun `before a pause a Doppler streak whose fixes stay put does not re-anchor`() {
        // The owner's 1 Hz nights: 1-5 s bursts at 1.6-3.4 m/s every minute or two, the fixes moving 4-17 m.
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = 6f, speedMps = 0.1f)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(3.0), 60_000L, accuracyMeters = 6f, speedMps = 2.4f, speedAccuracyMps = 0.5f)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(8.0), 61_000L, accuracyMeters = 6f, speedMps = 2.2f, speedAccuracyMps = 0.5f)
        assertTrue(detector.onFix(45.0, 5.0 + lonOffsetMeters(8.0), 120_001L, accuracyMeters = 6f, speedMps = 0.1f))
    }

    @Test
    fun `small drift under threshold does not reset the pause`() {
        detector.onFix(45.0, 5.0, 0L)
        assertTrue(detector.onFix(45.0, 5.0, 120_000L))
        assertTrue(detector.onFix(45.00001, 5.0, 121_000L))
    }

    @Test
    fun `reset clears the anchor so the next fix is not paused`() {
        detector.onFix(45.0, 5.0, 0L)
        detector.onFix(45.0, 5.0, 130_000L)
        detector.reset()
        assertFalse(detector.isPaused)
        assertFalse(detector.onFix(45.0, 5.0, 130_001L))
    }

    @Test
    fun `driftStreak starts at zero uniformly, even on the very first no-prior-anchor fix`() {
        // confirmResume no longer special-cases the first fix (no prior anchor) with a skipped
        // driftStreak reset — it is unconditional at every call site now. Observably this fix can only
        // ever have made driftStreak 0 either way (construction/reset both already leave it there), but
        // this locks the uniform contract: a lone ambiguous-band fix right after the very first fix
        // still only starts a streak (needs DRIFT_RESUME_STREAK consecutive), it does not re-anchor by
        // itself — same as any later anchor, no first-fix exception.
        val accuracy = 20f // radius = max(15, 30) = 30m, ambiguous band upper bound = 60m
        val fresh = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)
        fresh.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy) // very first fix: no-prior-anchor branch
        val stillCandidate = fresh.onFix(45.0, 5.0 + lonOffsetMeters(40.0), 7_000L, accuracyMeters = accuracy)
        assertFalse(stillCandidate)
        // Anchor never moved off the very first fix: waiting 120_001ms from it still pauses.
        assertTrue(fresh.onFix(45.0, 5.0, 120_001L, accuracyMeters = accuracy))
    }

    // --- Adaptive drift radius (accuracy) --------------------------------------------------------------

    @Test
    fun `poor accuracy widens the drift radius so a plausible indoor jump does not resume`() {
        val accuracy = 30f // adaptive radius = max(15, 1.5*30) = 45m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy)
        // ~23.6m jump: would resume under the flat 15m radius, but not under the 45m adaptive one.
        val stillCandidate = detector.onFix(45.0, 5.0 + lonOffsetMeters(23.6), 7_000L, accuracyMeters = accuracy)
        assertFalse(stillCandidate)
        // Confirm the anchor never moved: waiting out the full 2 minutes from the ORIGINAL anchor pauses.
        assertTrue(detector.onFix(45.0, 5.0, 120_001L, accuracyMeters = accuracy))
    }

    @Test
    fun `a jump beyond even the adaptive radius still resumes when accuracy is good`() {
        val accuracy = 5f // adaptive radius = max(15, 7.5) = 15m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy)
        val resumed = detector.onFix(45.0, 5.0 + lonOffsetMeters(30.0), 7_000L, accuracyMeters = accuracy)
        assertFalse(resumed) // not paused (never was), but the important part is it reanchored:
        // 100s after this fix is still under 2 minutes from here, proving the anchor moved to t=7_000.
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(30.0), 107_000L, accuracyMeters = accuracy))
    }

    // --- Doppler median override -------------------------------------------------------------------------

    @Test
    fun `a doppler-quiet median overrides a drift that would otherwise exceed even the accuracy-widened radius`() {
        val accuracy = 25f // adaptive radius = max(15, 37.5) = 37.5m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy, speedMps = 0.05f)
        // ~50.4m jump: exceeds the 37.5m adaptive radius, but the doppler median (still ~0.05) blocks it.
        val stillCandidate = detector.onFix(45.0, 5.0 + lonOffsetMeters(50.4), 20_000L, accuracyMeters = accuracy, speedMps = 0.05f)
        assertFalse(stillCandidate)
        // The anchor never moved: 2 minutes after the ORIGINAL anchor (not the jump) triggers the pause.
        assertTrue(detector.onFix(45.0, 5.0, 120_001L, accuracyMeters = accuracy, speedMps = 0.05f))
    }

    @Test
    fun `bed indoor scenario - noisy jumps up to 50m with near-zero doppler pause within 2 minutes without ever resuming`() {
        val accuracy = 25f // adaptive radius = 37.5m
        // offsetMeters under the adaptive radius on its own, then back the other way, then a jump that
        // EXCEEDS the 37.5m adaptive radius (only the doppler median saves it from resuming), etc.
        val fixes =
            listOf(
                Triple(0.0, 0L, 0.05f),
                Triple(23.6, 20_000L, 0.05f),
                Triple(-15.7, 40_000L, 0.05f),
                Triple(50.4, 60_000L, 0.05f),
                Triple(10.0, 80_000L, 0.05f),
                Triple(0.0, 100_000L, 0.05f),
                Triple(15.0, 120_001L, 0.05f),
            )
        var paused = false
        for ((offsetMeters, ts, speed) in fixes) {
            paused = detector.onFix(45.0, 5.0 + lonOffsetMeters(offsetMeters), ts, accuracyMeters = accuracy, speedMps = speed)
        }
        assertTrue(paused)
    }

    // --- Doppler resume streak (route B): reacts even while the median still lags --------------------------

    @Test
    fun `two consecutive fixes above the doppler resume speed re-anchor via the streak once the fixes moved`() {
        detector.onFix(45.0, 5.0, 0L, speedMps = 0.1f)
        detector.onFix(45.0, 5.0, 30_000L, speedMps = 0.1f)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(-7.0), 50_000L, speedMps = 0.1f) // 3 low samples dominate the window
        // Two consecutive strong readings, within the radius of the anchor but 16 m from the fix 11 s earlier:
        // re-anchors via the streak, not the drift.
        detector.onFix(45.0, 5.0 + lonOffsetMeters(8.0), 61_000L, speedMps = 1.5f) // streak=1: not yet
        detector.onFix(45.0, 5.0 + lonOffsetMeters(9.0), 62_000L, speedMps = 1.5f) // streak=2: re-anchors

        // Reanchored at t=62_000: 100s later is still under 2 minutes from there, whereas the ORIGINAL
        // anchor (t=0) would already be long past the threshold by t=162_000.
        val stillWaiting = detector.onFix(45.0, 5.0 + lonOffsetMeters(9.0), 162_000L, speedMps = 0.1f)
        assertFalse(stillWaiting)
    }

    // --- Ambiguous drift band (streak re-anchor / hysteresis) --------------------------------------------

    @Test
    fun `a single fix in the ambiguous band does not re-anchor, a second consecutive one does`() {
        val accuracy = 20f // radius = max(15, 30) = 30m, ambiguous band upper bound = 60m

        // Part 1: a lone fix in the band (40m) must not move the anchor.
        val single = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)
        single.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy)
        val stillCandidate = single.onFix(45.0, 5.0 + lonOffsetMeters(40.0), 7_000L, accuracyMeters = accuracy)
        assertFalse(stillCandidate)
        // Confirm the anchor never moved: a fix back at the ORIGINAL anchor position, 120_001ms after
        // the ORIGINAL anchor, still triggers the pause (if the anchor had jumped to the t=7_000 fix,
        // only ~113s would have elapsed from it and this would still be false).
        assertTrue(single.onFix(45.0, 5.0, 120_001L, accuracyMeters = accuracy))

        // Part 2: two consecutive fixes in the band (same drift, same direction) do re-anchor.
        val streak = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)
        streak.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy)
        streak.onFix(45.0, 5.0 + lonOffsetMeters(40.0), 7_000L, accuracyMeters = accuracy) // streak = 1
        val resumed = streak.onFix(45.0, 5.0 + lonOffsetMeters(40.0), 14_000L, accuracyMeters = accuracy) // streak = 2
        assertFalse(resumed) // just re-anchored, not paused
        // The anchor is now the t=14_000 fix: staying right there for 119s (under the pause threshold
        // from the NEW anchor) must not yet pause — it WOULD already be paused by now if the anchor were
        // still the original t=0 one (133_000ms elapsed there, well past 120_000ms).
        assertFalse(streak.onFix(45.0, 5.0 + lonOffsetMeters(40.0), 133_000L, accuracyMeters = accuracy))
        // And it does pause once 120_000ms have actually elapsed from the NEW anchor.
        assertTrue(streak.onFix(45.0, 5.0 + lonOffsetMeters(40.0), 134_001L, accuracyMeters = accuracy))
    }

    @Test
    fun `noisy oscillation in the ambiguous band never accumulates a resume streak and still reaches pause`() {
        // No speedMps anywhere: proves the fix holds even without the doppler safety net (chipset not
        // reporting a reliable speed). accuracy = 25f => radius = max(15, 37.5) = 37.5m, band upper = 75m.
        val accuracy = 25f
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy)
        // Alternates a jump into the ambiguous band (45m) with a return under the base radius (10m):
        // driftStreak never reaches 2 consecutive, so the anchor never moves.
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(45.0), 20_000L, accuracyMeters = accuracy))
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(10.0), 40_000L, accuracyMeters = accuracy))
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(45.0), 60_000L, accuracyMeters = accuracy))
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(10.0), 80_000L, accuracyMeters = accuracy))
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(45.0), 100_000L, accuracyMeters = accuracy))
        // 120_001ms since the still-unmoved original anchor: the pause finally triggers.
        assertTrue(detector.onFix(45.0, 5.0 + lonOffsetMeters(10.0), 120_001L, accuracyMeters = accuracy))
    }

    // --- Mission scenarios ---------------------------------------------------------------------------------

    @Test
    fun `short stop under 2 minutes never triggers a pause`() {
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = 20f, speedMps = 0.1f)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(2.4), 20_000L, accuracyMeters = 20f, speedMps = 0.1f)
        val stillWaiting = detector.onFix(45.0, 5.0, 45_000L, accuracyMeters = 20f, speedMps = 0.1f)
        assertFalse(stillWaiting)
    }

    @Test
    fun `slow real walking at 1_2 mps is never mistaken for a stop`() {
        var lon = 5.0
        var ts = 0L
        detector.onFix(45.0, lon, ts, accuracyMeters = 10f, speedMps = 1.2f)
        // 6m every 5s (~1.2 m/s) for 3 minutes straight, well past pauseAfterMillis.
        repeat(36) {
            ts += 5_000L
            lon += lonOffsetMeters(6.0)
            val paused = detector.onFix(45.0, lon, ts, accuracyMeters = 10f, speedMps = 1.2f)
            assertFalse(paused)
        }
    }

    @Test
    fun `pause state resets cleanly after resuming, ready for an independent second stop`() {
        // First stop: doppler-quiet throughout, reaches pause.
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = 15f, speedMps = 0.1f)
        assertTrue(detector.onFix(45.0, 5.0, 120_001L, accuracyMeters = 15f, speedMps = 0.1f))

        // Clear move away: strong Doppler readings over 30 s confirm the departure from the pause.
        (0 until 6).forEach {
            assertTrue(
                detector.onFix(45.0, 5.01 + 0.0005 * it, 121_000L + 5_000L * it, accuracyMeters = 8f, speedMps = 3.0f),
            )
        }
        val resumed = detector.onFix(45.0, 5.013, 151_000L, accuracyMeters = 8f, speedMps = 3.0f)
        assertFalse(resumed)
        assertEquals(151_000L, detector.anchorTimestampMillis)

        // Second stop at the NEW location: candidate-stationary state builds up fresh from its own
        // anchor (t=151_000), unaffected by the first stop's now-irrelevant anchor at t=0.
        assertFalse(detector.onFix(45.0, 5.013 + lonOffsetMeters(4.0), 152_000L, accuracyMeters = 8f, speedMps = 0.1f))
        assertEquals(151_000L, detector.anchorTimestampMillis)
        assertTrue(detector.onFix(45.0, 5.013 + lonOffsetMeters(4.0), 271_001L, accuracyMeters = 8f, speedMps = 0.1f))
    }
}
