package com.personaltrack.recording.sensors

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Smoke test: [GnssQualityMonitor.start]/[GnssQualityMonitor.stop] must not crash, and must
 *  correctly refuse to start without the fine-location permission. */
@RunWith(RobolectricTestRunner::class)
class GnssQualityMonitorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `start returns false and latest stays null without fine location permission`() {
        val monitor = GnssQualityMonitor(context)
        assertFalse(monitor.start())
        assertNull(monitor.latest)
        monitor.stop()
    }

    @Test
    fun `start registers a callback and stop unregisters it once permission is granted`() {
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val monitor = GnssQualityMonitor(context)
        assertTrue(monitor.start())
        monitor.stop()
    }
}
