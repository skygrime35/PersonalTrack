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

/** Smoke test: [PressureSensor.start]/[PressureSensor.stop] must not crash, and [PressureSensor.isAvailable]
 *  must correctly reflect whether a barometer is present. */
@RunWith(RobolectricTestRunner::class)
class PressureSensorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `isAvailable is false and start is a no-op when the device has no barometer`() {
        val sensor = PressureSensor(context)
        assertFalse(sensor.isAvailable)
        assertFalse(sensor.start())
        sensor.stop()
    }

    @Test
    fun `start registers a listener and stop deregisters it once a barometer is present`() {
        val sensorManager: SensorManager = context.getSystemService()!!
        shadowOf(sensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_PRESSURE))

        val sensor = PressureSensor(context)
        assertTrue(sensor.isAvailable)
        assertTrue(sensor.start())
        assertTrue(shadowOf(sensorManager).hasListener(sensor))

        sensor.stop()
        assertFalse(shadowOf(sensorManager).hasListener(sensor))
    }
}
