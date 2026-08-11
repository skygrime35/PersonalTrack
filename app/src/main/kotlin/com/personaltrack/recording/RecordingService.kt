package com.personaltrack.recording

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.location.Location
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.personaltrack.MainActivity
import com.personaltrack.PersonalTrackApp
import com.personaltrack.R
import com.personaltrack.data.db.TrackPointEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Foreground `location`-type service: the actual GPS work. Owns no source of truth for the trip
 * row (that is [RecordingControllerImpl]'s job) — it only appends points to whatever trip is
 * RECORDING when it starts, and publishes live progress into [RecordingState]. START_STICKY so a
 * low-memory kill mid-session resumes automatically; if it comes back up and finds no RECORDING
 * trip (already finalized, e.g. by [RecordingControllerImpl]'s orphan recovery on app cold start)
 * it simply stops itself rather than guessing.
 */
class RecordingService : LifecycleService() {
    private lateinit var app: PersonalTrackApp
    private lateinit var fusedClient: FusedLocationProviderClient
    private lateinit var notificationManager: NotificationManager
    private lateinit var powerManager: PowerManager

    private val processor = TrackPointProcessor()
    private val autoPause = AutoPauseDetector()
    private val displayPositionGate = DisplayPositionGate()
    private var autoPauseEnabled = true
    private var userIntervalMillis = SettingsRepositoryDefaults.DEFAULT_INTERVAL_MILLIS
    private var ultraPrecisionEnabled = false
    private var wakeLock: PowerManager.WakeLock? = null

    /** The interval actually requested from the fused provider: forced to [ULTRA_INTERVAL_MILLIS]
     *  while ultra-precision is on, ignoring the user's interval setting until it turns back off. */
    private val effectiveIntervalMillis: Long
        get() = if (ultraPrecisionEnabled) ULTRA_INTERVAL_MILLIS else userIntervalMillis

    private var tripId: Long = -1L
    private var startedAtTs: Long = 0L
    private var locationCallback: LocationCallback? = null
    private var lastNotificationUpdateTs = 0L
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        app = application as PersonalTrackApp
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        notificationManager = getSystemService()!!
        powerManager = getSystemService()!!
        createNotificationChannel()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        super.onStartCommand(intent, flags, startId)
        lifecycleScope.launch { beginRecording() }
        return START_STICKY
    }

    private suspend fun beginRecording() {
        val trip = app.container.tripDao.getActiveTrip()
        if (trip == null || !PermissionsState.from(this).fineLocationGranted) {
            stopSelf()
            return
        }
        tripId = trip.id
        startedAtTs = trip.startTs
        processor.seed(app.container.tripDao.getPoints(trip.id))

        val notification = buildOngoingNotification(elapsedMillis = 0L, distanceMeters = trip.distanceMeters, paused = false)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
        )
        RecordingState.snapshot.value =
            RecordingSnapshot(
                status = RecordingStatus.RECORDING,
                tripId = trip.id,
                startedAtTs = trip.startTs,
                distanceMeters = trip.distanceMeters,
            )

        observeSettings()
        // Only the true cold-start request waits for an accurate fix: worth the latency once, but not
        // on every restart triggered by an interval-setting change mid-recording.
        startLocationUpdates(waitForAccurateLocation = true)
    }

    private fun observeSettings() {
        lifecycleScope.launch {
            app.container.settings.intervalSeconds.collect { seconds ->
                userIntervalMillis = seconds * 1000L
                // No-op while ultra-precision overrides the interval: applyUltraPrecision() will pick
                // up userIntervalMillis itself once ultra turns back off.
                if (locationCallback != null && !ultraPrecisionEnabled) startLocationUpdates()
            }
        }
        lifecycleScope.launch {
            app.container.settings.autoPauseEnabled.collect { enabled -> autoPauseEnabled = enabled }
        }
        lifecycleScope.launch {
            app.container.settings.ultraPrecisionEnabled.collect { enabled -> applyUltraPrecision(enabled) }
        }
    }

    /** Ultra-precision transition: swap the processor's threshold set, hold/release the wake lock that
     *  keeps the CPU from sleeping between fixes, and re-request location updates at the new interval.
     *  None of this touches [processor]'s [lastPoint]/segment state — only which thresholds it applies. */
    private fun applyUltraPrecision(enabled: Boolean) {
        if (enabled == ultraPrecisionEnabled) return
        ultraPrecisionEnabled = enabled
        processor.precisionMode = if (enabled) TrackPointProcessor.PrecisionMode.ULTRA else TrackPointProcessor.PrecisionMode.STANDARD
        updateWakeLock()
        if (locationCallback != null) startLocationUpdates()
    }

    private fun updateWakeLock() {
        if (ultraPrecisionEnabled) {
            if (wakeLock?.isHeld != true) {
                @Suppress("WakelockTimeout") // held for the ultra-precision session's lifetime, released explicitly below/onDestroy.
                wakeLock =
                    powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply { acquire() }
            }
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates(waitForAccurateLocation: Boolean = false) {
        locationCallback?.let { fusedClient.removeLocationUpdates(it) }
        if (!PermissionsState.from(this).fineLocationGranted) {
            handlePermissionRevoked()
            return
        }
        val request =
            LocationRequest.Builder(effectiveIntervalMillis)
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                // Ultra-precision also drops the floor on how fast updates may arrive (0 = uncapped);
                // normal mode keeps updates evenly spaced at the requested interval.
                .setMinUpdateIntervalMillis(if (ultraPrecisionEnabled) 0L else effectiveIntervalMillis)
                // No batching: a grouped delivery would blur fix timestamps against wall-clock arrival,
                // which the warm-up/segment/speed logic below all depend on being accurate.
                .setMaxUpdateDelayMillis(0)
                .setWaitForAccurateLocation(waitForAccurateLocation)
                .build()
        val callback =
            object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let { handleFix(it) }
                }
            }
        locationCallback = callback
        runCatching { fusedClient.requestLocationUpdates(request, callback, mainLooper) }
            .onFailure { handlePermissionRevoked() }
    }

    private fun handleFix(location: Location) {
        if (stopping || tripId < 0) return
        if (!PermissionsState.from(this).fineLocationGranted) {
            handlePermissionRevoked()
            return
        }

        val accuracy = if (location.hasAccuracy()) location.accuracy else null
        if (accuracy != null && accuracy > processor.currentMaxAccuracyMeters) return

        val paused = if (autoPauseEnabled) autoPause.onFix(location.latitude, location.longitude, location.time) else false
        // Cosmetic only: the displayed dot anchors while jittering in place, but everything stored
        // (below) keeps working off the raw fix, untouched by this gate.
        val displayPosition =
            displayPositionGate.update(
                lat = location.latitude,
                lon = location.longitude,
                accuracyMeters = accuracy,
                speedMps = if (location.hasSpeed()) location.speed else null,
            )
        val snapshot = RecordingState.snapshot.value
        RecordingState.snapshot.value =
            snapshot.copy(
                lastLat = displayPosition.lat,
                lastLon = displayPosition.lon,
                autoPaused = paused,
                elapsedMillis = System.currentTimeMillis() - startedAtTs,
            )
        updateNotificationThrottled(paused)
        if (paused) return

        val rawFix =
            TrackPointProcessor.RawFix(
                lat = location.latitude,
                lon = location.longitude,
                ts = location.time,
                accuracyMeters = accuracy,
                altitude = if (location.hasAltitude()) location.altitude else null,
                speedMps = if (location.hasSpeed()) location.speed else null,
            )
        val processed = processor.process(rawFix, effectiveIntervalMillis) ?: return

        lifecycleScope.launch(Dispatchers.IO) {
            app.container.tripDao.insertPoint(
                TrackPointEntity(
                    tripId = tripId,
                    ts = processed.ts,
                    lat = processed.lat,
                    lon = processed.lon,
                    altitude = processed.altitude,
                    accuracyMeters = processed.accuracyMeters,
                    speedMps = processed.speedMps,
                    segment = processed.segment,
                ),
            )
        }
        RecordingState.snapshot.value =
            RecordingState.snapshot.value.copy(
                distanceMeters = processed.cumulativeDistanceMeters,
                elapsedMillis = System.currentTimeMillis() - startedAtTs,
            )
    }

    private fun updateNotificationThrottled(paused: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastNotificationUpdateTs < NOTIFICATION_MIN_INTERVAL_MILLIS) return
        lastNotificationUpdateTs = now
        val snapshot = RecordingState.snapshot.value
        val notification = buildOngoingNotification(snapshot.elapsedMillis, snapshot.distanceMeters, paused)
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    /** Permission revoked mid-session: stop cleanly, leave a plain (non-ongoing) explanatory notification. */
    private fun handlePermissionRevoked() {
        if (stopping) return
        stopping = true
        locationCallback?.let { fusedClient.removeLocationUpdates(it) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        notificationManager.notify(NOTIFICATION_ID, buildPermissionRevokedNotification())
        lifecycleScope.launch(Dispatchers.IO) {
            app.container.recordingController.stop()
        }
        stopSelf()
    }

    override fun onDestroy() {
        locationCallback?.let { fusedClient.removeLocationUpdates(it) }
        releaseWakeLock()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val channel =
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.notification_channel_description)
                setSound(null, null)
                enableVibration(false)
            }
        notificationManager.createNotificationChannel(channel)
    }

    private fun contentPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun buildOngoingNotification(
        elapsedMillis: Long,
        distanceMeters: Double,
        paused: Boolean,
    ): Notification {
        val text = RecordingFormat.elapsed(elapsedMillis) + " · " + RecordingFormat.distance(distanceMeters)
        val baseTitle =
            if (paused) {
                getString(
                    R.string.notification_recording_title_paused,
                )
            } else {
                getString(R.string.notification_recording_title)
            }
        val title =
            if (ultraPrecisionEnabled) {
                getString(R.string.notification_recording_title_ultra_suffix, baseTitle)
            } else {
                baseTitle
            }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_track)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent())
            .build()
    }

    private fun buildPermissionRevokedNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_track)
            .setContentTitle(getString(R.string.notification_permission_revoked_title))
            .setContentText(getString(R.string.notification_permission_revoked_text))
            .setOngoing(false)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent())
            .build()

    companion object {
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1
        private const val NOTIFICATION_MIN_INTERVAL_MILLIS = 10_000L
        private const val ULTRA_INTERVAL_MILLIS = 1_000L
        private const val WAKE_LOCK_TAG = "PersonalTrack:ultra"
    }
}

/** Mirrors [com.personaltrack.data.settings.SettingsRepository.DEFAULT_INTERVAL_SECONDS] until the first settings emission arrives. */
private object SettingsRepositoryDefaults {
    const val DEFAULT_INTERVAL_MILLIS = 7_000L
}
