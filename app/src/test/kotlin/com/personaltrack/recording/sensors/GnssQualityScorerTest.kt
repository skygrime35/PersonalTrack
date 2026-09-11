package com.personaltrack.recording.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssQualityScorerTest {
    @Test
    fun `mean Cn0 averages only satellites used in fix`() {
        // Used: 40, 30 dB-Hz (mean 35); unused: 5 dB-Hz must not pull the average down.
        val quality =
            GnssQualityScorer.score(
                usedInFix = booleanArrayOf(true, true, false),
                cn0DbHz = floatArrayOf(40f, 30f, 5f),
                satellitesVisible = 3,
                atElapsedRealtimeMillis = 1_000L,
            )
        assertEquals(2, quality.satellitesUsed)
        assertEquals(3, quality.satellitesVisible)
        assertEquals(35f, requireNotNull(quality.meanCn0DbHz), 0.001f)
    }

    @Test
    fun `no satellite used in fix yields a null mean, not a fabricated zero`() {
        // A fabricated zero reads downstream as "0 dB-Hz of signal" and fails the C/N0 gate on top of
        // the satellite-count gate, turning one out-of-phase status update into two charges against a
        // fix the platform had just computed from a real solution.
        val quality =
            GnssQualityScorer.score(
                usedInFix = booleanArrayOf(false, false),
                cn0DbHz = floatArrayOf(20f, 15f),
                satellitesVisible = 2,
                atElapsedRealtimeMillis = 0L,
            )
        assertEquals(0, quality.satellitesUsed)
        assertNull(quality.meanCn0DbHz)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `mismatched array sizes are rejected`() {
        GnssQualityScorer.score(
            usedInFix = booleanArrayOf(true),
            cn0DbHz = floatArrayOf(10f, 20f),
            satellitesVisible = 2,
            atElapsedRealtimeMillis = 0L,
        )
    }

    @Test
    fun `isStale is false right at the snapshot time and just under the threshold`() {
        val quality = GnssQualityScorer.score(booleanArrayOf(true), floatArrayOf(30f), 1, atElapsedRealtimeMillis = 10_000L)
        assertFalse(quality.isStale(10_000L))
        assertFalse(quality.isStale(10_000L + GnssQualityScorer.STALE_AFTER_MILLIS))
    }

    @Test
    fun `isStale is true once past the threshold`() {
        val quality = GnssQualityScorer.score(booleanArrayOf(true), floatArrayOf(30f), 1, atElapsedRealtimeMillis = 10_000L)
        assertTrue(quality.isStale(10_000L + GnssQualityScorer.STALE_AFTER_MILLIS + 1))
    }
}
