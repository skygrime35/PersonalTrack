package com.personaltrack.recording.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.core.content.getSystemService
import kotlin.math.sqrt

/**
 * Android feed for [StillnessDetector]: registers `TYPE_ACCELEROMETER` at `SENSOR_DELAY_UI`
 * (~16 Hz) with a 1 s `maxReportLatencyUs` so the hardware FIFO batches samples instead of waking
 * the AP on every one (see `research-sensor-fusion.md` §7 on batching). No runtime permission is
 * needed for the accelerometer, and this rate is far under the 200 Hz threshold where
 * `HIGH_SAMPLING_RATE_SENSORS` would apply. Safe to [start]/[stop] repeatedly.
 */
class StillnessSensor(
    context: Context,
    private val detector: StillnessDetector = StillnessDetector(),
) : SensorEventListener {
    private val sensorManager: SensorManager = context.getSystemService()!!
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var registered = false

    val isStill: Boolean get() = detector.isStill

    fun start(): Boolean {
        val sensor = accelerometer ?: return false
        if (registered) return true
        registered =
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI, MAX_REPORT_LATENCY_US)
        return registered
    }

    fun stop() {
        if (!registered) return
        sensorManager.unregisterListener(this)
        registered = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = Triple(event.values[0], event.values[1], event.values[2])
        val magnitude = sqrt(x * x + y * y + z * z)
        detector.onSample(magnitude, event.timestamp / NANOS_PER_MILLI)
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int,
    ) = Unit

    companion object {
        private const val MAX_REPORT_LATENCY_US = 1_000_000
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
