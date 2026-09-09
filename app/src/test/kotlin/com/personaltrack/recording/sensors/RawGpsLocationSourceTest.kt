package com.personaltrack.recording.sensors

import android.Manifest
import android.app.Application
import android.location.LocationManager
import androidx.core.content.getSystemService
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Smoke test: [RawGpsLocationSource.start]/[RawGpsLocationSource.stop] must not crash, and must
 *  correctly refuse to start without the fine-location permission. */
@RunWith(RobolectricTestRunner::class)
class RawGpsLocationSourceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `start returns false and requests nothing without fine location permission`() {
        val source = RawGpsLocationSource(context)
        assertFalse(source.start(1_000L, 0L, waitForAccurateLocation = false) {})
        source.stop()
    }

    @Test
    fun `start returns true and stop deregisters once granted and the provider is enabled`() {
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val locationManager: LocationManager = context.getSystemService()!!
        shadowOf(locationManager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        val source = RawGpsLocationSource(context)
        assertTrue(source.start(1_000L, 0L, waitForAccurateLocation = false) {})
        assertTrue(shadowOf(locationManager).getLocationUpdateListeners(LocationManager.GPS_PROVIDER).isNotEmpty())

        source.stop()
        assertTrue(shadowOf(locationManager).getLocationUpdateListeners(LocationManager.GPS_PROVIDER).isEmpty())
    }
}
