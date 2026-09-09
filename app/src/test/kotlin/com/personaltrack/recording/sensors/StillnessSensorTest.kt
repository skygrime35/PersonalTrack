package com.personaltrack.recording.sensors

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.core.content.getSystemService
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSensor

/** Smoke test: [StillnessSensor.start]/[StillnessSensor.stop] must not crash, and must correctly
 *  report unavailability when no accelerometer is present. */
@RunWith(RobolectricTestRunner::class)
class StillnessSensorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `start returns false when the device has no accelerometer`() {
        val sensor = StillnessSensor(context)
        assertFalse(sensor.start())
        assertFalse(sensor.isStill)
        sensor.stop()
    }

    @Test
    fun `start registers a listener and stop deregisters it once an accelerometer is present`() {
        val sensorManager: SensorManager = context.getSystemService()!!
        shadowOf(sensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))

        val sensor = StillnessSensor(context)
        assertTrue(sensor.start())
        assertTrue(shadowOf(sensorManager).hasListener(sensor))

        sensor.stop()
        assertFalse(shadowOf(sensorManager).hasListener(sensor))
    }
}
