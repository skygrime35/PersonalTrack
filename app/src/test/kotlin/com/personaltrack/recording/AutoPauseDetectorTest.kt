package com.personaltrack.recording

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
    fun `resumes immediately once drift exceeds the threshold`() {
        detector.onFix(45.0, 5.0, 0L)
        assertTrue(detector.onFix(45.0, 5.0, 130_000L))
        assertFalse(detector.onFix(45.0, 5.01, 131_000L))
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
    fun `two consecutive fixes above the doppler resume speed resume via the streak alone`() {
        detector.onFix(45.0, 5.0, 0L, speedMps = 0.1f)
        detector.onFix(45.0, 5.0, 30_000L, speedMps = 0.1f)
        detector.onFix(45.0, 5.0, 60_000L, speedMps = 0.1f) // 3 low samples now dominate the 5-slot window
        // Two consecutive strong readings, only a hair of actual drift: resumes via the streak, not drift.
        detector.onFix(45.0, 5.0 + lonOffsetMeters(1.0), 61_000L, speedMps = 1.5f) // streak=1: not yet
        detector.onFix(45.0, 5.0 + lonOffsetMeters(2.0), 62_000L, speedMps = 1.5f) // streak=2: resumes

        // Reanchored at t=62_000: 100s later is still under 2 minutes from there, whereas the ORIGINAL
        // anchor (t=0) would already be long past the threshold by t=162_000.
        val stillWaiting = detector.onFix(45.0, 5.0 + lonOffsetMeters(2.0), 162_000L, speedMps = 0.1f)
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

    // --- Accelerometer stillness (imuStill) ---------------------------------------------------------------

    @Test
    fun `imuStill true stops two consecutive ambiguous-band fixes from re-anchoring`() {
        // Exactly the fixture of `a single fix in the ambiguous band does not re-anchor, a second
        // consecutive one does` (part 2), with the accelerometer saying motionless throughout: the
        // drift streak that re-anchored there must never build here.
        val accuracy = 20f // radius = max(15, 30) = 30m, ambiguous band upper bound = 60m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy, imuStill = true)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(40.0), 7_000L, accuracyMeters = accuracy, imuStill = true)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(40.0), 14_000L, accuracyMeters = accuracy, imuStill = true)
        // The GPS-only run re-anchored at t=14_000 and would still be waiting here; the anchor never
        // moved off t=0, so the pause threshold is reached on schedule instead.
        assertTrue(detector.onFix(45.0, 5.0 + lonOffsetMeters(40.0), 120_001L, accuracyMeters = accuracy, imuStill = true))
    }

    @Test
    fun `imuStill true never blocks a resume on unambiguous movement`() {
        // The guard against a stuck pause: while paused nothing is stored at all, so a false stillness
        // reading (a smoothly cruising vehicle is where StillnessDetector's unvalidated variance
        // threshold is most likely to misfire) must never hold the pause through real travel.
        val accuracy = 20f // band upper bound = 60m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy, imuStill = true)
        assertTrue(detector.onFix(45.0, 5.0, 120_001L, accuracyMeters = accuracy, imuStill = true))
        // 200m from the anchor: far past the band, movement no accelerometer verdict may override.
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(200.0), 127_000L, accuracyMeters = accuracy, imuStill = true))
    }

    @Test
    fun `imuStill true never vetoes the doppler resume streak`() {
        // Same fixture as `two consecutive fixes above the doppler resume speed resume via the streak
        // alone`, with the accelerometer claiming motionless throughout. It vetoed this streak until
        // 0.19.2, and that veto is what cost a slow walk its trace: a carrier-frequency shift
        // sustained over two fixes is *positive* evidence of motion from a different physical
        // mechanism than position noise, and it outranks a sensor that can only ever report an
        // absence of motion.
        detector.onFix(45.0, 5.0, 0L, speedMps = 0.1f, imuStill = true)
        detector.onFix(45.0, 5.0, 30_000L, speedMps = 0.1f, imuStill = true)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(1.0), 61_000L, speedMps = 1.5f, imuStill = true) // streak = 1
        detector.onFix(45.0, 5.0 + lonOffsetMeters(2.0), 62_000L, speedMps = 1.5f, imuStill = true) // streak = 2
        // Re-anchored at t=62_000: 100 s later is still short of the pause threshold from there,
        // where the original anchor (t=0) would be long past it.
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(2.0), 162_000L, speedMps = 0.1f, imuStill = true))
    }

    @Test
    fun `a slow walk at 1_2 mps leaves the candidate-stationary state within two fixes despite imuStill`() {
        // The reported field case, exactly: ultra precision (1 Hz fixes), 20 m accuracy (drift radius
        // 30 m, ambiguous band upper bound 60 m), phone held steady so the accelerometer reads
        // motionless. Crossing the band on drift alone would take 50 s at this pace, and the caller
        // stores nothing for the whole candidate-stationary window — so the Doppler streak is what
        // has to end it, within two fixes.
        val accuracy = 20f
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy, speedMps = 0.05f)
        repeat(20) { second ->
            detector.onFix(45.0, 5.0, (second + 1) * 1_000L, accuracyMeters = accuracy, speedMps = 0.05f, imuStill = true)
        }
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, 5.0, accuracyMeters = accuracy, speedMps = 0.05f))

        // Walking away at 1.2 m/s: 1.2 m per fix, nowhere near the radius, and the Doppler median is
        // still full of the stop's near-zero samples, so both drift paths stay vetoed.
        val walkedLon = 5.0 + lonOffsetMeters(2.4)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(1.2), 21_000L, accuracyMeters = accuracy, speedMps = 1.2f, imuStill = true)
        detector.onFix(45.0, walkedLon, 22_000L, accuracyMeters = accuracy, speedMps = 1.2f, imuStill = true)
        // The resume is confirmed, so this fix is no longer droppable jitter even with no speed to show.
        assertFalse(detector.isWithinStationaryEscapeHatch(45.0, walkedLon, accuracyMeters = accuracy, speedMps = null))
        // And the anchor really moved to t=22_000: 119 s later is short of the pause threshold, which
        // it would not be from either the original anchor (t=0) or the first walking fix (t=21_000).
        assertFalse(detector.onFix(45.0, walkedLon, 141_000L, accuracyMeters = accuracy, speedMps = 0.05f, imuStill = true))
    }

    @Test
    fun `a false auto-pause resumes on doppler evidence while imuStill still reads motionless`() {
        // Worse than the candidate-stationary case: while paused the caller stores nothing at all, so
        // a stillness reading with a veto over the Doppler streak would leave the trip unrecorded for
        // as long as the accelerometer keeps getting it wrong. Two moving fixes end it.
        val accuracy = 20f
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy, speedMps = 0.05f, imuStill = true)
        assertTrue(detector.onFix(45.0, 5.0, 120_001L, accuracyMeters = accuracy, speedMps = 0.05f, imuStill = true))
        val walkedLon = 5.0 + lonOffsetMeters(2.4)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(1.2), 121_000L, accuracyMeters = accuracy, speedMps = 1.2f, imuStill = true)
        assertFalse(detector.onFix(45.0, walkedLon, 122_000L, accuracyMeters = accuracy, speedMps = 1.2f, imuStill = true))
    }

    @Test
    fun `imuStill true lets a jittery stop reach the pause that gps noise alone keeps resetting`() {
        // No speedMps anywhere: the Doppler safety net is unavailable (chipset not reporting), so GPS
        // position is the only signal and its noise repeatedly lands in the ambiguous band. This is the
        // case the accelerometer is there for.
        val accuracy = 25f // radius = max(15, 37.5) = 37.5m, band upper bound = 75m
        val jitter = listOf(0.0 to 0L, 45.0 to 20_000L, 50.0 to 40_000L, 45.0 to 60_000L, 50.0 to 80_000L, 45.0 to 100_000L)

        val gpsOnly = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)
        for ((offset, ts) in jitter) gpsOnly.onFix(45.0, 5.0 + lonOffsetMeters(offset), ts, accuracyMeters = accuracy)
        // Two consecutive in-band fixes (t=20_000, t=40_000) re-anchored: the timer restarted there.
        assertFalse(gpsOnly.onFix(45.0, 5.0 + lonOffsetMeters(50.0), 120_001L, accuracyMeters = accuracy))

        val withImu = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)
        for ((offset, ts) in jitter) {
            withImu.onFix(45.0, 5.0 + lonOffsetMeters(offset), ts, accuracyMeters = accuracy, imuStill = true)
        }
        assertTrue(withImu.onFix(45.0, 5.0 + lonOffsetMeters(50.0), 120_001L, accuracyMeters = accuracy, imuStill = true))
    }

    @Test
    fun `imuStill false is inert - the gps-only resume paths behave exactly as without the signal`() {
        // A phone vibrating on a dashboard at a red light reports "moving": that must change nothing,
        // in either direction. Here the GPS evidence alone is enough, and it still resumes.
        detector.onFix(45.0, 5.0, 0L, speedMps = 0.1f, imuStill = false)
        detector.onFix(45.0, 5.0, 30_000L, speedMps = 0.1f, imuStill = false)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(1.0), 61_000L, speedMps = 1.5f, imuStill = false)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(2.0), 62_000L, speedMps = 1.5f, imuStill = false)
        // Re-anchored at t=62_000 by the Doppler streak, exactly as the imuStill-less test asserts.
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(2.0), 162_000L, speedMps = 0.1f, imuStill = false))
    }

    @Test
    fun `an imuStill false reading never resumes a pause by itself`() {
        // Doppler-quiet, drift under the radius: nothing but the accelerometer claims movement, and it
        // has no vote. The pause must still trigger on schedule.
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = 15f, speedMps = 0.1f, imuStill = false)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(3.0), 60_000L, accuracyMeters = 15f, speedMps = 0.1f, imuStill = false)
        assertTrue(detector.onFix(45.0, 5.0, 120_001L, accuracyMeters = 15f, speedMps = 0.1f, imuStill = false))
    }

    // --- Escape hatch (advisory, non-mutating) -----------------------------------------------------------

    @Test
    fun `escape hatch is false before any fix`() {
        assertFalse(detector.isWithinStationaryEscapeHatch(45.0, 5.0, accuracyMeters = null, speedMps = null))
    }

    @Test
    fun `escape hatch is true for a small jump while candidate-stationary`() {
        detector.onFix(45.0, 5.0, 0L)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(4.0), 5_000L)
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, 5.0 + lonOffsetMeters(4.0), accuracyMeters = null, speedMps = null))
    }

    @Test
    fun `escape hatch scales with accuracy like the drift radius`() {
        val accuracy = 20f // radius = max(15, 30) = 30m, escape hatch = 2 * 30 = 60m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(15.7), 5_000L, accuracyMeters = accuracy) // stays candidate
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, 5.0 + lonOffsetMeters(15.7), accuracyMeters = accuracy, speedMps = null))
        // 39m is inside the ambiguous band (30m < 39m < 60m): a single fix there does not confirm a
        // resume (see the class doc), so the escape hatch must still cover it — this is the hysteresis
        // that C introduces, not a leftover from the old flat-radius behaviour.
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, 5.0 + lonOffsetMeters(39.0), accuracyMeters = accuracy, speedMps = null))
    }

    @Test
    fun `escape hatch does not apply at all to a fix reporting real doppler speed`() {
        val accuracy = 20f // radius = max(15, 30) = 30m, escape hatch = 2 * 30 = 60m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy, speedMps = 0.05f)
        // 1.2 m of drift at a walking pace: still candidate-stationary (one high-speed fix is not yet
        // a streak) and deep inside the hatch radius, so it was dropped from storage before 0.19.2.
        detector.onFix(45.0, 5.0 + lonOffsetMeters(1.2), 1_000L, accuracyMeters = accuracy, speedMps = 1.2f, imuStill = true)
        val walkedLon = 5.0 + lonOffsetMeters(1.2)
        // A fix whose own Doppler reading exceeds the resume speed is a moving fix, and no moving fix
        // is "obvious stationary jitter": the hatch stands down rather than being resized.
        assertFalse(detector.isWithinStationaryEscapeHatch(45.0, walkedLon, accuracyMeters = accuracy, speedMps = 1.2f))
        // The same position with no speed reading to go on: unchanged, the hatch still covers it.
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, walkedLon, accuracyMeters = accuracy, speedMps = null))
        // And a speed under the resume threshold is no evidence of movement either.
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, walkedLon, accuracyMeters = accuracy, speedMps = 0.4f))
    }

    @Test
    fun `escape hatch is false once the fix actually resumed movement`() {
        detector.onFix(45.0, 5.0, 0L)
        detector.onFix(45.0, 5.01, 7_000L) // big jump, no accuracy/speed to hold it back: resumes
        assertFalse(detector.isWithinStationaryEscapeHatch(45.0, 5.01, accuracyMeters = null, speedMps = null))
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

        // Clear move away: the doppler median still carries the stop's near-zero history, so this uses
        // two consecutive strong readings (route B) rather than relying on drift alone.
        detector.onFix(45.0, 5.01, 121_000L, accuracyMeters = 8f, speedMps = 3.0f)
        val resumed = detector.onFix(45.0, 5.011, 122_000L, accuracyMeters = 8f, speedMps = 3.0f)
        assertFalse(resumed)
        assertFalse(detector.isWithinStationaryEscapeHatch(45.0, 5.011, accuracyMeters = 8f, speedMps = null))

        // Second stop at the NEW location: candidate-stationary state builds up fresh from its own
        // anchor (t=122_000), unaffected by the first stop's now-irrelevant anchor at t=0.
        detector.onFix(45.0, 5.011 + lonOffsetMeters(4.0), 123_000L, accuracyMeters = 8f, speedMps = 0.1f)
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, 5.011 + lonOffsetMeters(4.0), accuracyMeters = 8f, speedMps = 0.1f))
        assertTrue(detector.onFix(45.0, 5.011 + lonOffsetMeters(4.0), 242_001L, accuracyMeters = 8f, speedMps = 0.1f))
    }
}
