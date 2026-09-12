package com.personaltrack.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.personaltrack.MainActivity
import com.personaltrack.PersonalTrackApp
import com.personaltrack.R
import com.personaltrack.core.UnitSystem
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.settings.AppLocale
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.recording.sensors.providerTag
import com.personaltrack.stats.MeasureFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.personaltrack.data.settings.LocationSource as LocationSourceSetting

/**
 * Foreground `location`-type service: the actual GPS work. Owns no source of truth for the trip
 * row (that is [RecordingControllerImpl]'s job) — it only appends points to whatever trip is
 * RECORDING when it starts, and publishes live progress into [RecordingState]. START_STICKY so a
 * low-memory kill mid-session resumes automatically; if it comes back up and finds no RECORDING
 * trip (already finalized, e.g. by [RecordingControllerImpl]'s orphan recovery on app cold start)
 * it simply stops itself rather than guessing.
 *
 * Every hardware feed — the location source (fused or raw GNSS, the user's choice), the GNSS status
 * monitor, the accelerometer and the barometer — lives in [RecordingSensors]; this class only decides
 * *when* each one should be running and what to do with what it reports.
 */
class RecordingService : LifecycleService() {
    private lateinit var app: PersonalTrackApp
    private lateinit var sensors: RecordingSensors
    private lateinit var notificationManager: NotificationManager
    private lateinit var powerManager: PowerManager

    private val processor = TrackPointProcessor()
    private val autoPause = AutoPauseDetector()
    private val displayPositionGate = DisplayPositionGate()
    private var autoPauseEnabled = true
    private var userIntervalMillis = SettingsRepository.DEFAULT_INTERVAL_SECONDS * 1_000L
    private var ultraPrecisionEnabled = false

    /** Mirrors `settings.locationSource`; FUSED until the first emission arrives, so the default path
     *  requests exactly what it did before this setting existed. */
    private var locationSourceSetting = LocationSourceSetting.FUSED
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

    /** The interval actually requested from the location source: forced to [ULTRA_INTERVAL_MILLIS]
     *  while ultra-precision is on, ignoring the user's interval setting until it turns back off. */
    private val requestIntervalMillis: Long
        get() = if (ultraPrecisionEnabled) ULTRA_INTERVAL_MILLIS else userIntervalMillis

    /**
     * The interval [TrackPointProcessor] sizes a segment break against — always the user's setting,
     * deliberately NOT [requestIntervalMillis]. The two were one value until ultra-precision started
     * requesting 1 Hz: at that rate the processor's `3 * intervalMillis` rule would break a segment on
     * any 3-second dropout, shredding an ultra trace into dozens of phantom segments (and, with them,
     * dropping the distance and moving time of every one of those transitions, which a break excludes
     * by design). What a segment break means — "fixes stopped arriving for meaningfully longer than
     * expected" — belongs to the user's chosen cadence, not to how fast the chip is being polled.
     */
    private val segmentIntervalMillis: Long
        get() = userIntervalMillis

    private var tripId: Long = -1L
    private var startedAtTs: Long = 0L

    /** True from the moment [beginRecording] first requests fixes until the service stops wanting
     *  them (permission revoked, destroyed). Replaces the old "is a fused callback registered" test:
     *  a settings change must re-request even while [locationRetryJob] is waiting out a disabled
     *  provider, where nothing is registered yet. */
    private var locationWanted = false

    /** Non-null only while a refused location request is being retried; see [scheduleLocationRetry]. */
    private var locationRetryJob: Job? = null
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

    /** The three skip counts this class owns, for the fixes that never reach [TrackPointProcessor]:
     *  its own pre-filter on the absolute accuracy ceiling, auto-pause, and the stationary escape
     *  hatch. Folded into the processor's own tally on publication ([currentDiagnostics]) so the
     *  published `stored / seen` ratio covers the whole chain; reset per trip in [beginRecording]. The
     *  last two are also the notification's `still` group (shown only when non-zero, see
     *  [DiagnosticsFormatter]): no gate ever sees those fixes, so nothing else on that line can reveal
     *  a stationary state that latched onto real travel. */
    private var preFilterCeilingDrops = 0
    private var pausedSkips = 0
    private var escapeHatchSkips = 0

    override fun onCreate() {
        super.onCreate()
        app = application as PersonalTrackApp
        sensors = RecordingSensors(this)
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
        // Same scope as processor.seed()'s own counter reset: these describe the run being started.
        preFilterCeilingDrops = 0
        pausedSkips = 0
        escapeHatchSkips = 0

        val notification =
            buildOngoingNotification(
                elapsedMillis = 0L,
                distanceMeters = trip.distanceMeters,
                paused = false,
                diagnostics = currentDiagnostics(),
            )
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
        // GNSS status and stillness run for the whole session in every mode (see RecordingSensors):
        // both feed gates that matter as much at 7 s as at 1 Hz. The barometer is ultra-only and is
        // driven by applyUltraPrecision instead.
        sensors.startAmbient()
        locationWanted = true
        // Only the true cold-start request waits for an accurate fix: worth the latency once, but not
        // on every restart triggered by an interval-setting change mid-recording.
        startLocationUpdates(waitForAccurateLocation = true)
    }

    private fun observeSettings() {
        lifecycleScope.launch {
            app.container.settings.intervalSeconds.collect { seconds ->
                userIntervalMillis = seconds * 1000L
                // No-op while ultra-precision overrides the interval: applyUltraPrecision() will pick
                // up userIntervalMillis itself once ultra turns back off. segmentIntervalMillis
                // follows this setting immediately either way, ultra or not — that is the point of
                // keeping the two intervals apart (see its own doc).
                if (locationWanted && !ultraPrecisionEnabled) startLocationUpdates()
            }
        }
        lifecycleScope.launch {
            app.container.settings.autoPauseEnabled.collect { enabled -> autoPauseEnabled = enabled }
        }
        lifecycleScope.launch {
            app.container.settings.ultraPrecisionEnabled.collect { enabled -> applyUltraPrecision(enabled) }
        }
        lifecycleScope.launch {
            app.container.settings.locationSource.collect { source -> applyLocationSource(source) }
        }
    }

    /** Ultra-precision transition: hold/release the wake lock that keeps the CPU from sleeping between
     *  fixes, start/stop the barometer (ultra-only, its samples exist purely to stamp stored points for
     *  the read-time elevation pipeline), and re-request location updates at the new interval. It is a
     *  sampling mode and nothing else: [processor] applies the same gates and the same thresholds
     *  either way, so a mid-session toggle cannot touch its last-point/segment state. */
    private fun applyUltraPrecision(enabled: Boolean) {
        if (enabled == ultraPrecisionEnabled) return
        ultraPrecisionEnabled = enabled
        updateWakeLock()
        sensors.setBarometerEnabled(enabled && locationWanted)
        if (locationWanted) startLocationUpdates()
    }

    /** Same restart-on-change pattern as [applyUltraPrecision]: the chosen provider only decides where
     *  fixes come from, so switching it mid-recording re-requests updates and leaves every piece of
     *  trip state ([processor], [autoPause], the segment counter) exactly where it was. */
    private fun applyLocationSource(source: LocationSourceSetting) {
        if (source == locationSourceSetting) return
        locationSourceSetting = source
        if (locationWanted) startLocationUpdates()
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

    /** Requests fixes from whichever source the user chose, retrying in the background if the provider
     *  is momentarily unavailable (see [scheduleLocationRetry]). */
    private fun startLocationUpdates(waitForAccurateLocation: Boolean = false) {
        locationRetryJob?.cancel()
        locationRetryJob = null
        if (requestLocationUpdates(waitForAccurateLocation)) return
        // A revoked permission already stopped the service inside requestLocationUpdates; only a
        // temporarily unavailable provider is worth waiting for.
        if (!stopping) scheduleLocationRetry(waitForAccurateLocation)
    }

    /** Returns whether updates are actually pending. Permission is the one refusal handled here, since
     *  losing it mid-session means the trip cannot continue at all. */
    private fun requestLocationUpdates(waitForAccurateLocation: Boolean): Boolean {
        sensors.stopLocation()
        if (!PermissionsState.from(this).fineLocationGranted) {
            handlePermissionRevoked()
            return false
        }
        return sensors.startLocation(
            kind = locationSourceSetting,
            intervalMillis = requestIntervalMillis,
            // Ultra-precision also drops the floor on how fast updates may arrive (0 = uncapped);
            // normal mode keeps updates evenly spaced at the requested interval.
            minUpdateIntervalMillis = if (ultraPrecisionEnabled) 0L else requestIntervalMillis,
            waitForAccurateLocation = waitForAccurateLocation,
            onFix = ::handleFix,
        )
    }

    /**
     * A location source refuses to start while its provider is disabled — the system location toggle
     * off, or, in RAW_GPS mode, a battery-saver location mode that keeps the fused provider alive but
     * not `GPS_PROVIDER`. The old inline fused request swallowed that case: it never threw, the request
     * simply stayed pending and started delivering by itself once the provider came back. Nothing is
     * pending after a refusal now, so without this poll a trip would sit silently fixless until the
     * next settings change — a regression the abstraction would otherwise introduce. Cancelled the
     * moment a request succeeds, and by any later [startLocationUpdates].
     */
    private fun scheduleLocationRetry(waitForAccurateLocation: Boolean) {
        locationRetryJob =
            lifecycleScope.launch {
                while (!stopping) {
                    delay(LOCATION_RETRY_INTERVAL_MILLIS)
                    if (stopping || requestLocationUpdates(waitForAccurateLocation)) return@launch
                }
            }
    }

    /**
     * One fix, start to finish. Every branch below is terminal and publishes exactly once, which is
     * what keeps [displayPositionGate] (stateful) fed exactly one position per fix.
     */
    private fun handleFix(location: Location) {
        if (stopping || tripId < 0) return
        if (!PermissionsState.from(this).fineLocationGranted) {
            handlePermissionRevoked()
            return
        }

        val accuracy = if (location.hasAccuracy()) location.accuracy else null
        if (accuracy != null && accuracy > processor.currentMaxAccuracyMeters) {
            preFilterCeilingDrops++
            return
        }
        val fix = buildRawFix(location, accuracy)

        // The raw fix, never the filtered one, drives auto-pause: it decides what gets stored and how
        // the trip is segmented, and both must stay anchored on measurements.
        val paused =
            if (autoPauseEnabled) {
                autoPause.onFix(fix.lat, fix.lon, fix.ts, fix.accuracyMeters, fix.speedMps, sensors.imuStill)
            } else {
                false
            }
        // The exact fix where auto-pause engages: the 2-minute candidate window just ended, clean up
        // whatever jitter got stored during it (see cleanUpStationaryJitter). Edge-triggered so this
        // runs once per pause, not on every subsequent fix while already paused.
        val justPaused = paused && !wasAutoPaused
        wasAutoPaused = paused

        val elapsedMillis = System.currentTimeMillis() - startedAtTs
        val snapshotBeforeFix = RecordingState.snapshot.value
        updateNotificationThrottled(paused, elapsedMillis, snapshotBeforeFix.distanceMeters)

        if (paused) {
            pausedSkips++
            // The fix did arrive; storage is suspended on purpose. Tell the processor so a skip run
            // cannot fabricate a segment break out of its own duration — see noteSkipped's own doc,
            // including why a real pause still breaks the segment (on the no-accept criterion).
            processor.noteSkipped(fix)
            publishPositionOnly(snapshotBeforeFix, fix, paused, elapsedMillis)
            if (justPaused) cleanUpStationaryJitter(autoPause.anchorTimestampMillis)
            return
        }

        // Still candidate-stationary (not yet paused) and this fix is an obvious micro-jump from the
        // anchor: skip storing it. It would get deleted retroactively once the pause actually
        // triggers anyway (see cleanUpStationaryJitter) — this just avoids the extra writes/segment
        // churn while waiting out pauseAfterMillis.
        if (autoPauseEnabled && autoPause.isWithinStationaryEscapeHatch(fix.lat, fix.lon, fix.accuracyMeters, fix.speedMps)) {
            escapeHatchSkips++
            processor.noteSkipped(fix)
            publishPositionOnly(snapshotBeforeFix, fix, paused, elapsedMillis)
            return
        }

        val activeSegmentBeforeFix = processor.activeSegment
        val processed = processor.process(fix, segmentIntervalMillis)
        if (processed == null) {
            publishPositionOnly(snapshotBeforeFix, fix, paused, elapsedMillis)
            return
        }
        if (autoPauseEnabled) {
            // A genuine break: start (or continue) trusting processor's own storage decisions over
            // autoPause's per-fix confirmation for the rest of this segment — see
            // segmentNeedingAnchorSync's own doc for why a single one-shot force is not enough.
            if (processed.segment != activeSegmentBeforeFix) segmentNeedingAnchorSync = processed.segment
            if (processed.segment == segmentNeedingAnchorSync) autoPause.forceAnchor(fix.lat, fix.lon, fix.ts)
        }
        enqueueInsert(processed, location, fix)
        publishStoredFix(snapshotBeforeFix, fix, processed)
    }

    /**
     * Assembles the fix as the pure pipeline sees it. Beyond the position itself it carries the
     * monotonic stamp (see [TrackPointProcessor.RawFix.elapsedRealtimeMillis] — a wall clock that
     * jumps mid-trip would otherwise fabricate an implausible speed or a phantom segment break), the
     * three optional `Location` extras the fidelity gates read, and the GNSS quality snapshot, which
     * is only attached when it is fresh: a stale one describes a sky view minutes old, and reporting
     * nothing lets [FixGates] pass the fix on the evidence it actually has.
     *
     * `elapsedRealtimeNanos` is taken only when non-zero. It is always set on platform-provided
     * locations, but a replayed or mock one can leave it at 0, and mixing a real monotonic stamp with a
     * zero would read as an enormous backwards jump rather than as the "no monotonic stamp" case
     * [TrackPointProcessor] already handles by falling back to the wall clock.
     */
    private fun buildRawFix(
        location: Location,
        accuracyMeters: Float?,
    ): TrackPointProcessor.RawFix {
        val gnss = sensors.freshGnssQuality(SystemClock.elapsedRealtime())
        return TrackPointProcessor.RawFix(
            lat = location.latitude,
            lon = location.longitude,
            ts = location.time,
            accuracyMeters = accuracyMeters,
            altitude = if (location.hasAltitude()) location.altitude else null,
            speedMps = if (location.hasSpeed()) location.speed else null,
            elapsedRealtimeMillis = location.elapsedRealtimeNanos.takeIf { it > 0L }?.div(NANOS_PER_MILLI),
            speedAccuracyMps = if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond else null,
            bearingDeg = if (location.hasBearing()) location.bearing else null,
            satellitesUsed = gnss?.satellitesUsed,
            meanCn0DbHz = gnss?.meanCn0DbHz,
        )
    }

    /**
     * The position to *show* for this fix. [TrackPointProcessor.filteredPosition] is the Kalman
     * estimate after everything the pipeline knows about this fix, which is strictly better than the
     * raw measurement for a live cursor; it is null before the filter holds a usable prior and once it
     * has coasted past its horizon, where the raw fix is the honest fallback. Never stored — the
     * persisted trace stays raw measurements only.
     *
     * [displayPositionGate] then freezes that position while the device is only jittering in place.
     * The gate keeps reading the *raw* fix's accuracy and Doppler speed rather than the filter's own
     * confidence: whether the device is moving is a question about the measurement, and feeding it the
     * filter's smoothed speed would make the gate partly judge its own input.
     *
     * On the branches that never reach `processor.process()` (auto-paused, or swallowed by the
     * stationary escape hatch) the filter is not advanced either, so the estimate read here stays the
     * one from the last accepted fix for as long as that state lasts — the displayed position holds
     * still while the trip is held still, which is the same thing [displayPositionGate] does on its
     * own. It unfreezes on the very fix that ends the state: that fix does reach `process()`, whose
     * prediction step immediately declares the filter stale over the accumulated gap, and either
     * re-seeds it on the new fix or leaves it null so the raw fix shows through.
     */
    private fun resolveDisplayPosition(fix: TrackPointProcessor.RawFix): DisplayPositionGate.DisplayPosition {
        val filtered = processor.filteredPosition
        return displayPositionGate.update(
            lat = filtered?.lat ?: fix.lat,
            lon = filtered?.lon ?: fix.lon,
            accuracyMeters = fix.accuracyMeters,
            speedMps = fix.speedMps,
        )
    }

    /** Position/auto-pause fields, for every branch that stores nothing. The nominal path folds the
     *  same fields into [publishStoredFix]'s single `.copy()` instead — one emission per fix, not two. */
    private fun publishPositionOnly(
        snapshotBeforeFix: RecordingSnapshot,
        fix: TrackPointProcessor.RawFix,
        paused: Boolean,
        elapsedMillis: Long,
    ) {
        val displayPosition = resolveDisplayPosition(fix)
        RecordingState.snapshot.value =
            snapshotBeforeFix.copy(
                lastLat = displayPosition.lat,
                lastLon = displayPosition.lon,
                autoPaused = paused,
                elapsedMillis = elapsedMillis,
                diagnostics = currentDiagnostics(),
            )
    }

    private fun publishStoredFix(
        snapshotBeforeFix: RecordingSnapshot,
        fix: TrackPointProcessor.RawFix,
        processed: TrackPointProcessor.ProcessedPoint,
    ) {
        val displayPosition = resolveDisplayPosition(fix)
        RecordingState.snapshot.value =
            snapshotBeforeFix.copy(
                lastLat = displayPosition.lat,
                lastLon = displayPosition.lon,
                autoPaused = false,
                distanceMeters = processed.cumulativeDistanceMeters,
                movingTimeMillis = processed.cumulativeMovingTimeMillis,
                topSpeedMps = processor.currentTopSpeedMps,
                elapsedMillis = System.currentTimeMillis() - startedAtTs,
                diagnostics = currentDiagnostics(),
            )
    }

    /** The published tally: [processor]'s own counters plus the fixes this class skipped before the
     *  pipeline ever saw them (see [preFilterCeilingDrops]). */
    private fun currentDiagnostics(): RecordingDiagnostics =
        processor.diagnostics.withServiceSkips(
            ceilingPreFilter = preFilterCeilingDrops,
            paused = pausedSkips,
            escapeHatch = escapeHatchSkips,
        )

    /**
     * Queues the row for an accepted fix. The stored position stays the raw measurement (never the
     * filtered one); the columns beyond it are raw context the read-time pipelines need and cannot
     * reconstruct later — the vertical/speed accuracies and course straight off the `Location`, the
     * barometer sample (null outside ultra-precision, see [RecordingSensors.pressureHpa]) that the
     * elevation pipeline reconstructs altitude from, and which provider produced the fix.
     */
    private fun enqueueInsert(
        processed: TrackPointProcessor.ProcessedPoint,
        location: Location,
        fix: TrackPointProcessor.RawFix,
    ) {
        val entity =
            TrackPointEntity(
                tripId = tripId,
                ts = processed.ts,
                lat = processed.lat,
                lon = processed.lon,
                altitude = processed.altitude,
                accuracyMeters = processed.accuracyMeters,
                speedMps = processed.speedMps,
                segment = processed.segment,
                verticalAccuracyMeters = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters else null,
                speedAccuracyMps = fix.speedAccuracyMps,
                bearingDeg = fix.bearingDeg,
                pressureHpa = sensors.pressureHpa,
                provider = location.providerTag(),
            )
        val previousInsert = pendingInsertJob
        pendingInsertJob =
            lifecycleScope.launch(Dispatchers.IO) {
                // Wait for the previous insert in the chain so writes land in order and, critically, so
                // cleanUpStationaryJitter's join() below transitively waits for every insert emitted
                // before it, not just the last one.
                previousInsert?.join()
                app.container.tripDao.insertPoint(entity)
            }
        // Published for RecordingControllerImpl.stopInternal (outside this service's own lifecycle) to
        // join before it reads points back for finalizeTrip — see PendingWrites' own doc for the race
        // this closes.
        PendingWrites.lastInsert = pendingInsertJob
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
            // seed() just cleared the processor's half of the tally (the point list it described was
            // rewritten): this class's half has to restart with it, or the published stored/seen ratio
            // would count skips against a pipeline count that no longer covers them.
            preFilterCeilingDrops = 0
            pausedSkips = 0
            escapeHatchSkips = 0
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
        val notification = buildOngoingNotification(elapsedMillis, distanceMeters, paused, currentDiagnostics())
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    /** Permission revoked mid-session: stop cleanly, leave a plain (non-ongoing) explanatory notification. */
    private fun handlePermissionRevoked() {
        if (stopping) return
        stopping = true
        locationWanted = false
        locationRetryJob?.cancel()
        locationRetryJob = null
        sensors.stopAll()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        notificationManager.notify(NOTIFICATION_ID, buildPermissionRevokedNotification())
        lifecycleScope.launch(Dispatchers.IO) {
            app.container.recordingController.stop()
        }
        stopSelf()
    }

    override fun onDestroy() {
        locationWanted = false
        locationRetryJob?.cancel()
        locationRetryJob = null
        sensors.stopAll()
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

    /**
     * The ongoing notification. Its second line is the live rejection tally ([DiagnosticsFormatter]),
     * carried by [NotificationCompat.BigTextStyle] so the collapsed notification keeps showing only
     * time and distance and the expanded one answers "why does the trace have holes" without logcat,
     * an instrumented build or a cable.
     */
    private fun buildOngoingNotification(
        elapsedMillis: Long,
        distanceMeters: Double,
        paused: Boolean,
        diagnostics: RecordingDiagnostics,
    ): Notification {
        val strings = localizedContext
        val formatter = measureFormatter
        val text = formatter.elapsed(elapsedMillis) + " · " + formatter.distancePrecise(distanceMeters)
        val diagnosticsLine = DiagnosticsFormatter.format(diagnostics, diagnosticsLabels(strings))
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
            .setStyle(NotificationCompat.BigTextStyle().bigText(text + "\n" + diagnosticsLine))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent())
            .build()
    }

    private fun diagnosticsLabels(strings: Context): DiagnosticsFormatter.Labels =
        DiagnosticsFormatter.Labels(
            gnss = strings.getString(R.string.notification_diagnostics_gnss),
            cap = strings.getString(R.string.notification_diagnostics_cap),
            jump = strings.getString(R.string.notification_diagnostics_jump),
            still = strings.getString(R.string.notification_diagnostics_still),
            longestGap = strings.getString(R.string.notification_diagnostics_longest_gap),
        )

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
        private const val NANOS_PER_MILLI = 1_000_000L

        /** Poll cadence while a location request is refused (see [scheduleLocationRetry]): long enough
         *  to cost nothing next to the GPS itself, short enough that re-enabling location mid-trip
         *  resumes recording without the user noticing the gap. */
        private const val LOCATION_RETRY_INTERVAL_MILLIS = 15_000L
    }
}
