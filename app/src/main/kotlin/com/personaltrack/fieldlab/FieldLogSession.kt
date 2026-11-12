package com.personaltrack.fieldlab

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.recording.FixPipeline
import com.personaltrack.recording.RecordingProbe
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The field log of one recording service lifetime (preprod only, see [RecordingProbe.create]): every record of
 * [FieldLogRecords] into the adopted trip's file ([FieldLogFiles.forTrip]) through a [FieldLogWriter]. Records logged
 * before a trip is adopted wait in memory; a service that never adopts one writes them to [FieldLogFiles.serviceLog].
 *
 * Every call runs on the service's main thread (location callback, lifecycleScope), so the writer needs no lock, and
 * every call is guarded: a logging failure is logged to logcat and never reaches the recording.
 */
internal class FieldLogSession(
    private val service: LifecycleService,
    private val lab: FieldLab,
    private val settings: SettingsRepository,
) : RecordingProbe {
    private val pending = ArrayList<String>()
    private var writer: FieldLogWriter? = null
    private val fates = FixFateTracker()
    private var providersReceiver: BroadcastReceiver? = null

    private fun now() = System.currentTimeMillis()

    private fun log(
        line: String,
        essential: Boolean = true,
    ) {
        val w = writer
        if (w == null) pending += line else w.append(line, essential)
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "field log failure", e)
        }
    }

    override fun onServiceCreated() = guarded { log(FieldLogRecords.service(now(), "create")) }

    override fun onStartCommand(sticky: Boolean) = guarded { log(FieldLogRecords.service(now(), "start", sticky)) }

    override fun onTripAdopted(tripId: Long) =
        guarded {
            if (writer != null) return@guarded
            val file = lab.files.forTrip(tripId)
            lab.files.prune(keep = file)
            writer = FieldLogWriter(file).also { lab.activeLog = it }
            log(FieldLogRecords.session(now(), tripId, lab.build))
            pending.forEach { log(it) }
            pending.clear()
            observe()
        }

    private fun observe() {
        service.lifecycleScope.launch {
            var first = true
            settings.recordingSettings.collect { current ->
                val source =
                    when {
                        first -> "start"
                        lab.random.consumeRandomMarker(current) -> "random"
                        else -> "user"
                    }
                first = false
                guarded { log(FieldLogRecords.settings(now(), source, current)) }
            }
        }
        service.lifecycleScope.launch {
            while (isActive) {
                guarded { logBattery() }
                delay(BATTERY_EVERY_MILLIS)
            }
        }
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) = guarded { log(FieldLogRecords.location(now(), "providers", locationEnabled())) }
            }
        ContextCompat.registerReceiver(
            service,
            receiver,
            IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        providersReceiver = receiver
        log(FieldLogRecords.location(now(), "providers", locationEnabled()))
    }

    override fun onFix(
        location: Location,
        outcome: FixPipeline.Outcome,
        intervalMillis: Long,
    ) = guarded {
        val fix = location.toFieldFix()
        val result = fates.classify(fix.time, fix.accuracy, outcome)
        val w = now()
        log(FieldLogRecords.fix(w, fix, intervalMillis, result), essential = false)
        if (result.paused) {
            log(FieldLogRecords.pause(w, result.pauseAnchorTs))
            writer?.flush()
        }
        if (result.resumed) log(FieldLogRecords.resume(w, result.released))
        lab.random.tick()
    }

    override fun onPurge(
        afterTs: Long,
        count: Int,
    ) = guarded { log(FieldLogRecords.purge(now(), afterTs, count)) }

    override fun onLocationAvailability(available: Boolean) = guarded { log(FieldLogRecords.location(now(), "availability", available)) }

    override fun onPermissionLost() =
        guarded {
            log(FieldLogRecords.service(now(), "permission_lost"))
            writer?.flush()
        }

    override fun onDestroy() =
        guarded {
            log(FieldLogRecords.service(now(), "destroy"))
            providersReceiver?.let { service.unregisterReceiver(it) }
            providersReceiver = null
            val w = writer ?: FieldLogWriter(lab.files.serviceLog).also { orphan -> pending.forEach { orphan.append(it) } }
            pending.clear()
            if (lab.activeLog === w) lab.activeLog = null
            w.close()
            writer = null
        }

    private fun logBattery() {
        val battery = service.getSystemService<BatteryManager>() ?: return
        val power = service.getSystemService<PowerManager>()
        log(
            FieldLogRecords.battery(
                now(),
                battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                battery.isCharging,
                power?.isPowerSaveMode == true,
            ),
        )
    }

    private fun locationEnabled(): Boolean = service.getSystemService<LocationManager>()?.isLocationEnabled == true

    private fun Location.toFieldFix() =
        FieldFix(
            time = time,
            elapsedRealtimeNanos = elapsedRealtimeNanos,
            lat = latitude,
            lon = longitude,
            altitude = if (hasAltitude()) altitude else null,
            accuracy = if (hasAccuracy()) accuracy else null,
            verticalAccuracy = if (hasVerticalAccuracy()) verticalAccuracyMeters else null,
            speed = if (hasSpeed()) speed else null,
            speedAccuracy = if (hasSpeedAccuracy()) speedAccuracyMetersPerSecond else null,
            bearing = if (hasBearing()) bearing else null,
            bearingAccuracy = if (hasBearingAccuracy()) bearingAccuracyDegrees else null,
            provider = provider,
            isMock =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    isMock
                } else {
                    @Suppress("DEPRECATION")
                    isFromMockProvider
                },
        )

    private companion object {
        const val TAG = "FieldLog"
        const val BATTERY_EVERY_MILLIS = 5L * 60_000
    }
}
