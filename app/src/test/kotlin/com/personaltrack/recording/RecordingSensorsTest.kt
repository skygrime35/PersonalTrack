package com.personaltrack.recording

import android.Manifest
import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.SystemClock
import androidx.core.content.getSystemService
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSensor
import com.personaltrack.data.settings.LocationSource as LocationSourceSetting

/**
 * Covers the parts of [RecordingSensors] that decide what [RecordingService] is allowed to believe:
 * the honest-absence contract of every reader (a missing feed reports null, never a plausible
 * default) and the source-switch lifecycle. The fused branch cannot be exercised end to end — no
 * `robolectric-shadows-play-services` is on the test classpath, same limitation
 * [com.personaltrack.recording.sensors.FusedLocationSourceTest] documents — so the switch is asserted
 * from the raw-GPS side, where deregistration is observable.
 */
@RunWith(RobolectricTestRunner::class)
class RecordingSensorsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `imuStill is null while no accelerometer feed is running`() {
        val sensors = RecordingSensors(context)
        assertNull(sensors.imuStill)

        // No accelerometer on this virtual device: startAmbient cannot register one, so the reader must
        // keep reporting "unknown" rather than the detector's initial `false` (which AutoPauseDetector
        // would read as a real "the device is moving" verdict).
        sensors.startAmbient()
        assertNull(sensors.imuStill)
        sensors.stopAll()
    }

    @Test
    fun `imuStill reports the detector once an accelerometer feed is running`() {
        val sensorManager: SensorManager = context.getSystemService()!!
        shadowOf(sensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))

        val sensors = RecordingSensors(context)
        sensors.startAmbient()
        // No sample fed yet, so the detector's own answer is a definite "not still" — distinct from the
        // null of the previous test, which is the whole point of the tri-state.
        assertEquals(false, sensors.imuStill)

        sensors.stopAmbient()
        assertNull(sensors.imuStill)
        sensors.stopAll()
    }

    @Test
    fun `pressureHpa stays null while the barometer is off, and while the device has none`() {
        val sensors = RecordingSensors(context)
        assertNull(sensors.pressureHpa)

        // No barometer here: enabling it must not flip the reader into trusting PressureSensor's own
        // (never-written) last sample.
        sensors.setBarometerEnabled(true)
        assertNull(sensors.pressureHpa)

        sensors.setBarometerEnabled(false)
        assertNull(sensors.pressureHpa)
        sensors.stopAll()
    }

    @Test
    fun `freshGnssQuality is null before any status update arrives`() {
        val sensors = RecordingSensors(context)
        sensors.startAmbient()
        assertNull(sensors.freshGnssQuality(SystemClock.elapsedRealtime()))
        sensors.stopAll()
    }

    @Test
    fun `startLocation refuses without fine location and requests raw gps once granted`() {
        val sensors = RecordingSensors(context)
        assertFalse(sensors.startLocation(LocationSourceSetting.RAW_GPS, 1_000L, 0L, false) {})

        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val locationManager: LocationManager = context.getSystemService()!!
        shadowOf(locationManager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        assertTrue(sensors.startLocation(LocationSourceSetting.RAW_GPS, 1_000L, 0L, false) {})
        assertTrue(shadowOf(locationManager).getLocationUpdateListeners(LocationManager.GPS_PROVIDER).isNotEmpty())

        sensors.stopLocation()
        assertTrue(shadowOf(locationManager).getLocationUpdateListeners(LocationManager.GPS_PROVIDER).isEmpty())
    }

    @Test
    fun `switching the source kind deregisters the previous source`() {
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val locationManager: LocationManager = context.getSystemService()!!
        shadowOf(locationManager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        val sensors = RecordingSensors(context)
        assertTrue(sensors.startLocation(LocationSourceSetting.RAW_GPS, 1_000L, 0L, false) {})
        assertTrue(shadowOf(locationManager).getLocationUpdateListeners(LocationManager.GPS_PROVIDER).isNotEmpty())

        // Whether the fused request itself succeeds is untestable here (see the class doc); what must
        // hold either way is that the raw listener is gone, so a source switch never leaves two feeds
        // delivering into the same pipeline.
        sensors.startLocation(LocationSourceSetting.FUSED, 1_000L, 0L, false) {}
        assertTrue(shadowOf(locationManager).getLocationUpdateListeners(LocationManager.GPS_PROVIDER).isEmpty())
        sensors.stopAll()
    }
}
