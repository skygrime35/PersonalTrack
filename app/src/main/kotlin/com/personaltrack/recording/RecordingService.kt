package com.personaltrack.recording

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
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
import com.personaltrack.core.UnitSystem
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.settings.AppLocale
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.stats.MeasureFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    private var userIntervalMillis = SettingsRepository.DEFAULT_INTERVAL_SECONDS * 1_000L
    private var ultraPrecisionEnabled = false
    private var wakeLock: PowerManager.WakeLock? = null

    /** Updated live from [com.personaltrack.data.settings.SettingsRepository.unitSystem] in [onCreate];
     *  METRIC until the first emission arrives, same startup-latency tradeoff as [userIntervalMillis]. */
    private var unitSystem = UnitSystem.METRIC

    /** A fresh [Context] re-wrapped for the current language on every call (below API 33 the language
     *  can change while this long-lived service is alive without it being recreated), backing both
     *  notification/channel [android.content.Context.getString] calls and [measureFormatter]. */
    private val localizedContext: Context
        get() = AppLocale.localized(this)

    private val measureFormatter: MeasureFormatter
        get() = MeasureFormatter(AppLocale.locale(localizedContext), unitSystem)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    /** The interval actually requested from the fused provider: forced to [ULTRA_INTERVAL_MILLIS]
     *  while ultra-precision is on, ignoring the user's interval setting until it turns back off. */
    private val effectiveIntervalMillis: Long
        get() = if (ultraPrecisionEnabled) ULTRA_INTERVAL_MILLIS else userIntervalMillis

    private var tripId: Long = -1L
    private var startedAtTs: Long = 0L
    private var locationCallback: LocationCallback? = null
    private var lastNotificationUpdateTs = 0L
    private var stopping = false

    /** Tracks the false->true edge of auto-pause so the stationary-jitter cleanup runs exactly once
     *  per pause, not on every fix while already paused. */
    private var wasAutoPaused = false

    /** The most recent segment [processor] started via a genuine break (GPS gap, auto-pause, or a
     *  resumed trip's session gap) — `-1` before any break has occurred this run. While the CURRENT
     *  fix's stored segment still matches this, every accepted fix keeps resyncing [autoPause]'s own
     *  anchor via [AutoPauseDetector.forceAnchor], not just the first one: [autoPause]'s drift/Doppler
     *  heuristics can fail to reconfirm resume fix-by-fix even while [processor] keeps accepting real,
     *  physically-plausible forward movement (see [AutoPauseDetector.forceAnchor]'s doc for the concrete
     *  failure — a Doppler-median window still full of near-zero samples from just before the break,
     *  vetoing resume confirmation for an entire short movement burst). Left at a single one-shot force
     *  on the break's own first fix, later same-segment points would stay just as exposed to a stale
     *  purge anchor as if this never ran at all. Segment 0 is never "entered via a break", so ordinary
     *  same-segment indoor-jitter cleanup (this class's whole reason to exist) is untouched by this. */
    private var segmentNeedingAnchorSync = -1

    /** Tail of a small sequential queue of point-insert jobs: each new insert joins the previous one
     *  before running, and [cleanUpStationaryJitter] joins the last one before its DELETE — see there
     *  for why fire-and-forget inserts race the cleanup without this. */
    private var pendingInsertJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        app = application as PersonalTrackApp
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        notificationManager = getSystemService()!!
        powerManager = getSystemService()!!
        createNotificationChannel()
        lifecycleScope.launch {
            app.container.settings.unitSystem.collect { units -> unitSystem = units }
        }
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
        // RecordingControllerImpl.resumeInternal already publishes a RECORDING snapshot for this same
        // tripId before this service is even started (see its doc): preSeededForThisTrip gates both
        // things that snapshot carries forward from a resume — startedAtTs (pinned to the resume
        // moment, so the displayed duration counts only the new session, not the trip's full, possibly
        // much older history) and `resumed` (a one-shot forced-segment-break signal, see seed() below).
        // Any other path reaching here — a normal start() (already consistent, no-op either way) or a
        // STICKY restart after a process death (snapshot reset to its IDLE default) — leaves both at
        // their plain fallback: the trip's own startTs, and no forced break.
        val preSeeded = RecordingState.snapshot.value
        val preSeededForThisTrip = preSeeded.status == RecordingStatus.RECORDING && preSeeded.tripId == trip.id
        startedAtTs =
            if (preSeededForThisTrip && preSeeded.startedAtTs != null) {
                preSeeded.startedAtTs
            } else {
                trip.startTs
            }
        // The GPS provider often replays a fix from right before the trip was paused, virtually
        // identical to the old session's last stored position: the anchored minimum-displacement gate
        // rejects it, but it still advances lastConsideredTs, hiding the real inter-session time gap
        // from TrackPointProcessor's own time-based segment-break check. Force it explicitly for this
        // one case instead (see TrackPointProcessor.seed's forceSegmentBreakOnNextFix).
        processor.seed(app.container.tripDao.getPoints(trip.id), forceSegmentBreakOnNextFix = preSeededForThisTrip && preSeeded.resumed)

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
                startedAtTs = startedAtTs,
                distanceMeters = trip.distanceMeters,
                // processor.seed() just above recomputed this from the trip's own persisted points
                // (segment-scoped, same summation TripFinalizer uses) — more accurate than
                // trip.movingTimeMillis, which the TripEntity row only carries for COMPLETED trips
                // (finalizeTrip's job); a RECORDING trip's own field is stale/zero.
                movingTimeMillis = processor.currentMovingTimeMillis,
                // Same re-sync rationale as movingTimeMillis just above: seed() just recomputed this
                // from the trip's own persisted points, more accurate than any pre-resume placeholder.
                topSpeedMps = processor.currentTopSpeedMps,
                // Consumes resumeInternal's one-shot signal: a later STICKY restart of this same
                // service must not force another break (its own preSeeded snapshot won't carry
                // resumed=true by then).
                resumed = false,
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
        val speedMps = if (location.hasSpeed()) location.speed else null

        val paused =
            if (autoPauseEnabled) {
                autoPause.onFix(location.latitude, location.longitude, location.time, accuracy, speedMps)
            } else {
                false
            }
        // The exact fix where auto-pause engages: the 2-minute candidate window just ended, clean up
        // whatever jitter got stored during it (see cleanUpStationaryJitter). Edge-triggered so this
        // runs once per pause, not on every subsequent fix while already paused.
        val justPaused = paused && !wasAutoPaused
        wasAutoPaused = paused

        // Cosmetic only: the displayed dot anchors while jittering in place, but everything stored
        // (below) keeps working off the raw fix, untouched by this gate.
        val displayPosition =
            displayPositionGate.update(
                lat = location.latitude,
                lon = location.longitude,
                accuracyMeters = accuracy,
                speedMps = speedMps,
            )
        val elapsedMillis = System.currentTimeMillis() - startedAtTs
        val snapshotBeforeFix = RecordingState.snapshot.value
        updateNotificationThrottled(paused, elapsedMillis, snapshotBeforeFix.distanceMeters)

        // Position/auto-pause fields common to every branch below. On the nominal (fix stored) path
        // they are folded into that single .copy() together with the refreshed metrics instead of a
        // second, separate write — one emission per fix, not two.
        fun publishPositionOnly() {
            RecordingState.snapshot.value =
                snapshotBeforeFix.copy(
                    lastLat = displayPosition.lat,
                    lastLon = displayPosition.lon,
                    autoPaused = paused,
                    elapsedMillis = elapsedMillis,
                )
        }

        if (paused) {
            publishPositionOnly()
            if (justPaused) cleanUpStationaryJitter(autoPause.anchorTimestampMillis)
            return
        }

        // Still candidate-stationary (not yet paused) and this fix is an obvious micro-jump from the
        // anchor: skip storing it. It would get deleted retroactively once the pause actually
        // triggers anyway (see cleanUpStationaryJitter) — this just avoids the extra writes/segment
        // churn while waiting out pauseAfterMillis.
        if (autoPauseEnabled && autoPause.isWithinStationaryEscapeHatch(location.latitude, location.longitude, accuracy)) {
            publishPositionOnly()
            return
        }

        val rawFix =
            TrackPointProcessor.RawFix(
                lat = location.latitude,
                lon = location.longitude,
                ts = location.time,
                accuracyMeters = accuracy,
                altitude = if (location.hasAltitude()) location.altitude else null,
                speedMps = speedMps,
            )
        val activeSegmentBeforeFix = processor.activeSegment
        val processed = processor.process(rawFix, effectiveIntervalMillis)
        if (processed == null) {
            publishPositionOnly()
            return
        }
        if (autoPauseEnabled) {
            // A genuine break: start (or continue) trusting processor's own storage decisions over
            // autoPause's per-fix confirmation for the rest of this segment — see
            // segmentNeedingAnchorSync's own doc for why a single one-shot force is not enough.
            if (processed.segment != activeSegmentBeforeFix) segmentNeedingAnchorSync = processed.segment
            if (processed.segment == segmentNeedingAnchorSync) autoPause.forceAnchor(rawFix.lat, rawFix.lon, rawFix.ts)
        }

        val previousInsert = pendingInsertJob
        pendingInsertJob =
            lifecycleScope.launch(Dispatchers.IO) {
                // Wait for the previous insert in the chain so writes land in order and, critically, so
                // cleanUpStationaryJitter's join() below transitively waits for every insert emitted
                // before it, not just the last one.
                previousInsert?.join()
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
                        // Raw extras (schema v7), stored for later analysis only: nothing reads them
                        // back. pressureHpa stays null, no barometer is sampled.
                        verticalAccuracyMeters = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters else null,
                        speedAccuracyMps = if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond else null,
                        bearingDeg = if (location.hasBearing()) location.bearing else null,
                        provider = location.provider,
                    ),
                )
            }
        // Published for RecordingControllerImpl.stopInternal (outside this service's own lifecycle) to
        // join before it reads points back for finalizeTrip — see PendingWrites' own doc for the race
        // this closes.
        PendingWrites.lastInsert = pendingInsertJob
        // Nominal path: one emission carrying both the display-position update and the refreshed
        // metrics, instead of publishPositionOnly() followed by a second, metrics-only write.
        RecordingState.snapshot.value =
            snapshotBeforeFix.copy(
                lastLat = displayPosition.lat,
                lastLon = displayPosition.lon,
                autoPaused = paused,
                distanceMeters = processed.cumulativeDistanceMeters,
                movingTimeMillis = processed.cumulativeMovingTimeMillis,
                topSpeedMps = processor.currentTopSpeedMps,
                elapsedMillis = System.currentTimeMillis() - startedAtTs,
            )
    }

    /**
     * Auto-pause just engaged: everything stored since the stationary anchor was pure jitter that
     * slipped past the per-fix escape hatch (a run of small jumps each individually just over its
     * threshold, or auto-pause disabled/re-enabled mid-window). Delete it from the trip (keeping the
     * anchor point itself — [TripDao.deletePointsAfter] is strictly `ts > afterTs`), then re-seed
     * [processor] from what remains so its running distance/segment/last-point state matches the
     * cleaned database exactly, the same reconstruction already used for a service restart mid-trip.
     * [TripFinalizer] reads fresh from the database at `stop()` time, so moving-time correctness for
     * the finished trip follows from the deletion alone; the live snapshot's `distanceMeters`/
     * `movingTimeMillis` are re-synced from the re-seeded [processor] below purely for display.
     *
     * Deliberately not dispatched on [Dispatchers.IO]: it mutates [processor] after the suspend point,
     * and Room's suspend DAO calls are already main-safe, so staying on the (single-threaded) default
     * lifecycleScope dispatcher is what keeps this serialized against [handleFix]'s own later calls
     * into `processor.process()` — no separate lock needed.
     *
     * The DELETE itself still races an insert that is independently in flight on [Dispatchers.IO]:
     * [handleFix] launches each insert as its own coroutine, and two coroutines launched separately are
     * not ordered across a suspension point just because they share a dispatcher — Room's suspend DAO
     * calls really do suspend. An insert for a fix taken just before the pause could otherwise land
     * *after* this DELETE, leaving a phantom point that neither `processor.seed(remaining)` below nor
     * the live snapshot ever sees, but that [TripFinalizer] (which re-reads the database fresh at
     * `stop()`) would still count in full — silently undoing this cleanup at trip close. Joining
     * [pendingInsertJob] first waits out that job, which itself already joined its own predecessor, so
     * transitively every insert emitted before this point is guaranteed to have completed.
     *
     * [anchorTs] (`autoPause.anchorTimestampMillis` at the pause edge) is [StationaryPurgeAnchor]'s
     * input, not the DELETE's boundary directly: [segmentNeedingAnchorSync]'s resync keeps it honest in
     * the common case, but [StationaryPurgeAnchor] is the independent backstop for whatever that does
     * not already cover — most importantly the *timing* variant of the same race described just above,
     * where a whole new segment of real movement forms while this coroutine is suspended waiting on
     * [pendingInsertJob] or the DELETE itself, entirely unknown to the (already-captured) [anchorTs].
     * See [StationaryPurgeAnchor]'s own doc for exactly what it refuses to guess.
     */
    private fun cleanUpStationaryJitter(anchorTs: Long) {
        lifecycleScope.launch {
            pendingInsertJob?.join()
            val beforeDelete = app.container.tripDao.getPoints(tripId)
            val safeAfterTs = StationaryPurgeAnchor.computeSafeAfterTs(beforeDelete, anchorTs)
            app.container.tripDao.deletePointsAfter(tripId, safeAfterTs)
            val remaining = app.container.tripDao.getPoints(tripId)
            processor.seed(remaining)
            RecordingState.snapshot.value =
                RecordingState.snapshot.value.copy(
                    distanceMeters = processor.currentDistanceMeters,
                    movingTimeMillis = processor.currentMovingTimeMillis,
                    topSpeedMps = processor.currentTopSpeedMps,
                )
        }
    }

    private fun updateNotificationThrottled(
        paused: Boolean,
        elapsedMillis: Long,
        distanceMeters: Double,
    ) {
        val now = System.currentTimeMillis()
        if (now - lastNotificationUpdateTs < NOTIFICATION_MIN_INTERVAL_MILLIS) return
        lastNotificationUpdateTs = now
        val notification = buildOngoingNotification(elapsedMillis, distanceMeters, paused)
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
        val strings = localizedContext
        val channel =
            NotificationChannel(CHANNEL_ID, strings.getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_LOW)
                .apply {
                    description = strings.getString(R.string.notification_channel_description)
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
        val strings = localizedContext
        val formatter = measureFormatter
        val text = formatter.elapsed(elapsedMillis) + " · " + formatter.distancePrecise(distanceMeters)
        val baseTitle =
            if (paused) {
                strings.getString(R.string.notification_recording_title_paused)
            } else {
                strings.getString(R.string.notification_recording_title)
            }
        val title =
            if (ultraPrecisionEnabled) {
                strings.getString(R.string.notification_recording_title_ultra_suffix, baseTitle)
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

    private fun buildPermissionRevokedNotification(): Notification {
        val strings = localizedContext
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_track)
            .setContentTitle(strings.getString(R.string.notification_permission_revoked_title))
            .setContentText(strings.getString(R.string.notification_permission_revoked_text))
            .setOngoing(false)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent())
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1
        private const val NOTIFICATION_MIN_INTERVAL_MILLIS = 10_000L
        private const val ULTRA_INTERVAL_MILLIS = 1_000L
        private const val WAKE_LOCK_TAG = "PersonalTrack:ultra"
    }
}
