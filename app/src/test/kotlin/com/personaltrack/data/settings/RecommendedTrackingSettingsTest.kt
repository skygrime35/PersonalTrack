package com.personaltrack.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendedTrackingSettingsTest {
    @Test
    fun `recommended values are 3 s, auto-pause on, ultra precision off`() {
        assertEquals(RecordingSettings(intervalSeconds = 3, ultraPrecision = false, autoPause = true), RecommendedTrackingSettings.settings)
    }

    @Test
    fun `the recommended interval is one of the offered choices and the repository default`() {
        assertTrue(RecommendedTrackingSettings.INTERVAL_SECONDS in SettingsRepository.INTERVAL_CHOICES)
        assertEquals(RecommendedTrackingSettings.INTERVAL_SECONDS, SettingsRepository.DEFAULT_INTERVAL_SECONDS)
        assertTrue(RecommendedTrackingSettings.AUTO_PAUSE)
        assertFalse(RecommendedTrackingSettings.ULTRA_PRECISION)
    }
}
