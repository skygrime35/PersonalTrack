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
import com.google.android.gms.location.LocationAvailability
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground `location`-type service: the actual GPS work. Owns no source of truth for the trip
 * row (that is [RecordingControllerImpl]'s job) — it only appends points to whatever trip is
 * RECORDING when it starts, and publishes live progress into [RecordingState]. START_STICKY so a
 * low-memory kill mid-session resumes automatically; if it comes back up and finds no RECORDING
 * trip (already finalized, e.g. by [RecordingControllerImpl]'s orphan recovery on app cold start)
 * it simply stops itself rather than guessing. [ActiveTripLock] orders that restart against the
 * recovery; a trip that stops being RECORDING under it (user stop) refuses its next point and the
 * service stops ([stopForEndedTrip]).
 */
class RecordingService : LifecycleService() {
    private lateinit var app: PersonalTrackApp
    private lateinit var fusedClient: FusedLocationProviderClient
    private lateinit var notificationManager: NotificationManager
    private lateinit var powerManager: PowerManager

    /** Every per-fix decision (live dot, auto-pause, store): see [FixPipeline]. */
    private val pipeline = FixPipeline()
    private val processor: TrackPointProcessor
        get() = pipeline.processor
    private var userIntervalMillis = SettingsRepository.DEFAULT_INTERVAL_SECONDS * 1_000L
    private var ultraPrecisionEnabled = false
    private var wakeLock: PowerManager.WakeLock? = null

    /** Preprod field log hooks; [RecordingProbe.NONE] in release and debug. */
    private var probe: RecordingProbe = RecordingProbe.NONE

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

    /** Tail of a small sequential queue of point-insert jobs: each new insert joins the previous one
     *  before running, and [cleanUpStationaryJitter] joins the last one before its DELETE — see there
     *  for why fire-and-forget inserts race the cleanup without this. */
    private var pendingInsertJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ActiveTripLock.serviceAlive = true
        app = application as PersonalTrackApp
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        notificationManager = getSystemService()!!
        powerManager = getSystemService()!!
        createNotificationChannel()
        probe = RecordingProbe.create(this, app.container).apply { onServiceCreated() }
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
        probe.onStartCommand(sticky = intent == null)
        lifecycleScope.launch { beginRecording() }
        return START_STICKY
    }

    private suspend fun beginRecording() {
        val trip = ActiveTripLock.adoptActiveTrip(app.container.tripDao)
        if (trip == null || !PermissionsState.from(this).fineLocationGranted) {
            // Nothing will record into it: end it rather than leave it RECORDING, since the orphan
            // recovery skips a trip while this service is alive (ActiveTripLock).
            if (trip != null) app.container.recordingController.stop()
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
        // A resumed trip's new session must start a new segment even when it resumes within the break
        // gap (see TrackPointProcessor.seed's forceSegmentBreakOnNextFix). The seed smooths the whole
        // trip once, so it runs off the main thread on a fresh processor, swapped in back here.
        val persisted = app.container.tripDao.getPoints(trip.id)
        val forceBreak = preSeededForThisTrip && preSeeded.resumed
        // Any earlier point means this session continues an interrupted one (a resume or a restart): its first break is an
        // interruption, never a hole crossed while moving (TrackPointProcessor.seed's interrupted).
        val interrupted = persisted.isNotEmpty()
        pipeline.adoptSeeded(withContext(Dispatchers.Default) { TrackPointProcessor().apply { seed(persisted, forceBreak, interrupted) } })
        // A restart on a trip already recording (process death, STICKY restart) starts auto-paused when its
        // last point is old enough (see FixPipeline.resumeAfterRestart); a user's resume starts running.
        if (!forceBreak) pipeline.resumeAfterRestart(persisted.lastOrNull())

        val adopted = ActiveTripLock.runIfStillRecording(app.container.tripDao, trip.id) { publishAdopted() }
        if (!adopted) {
            // Stopped by the user while this restart was seeding: nothing to record into.
            stopSelf()
            return
        }
        probe.onTripAdopted(tripId)
        observeSettings()
        // Only the true cold-start request waits for an accurate fix: worth the latency once, but not
        // on every restart triggered by an interval-setting change mid-recording.
        startLocationUpdates(waitForAccurateLocation = true)
    }

    /** Goes foreground and publishes the adopted trip's snapshot (under [ActiveTripLock]). */
    private fun publishAdopted() {
        val notification = buildOngoingNotification(elapsedMillis = 0L, distanceMeters = processor.currentDistanceMeters, paused = false)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
        )
        RecordingState.snapshot.value =
            RecordingSnapshot(
                status = RecordingStatus.RECORDING,
                tripId = tripId,
                startedAtTs = startedAtTs,
                // processor.seed() just above recomputed both from the trip's own persisted points, with
                // the definition TripFinalizer applies at stop — more accurate than the TripEntity row,
                // which only carries them for COMPLETED trips (a RECORDING trip's own fields are stale).
                distanceMeters = processor.currentDistanceMeters,
                movingTimeMillis = processor.currentMovingTimeMillis,
                // Same re-sync rationale as movingTimeMillis just above: seed() just recomputed this
                // from the trip's own persisted points, more accurate than any pre-resume placeholder.
                topSpeedMps = processor.currentTopSpeedMps,
                // Consumes resumeInternal's one-shot signal: a later STICKY restart of this same
                // service must not force another break (its own preSeeded snapshot won't carry
                // resumed=true by then).
                resumed = false,
            )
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
            app.container.settings.autoPauseEnabled.collect { enabled -> pipeline.autoPauseEnabled = enabled }
        }
        lifecycleScope.launch {
            app.container.settings.ultraPrecisionEnabled.collect { enabled -> applyUltraPrecision(enabled) }
        }
    }

    /** Ultra-precision transition: hold/release the wake lock that keeps the CPU from sleeping between
     *  fixes, and re-request location updates at the new interval. A sampling mode only: what is stored
     *  and how is the same in both modes (ADR 0006). */
    private fun applyUltraPrecision(enabled: Boolean) {
        if (enabled == ultraPrecisionEnabled) return
        ultraPrecisionEnabled = enabled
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
                // which the segment and auto-pause logic depend on being accurate.
                .setMaxUpdateDelayMillis(0)
                .setWaitForAccurateLocation(waitForAccurateLocation)
                .build()
        val callback =
            object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let { handleFix(it) }
                }

                override fun onLocationAvailability(availability: LocationAvailability) {
                    probe.onLocationAvailability(availability.isLocationAvailable)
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

        val rawFix =
            TrackPointProcessor.RawFix(
                lat = location.latitude,
                lon = location.longitude,
                ts = location.time,
                accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
                altitude = if (location.hasAltitude()) location.altitude else null,
                speedMps = if (location.hasSpeed()) location.speed else null,
                speedAccuracyMps = if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond else null,
                bearingDeg = if (location.hasBearing()) location.bearing else null,
                verticalAccuracyMeters = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters else null,
                provider = location.provider,
            )
        val outcome = pipeline.onFix(rawFix, effectiveIntervalMillis)
        probe.onFix(location, outcome, effectiveIntervalMillis)
        val elapsedMillis = System.currentTimeMillis() - startedAtTs
        val snapshotBeforeFix = RecordingState.snapshot.value
        updateNotificationThrottled(outcome.autoPaused, elapsedMillis, snapshotBeforeFix.distanceMeters)
        outcome.pauseAnchorTs?.let { cleanUpStationaryJitter(it) }

        outcome.stored.forEach { enqueueInsert(it.point) }
        val stored = outcome.stored.lastOrNull()
        // One emission per fix: the live dot and auto-pause state, plus the refreshed metrics when the
        // fix was stored.
        RecordingState.snapshot.value =
            snapshotBeforeFix.copy(
                lastLat = outcome.display.lat,
                lastLon = outcome.display.lon,
                autoPaused = outcome.autoPaused,
                distanceMeters = stored?.cumulativeDistanceMeters ?: snapshotBeforeFix.distanceMeters,
                movingTimeMillis = stored?.cumulativeMovingTimeMillis ?: snapshotBeforeFix.movingTimeMillis,
                topSpeedMps = if (stored != null) processor.currentTopSpeedMps else snapshotBeforeFix.topSpeedMps,
                elapsedMillis = elapsedMillis,
            )
    }

    /** Appends [point] to the sequential insert queue (see [pendingInsertJob]). */
    private fun enqueueInsert(point: TrackPointEntity) {
        val previousInsert = pendingInsertJob
        pendingInsertJob =
            lifecycleScope.launch(Dispatchers.IO) {
                // Wait for the previous insert in the chain so writes land in order and, critically, so
                // cleanUpStationaryJitter's join() below transitively waits for every insert emitted
                // before it, not just the last one.
                previousInsert?.join()
                // pressureHpa stays null: no barometer is sampled.
                if (!app.container.tripDao.insertPointIfRecording(point.copy(tripId = tripId))) {
                    withContext(Dispatchers.Main) { stopForEndedTrip() }
                }
            }
        // Published for RecordingControllerImpl.stopInternal (outside this service's own lifecycle) to
        // join before it reads points back for finalizeTrip — see PendingWrites' own doc for the race
        // this closes.
        PendingWrites.lastInsert = pendingInsertJob
    }

    /**
     * Auto-pause just engaged: the fixes stored while waiting out the pause delay are stationary
     * jitter. Delete them from the trip ([TripDao.purgePointsAfterIfRecording], strictly `ts > afterTs`, refused once the
     * trip is no longer RECORDING, in which case nothing is re-seeded), then
     * re-seed [processor] from what remains so its segment, last point and totals match the cleaned
     * database exactly, the same reconstruction used for a service restart mid-trip. [TripFinalizer]
     * reads fresh from the database at `stop()`, so the finished trip follows from the deletion alone;
     * the live snapshot is re-synced from the re-seeded [processor] for display.
     *
     * Launched on the (main, single-threaded) lifecycleScope dispatcher so that [processor] is only
     * ever mutated there, serialized against [handleFix]; the two smoothing passes it needs (the
     * boundary, the re-seed) run on [Dispatchers.Default] without mutating it (see
     * [reseedFromDatabase]).
     *
     * The DELETE races an insert still in flight on [Dispatchers.IO]: two coroutines launched
     * separately are not ordered across a suspension point, and an insert for a fix taken just before
     * the pause could otherwise land *after* the DELETE — a phantom point [TripFinalizer] would still
     * count at stop. Joining [pendingInsertJob] first waits out that job, which itself joined its own
     * predecessor, so every insert emitted before this point has completed.
     *
     * [anchorTs] is [StationaryPurgeAnchor]'s input, not the DELETE's boundary directly: the boundary
     * never falls before the current segment's start when the anchor lags behind it, nor before the
     * last point the smoothed track shows moving (see [StationaryPurgeAnchor]).
     */
    private fun cleanUpStationaryJitter(anchorTs: Long) {
        lifecycleScope.launch {
            pendingInsertJob?.join()
            val beforeDelete = app.container.tripDao.getPoints(tripId)
            val safeAfterTs = withContext(Dispatchers.Default) { pipeline.safePurgeAfterTs(beforeDelete, anchorTs) }
            // Refused once the trip is no longer RECORDING (user stop, orphan recovery): its totals were
            // computed from the points as they stand, and the processor is dead weight then.
            if (!app.container.tripDao.purgePointsAfterIfRecording(tripId, safeAfterTs)) return@launch
            probe.onPurge(safeAfterTs, beforeDelete.count { it.ts > safeAfterTs })
            reseedFromDatabase()
            RecordingState.snapshot.value =
                RecordingState.snapshot.value.copy(
                    distanceMeters = processor.currentDistanceMeters,
                    movingTimeMillis = processor.currentMovingTimeMillis,
                    topSpeedMps = processor.currentTopSpeedMps,
                )
        }
    }

    /**
     * Re-seeds [processor] from the trip's points as they now stand. The seed smooths the whole trip,
     * so it runs on [Dispatchers.Default] on a scratch [TrackPointProcessor] and is swapped in back on
     * this (main) dispatcher — unless a fix was stored meanwhile (auto-pause resumed during the
     * computation), in which case the fresh read is repeated so that fix is not lost to the totals.
     */
    private suspend fun reseedFromDatabase() {
        repeat(MAX_RESEED_ATTEMPTS) {
            pendingInsertJob?.join()
            val storedBefore = processor.storedSinceSeed
            val remaining = app.container.tripDao.getPoints(tripId)
            val seeded = withContext(Dispatchers.Default) { TrackPointProcessor().apply { seed(remaining) } }
            if (processor.storedSinceSeed == storedBefore) {
                pipeline.adoptSeeded(seeded)
                return
            }
        }
        pendingInsertJob?.join()
        pipeline.onPurged(app.container.tripDao.getPoints(tripId))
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
        probe.onPermissionLost()
        locationCallback?.let { fusedClient.removeLocationUpdates(it) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        notificationManager.notify(NOTIFICATION_ID, buildPermissionRevokedNotification())
        lifecycleScope.launch(Dispatchers.IO) {
            app.container.recordingController.stop()
        }
        stopSelf()
    }

    /** The trip is no longer RECORDING (finalized under this service): stop recording into it. */
    private fun stopForEndedTrip() {
        if (stopping) return
        stopping = true
        locationCallback?.let { fusedClient.removeLocationUpdates(it) }
        val endedTripId = tripId
        RecordingState.snapshot.update { if (it.tripId == endedTripId) RecordingSnapshot() else it }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        ActiveTripLock.serviceAlive = false
        locationCallback?.let { fusedClient.removeLocationUpdates(it) }
        releaseWakeLock()
        probe.onDestroy()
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

        /** Off-main re-seeds tried before the last one runs on the main dispatcher (see reseedFromDatabase). */
        private const val MAX_RESEED_ATTEMPTS = 2
    }
}
