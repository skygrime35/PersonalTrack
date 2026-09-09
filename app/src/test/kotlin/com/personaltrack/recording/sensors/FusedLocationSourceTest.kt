package com.personaltrack.recording.sensors

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Smoke test for the permission-guard path only: no `robolectric-shadows-play-services` dependency
 * is on the test classpath (see the wiring report), so [com.google.android.gms.location.FusedLocationProviderClient]
 * calls themselves are not exercised here — only the early `false` return before any Play Services
 * API is touched.
 */
@RunWith(RobolectricTestRunner::class)
class FusedLocationSourceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `start returns false and requests nothing without fine location permission`() {
        val source = FusedLocationSource(context)
        assertFalse(source.start(1_000L, 0L, waitForAccurateLocation = false) {})
        source.stop()
    }
}
