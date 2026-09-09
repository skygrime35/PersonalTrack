package com.personaltrack.recording.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.core.content.getSystemService

/**
 * Android wrapper around `TYPE_PRESSURE`, sampled every 5 s (`samplingPeriodUs`) with a matching 5 s
 * `maxReportLatencyUs` for batching. Not every device carries a barometer — [isAvailable] reflects
 * that, and [start] is a no-op returning `false` when absent. No runtime permission is needed. Safe
 * to [start]/[stop] repeatedly.
 */
class PressureSensor(
    context: Context,
    private val onReading: (hPa: Float, elapsedMillis: Long) -> Unit = { _, _ -> },
) : SensorEventListener {
    private val sensorManager: SensorManager = context.getSystemService()!!
    private val pressureSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private var registered = false

    val isAvailable: Boolean get() = pressureSensor != null

    var latestHpa: Float? = null
        private set

    fun start(): Boolean {
        val sensor = pressureSensor ?: return false
        if (registered) return true
        registered =
            sensorManager.registerListener(this, sensor, SAMPLING_PERIOD_US, MAX_REPORT_LATENCY_US)
        return registered
    }

    fun stop() {
        if (!registered) return
        sensorManager.unregisterListener(this)
        registered = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        val hPa = event.values[0]
        latestHpa = hPa
        onReading(hPa, event.timestamp / NANOS_PER_MILLI)
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int,
    ) = Unit

    companion object {
        private const val SAMPLING_PERIOD_US = 5_000_000
        private const val MAX_REPORT_LATENCY_US = 5_000_000
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
