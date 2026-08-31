package com.personaltrack.ui.record

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EditLocation
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.location.LocationServices
import com.personaltrack.R
import com.personaltrack.core.HudMetric
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.map.AltitudeColorScale
import com.personaltrack.map.AltitudeTrackCalculator
import com.personaltrack.map.AltitudeTrackRenderer
import com.personaltrack.map.CurrentPositionLayer
import com.personaltrack.map.DirectionRenderer
import com.personaltrack.map.GradientTrackRenderer
import com.personaltrack.map.HillshadeRenderer
import com.personaltrack.map.LiveGradientGate
import com.personaltrack.map.LiveRenderGate
import com.personaltrack.map.SpeedColorScale
import com.personaltrack.map.SpeedTrackCalculator
import com.personaltrack.map.SpeedTrackRenderer
import com.personaltrack.map.TrackMap
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoint
import com.personaltrack.recording.PermissionsState
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.TripSummary
import com.personaltrack.ui.common.AltitudeLegend
import com.personaltrack.ui.common.FeedbackHintHost
import com.personaltrack.ui.common.FeedbackHintState
import com.personaltrack.ui.common.MAP_CONTROL_HEIGHT
import com.personaltrack.ui.common.MapActionsMenu
import com.personaltrack.ui.common.MapMenuItem
import com.personaltrack.ui.common.SpeedLegend
import com.personaltrack.ui.common.StatsHud
import com.personaltrack.ui.common.WaypointDetailSheet
import com.personaltrack.ui.common.heatmapModeHintRes
import com.personaltrack.ui.common.heatmapModeLabelRes
import com.personaltrack.ui.common.mapModeHintRes
import com.personaltrack.ui.common.mapModeLabelRes
import com.personaltrack.ui.common.nextHeatmapMode
import com.personaltrack.ui.common.nextMapMode
import com.personaltrack.ui.common.rememberFeedbackHintState
import com.personaltrack.ui.common.rememberMeasureFormatter
import com.personaltrack.ui.common.rememberReduceMotion
import com.personaltrack.ui.map.WaypointMarkerRenderer
import com.personaltrack.ui.map.WaypointTap
import com.personaltrack.ui.theme.LocalAppDarkTheme
import com.personaltrack.ui.theme.LocationPuckDark
import com.personaltrack.ui.theme.LocationPuckLight
import com.personaltrack.ui.theme.SlateSurfaceDark
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.toMapLibreHex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

private const val LIVE_POSITION_ZOOM = 17.0
private const val SNACKBAR_GAP_DP = 16

/** [TripNameButton]'s REC indicator: dot size and blink half-cycle (full period is twice this, alpha
 *  ramping 1 -> 0.2 -> 1 via [RepeatMode.Reverse]). */
private const val RECORDING_DOT_SIZE_DP = 8
private const val RECORDING_DOT_BLINK_MS = 1_000

/** Throttle window for TRACES/CLASSIC/HALO's live point-set upload — also the longest a postponed
 *  draw can wait before [LiveRenderGate] replays it (see the `liveTrackGate`/`uploadLiveTrack` doc
 *  below). Same cadence as [LiveGradientGate]'s own default, kept as an explicit local constant
 *  since that default is private to that class. */
private const val TRACK_RENDER_THROTTLE_MS = 5_000L

/**
 * Record tab (SPECS must-haves 5, 6): IDLE shows a big Start button plus the last trip summary;
 * RECORDING shows the live map with the growing track, a stats banner and Stop/Mark-point actions.
 * The first Start without location permission drives fine-then-background requests via
 * [RecordPermissionFlow]; a denial routes to the system app-settings screen.
 */
@Composable
fun RecordScreen(
    container: AppContainer,
    onOpenStats: (Long) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fmt = rememberMeasureFormatter()
    val viewModel: RecordViewModel =
        viewModel(factory = remember { RecordViewModelFactory(container, context.applicationContext) })

    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val points by viewModel.tripPoints.collectAsStateWithLifecycle()
    val lastTrip by viewModel.lastCompletedTrip.collectAsStateWithLifecycle()
    val tracesAboveRoads by container.settings.tracesAboveRoads.collectAsStateWithLifecycle(initialValue = true)
    val directionDisplay by container.settings.directionDisplay.collectAsStateWithLifecycle(initialValue = DirectionDisplay.OFF)
    val mapMode by viewModel.mapMode.collectAsStateWithLifecycle()
    val map3dEnabled by viewModel.map3dEnabled.collectAsStateWithLifecycle()
    val heatmapMode by viewModel.heatmapMode.collectAsStateWithLifecycle()
    val showWaypoints by viewModel.showWaypoints.collectAsStateWithLifecycle()
    val waypoints by viewModel.waypoints.collectAsStateWithLifecycle()
    val hudMetrics by viewModel.hudMetrics.collectAsStateWithLifecycle(initialValue = SettingsRepository.DEFAULT_HUD_METRICS)
    val legendShowUnits by viewModel.legendShowUnits.collectAsStateWithLifecycle(initialValue = true)
    val liveSummary by viewModel.liveSummary.collectAsStateWithLifecycle()
    val currentTripName by viewModel.currentTripName.collectAsStateWithLifecycle()
    val resumableTrips by viewModel.resumableTrips.collectAsStateWithLifecycle()
    val feedbackHints = rememberFeedbackHintState(container.settings)

    var permissions by remember { mutableStateOf(PermissionsState.from(context)) }
    var backgroundRationaleShown by rememberSaveable { mutableStateOf(false) }
    var showBackgroundRationale by remember { mutableStateOf(false) }
    var showSettingsPrompt by remember { mutableStateOf(false) }
    var showMarkSheet by rememberSaveable { mutableStateOf(false) }
    var showTripNameDialog by rememberSaveable { mutableStateOf(false) }
    var showResumeDialog by rememberSaveable { mutableStateOf(false) }
    var showResumeOtherPicker by rememberSaveable { mutableStateOf(false) }
    // Set by the resume dialog's "Resume" choice or the resume-another-trip picker's selection,
    // consumed (and reset) the moment the permission flow actually reaches Step.START — carries the
    // choice across the fine/background permission requests, which the dialog itself may have to
    // wait behind.
    var pendingResumeTripId by rememberSaveable { mutableStateOf<Long?>(null) }

    // Re-reads the live permission state from the system and mirrors it into `permissions` — every
    // call site below (a proceed()/beginPermissionFlow() re-check, or a launcher callback reporting
    // the user's just-made choice) needs both the fresh value and the recomposition it triggers.
    fun refreshPermissions(): PermissionsState = PermissionsState.from(context).also { permissions = it }

    fun proceed() {
        val current = refreshPermissions()
        when (RecordPermissionFlow.nextStep(current, backgroundRationaleShown)) {
            RecordPermissionFlow.Step.REQUEST_FINE -> Unit // handled by the launcher below
            RecordPermissionFlow.Step.EXPLAIN_BACKGROUND -> showBackgroundRationale = true
            RecordPermissionFlow.Step.START -> {
                val resumeTripId = pendingResumeTripId
                pendingResumeTripId = null
                if (resumeTripId != null) viewModel.resume(resumeTripId) else viewModel.start()
            }
        }
    }

    val fineLocationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            refreshPermissions()
            if (granted) proceed() else showSettingsPrompt = true
        }
    val backgroundLocationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissions()
            proceed()
        }

    fun beginPermissionFlow() {
        val current = refreshPermissions()
        if (RecordPermissionFlow.nextStep(current, backgroundRationaleShown) == RecordPermissionFlow.Step.REQUEST_FINE) {
            fineLocationLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            proceed()
        }
    }

    fun onStartClicked() {
        if (lastTrip != null) {
            showResumeDialog = true
        } else {
            pendingResumeTripId = null
            beginPermissionFlow()
        }
    }

    if (showBackgroundRationale) {
        BackgroundLocationRationaleDialog(
            onContinue = {
                showBackgroundRationale = false
                backgroundRationaleShown = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } else {
                    proceed()
                }
            },
            onSkip = {
                showBackgroundRationale = false
                backgroundRationaleShown = true
                proceed()
            },
        )
    }

    if (showSettingsPrompt) {
        LocationDeniedDialog(
            onOpenSettings = {
                showSettingsPrompt = false
                val uri = "package:${context.packageName}".toUri()
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
            },
            onDismiss = { showSettingsPrompt = false },
        )
    }

    if (showResumeDialog) {
        val trip = lastTrip
        if (trip != null) {
            ResumeTripDialog(
                tripName = trip.name ?: TripNaming.defaultName(trip.startTs),
                tripDistance = fmt.distance(trip.distanceMeters),
                onResume = {
                    showResumeDialog = false
                    pendingResumeTripId = trip.id
                    beginPermissionFlow()
                },
                onResumeOther = {
                    showResumeDialog = false
                    showResumeOtherPicker = true
                },
                onNewTrip = {
                    showResumeDialog = false
                    pendingResumeTripId = null
                    beginPermissionFlow()
                },
                onDismiss = { showResumeDialog = false },
            )
        }
    }

    if (showResumeOtherPicker) {
        ResumeTripPicker(
            trips = resumableTrips,
            onSelect = { tripId ->
                showResumeOtherPicker = false
                pendingResumeTripId = tripId
                beginPermissionFlow()
            },
            onDismiss = { showResumeOtherPicker = false },
        )
    }

    if (showMarkSheet) {
        val lat = snapshot.lastLat
        val lon = snapshot.lastLon
        MarkPointSheet(
            hasFix = lat != null && lon != null,
            initialLat = lat ?: 0.0,
            initialLon = lon ?: 0.0,
            mapMode = mapMode,
            onDismiss = { showMarkSheet = false },
            onPreparePhotoCapture = { viewModel.preparePhotoCapture() },
            onPrepareVideoCapture = { viewModel.prepareVideoCapture() },
            onDiscardCapture = { relativePath -> viewModel.discardCapture(relativePath) },
            onSave = { name, note, style, media, ts, saveLat, saveLon ->
                scope.launch {
                    viewModel.saveWaypoint(snapshot.tripId, saveLat, saveLon, name, note, style, media, ts)
                    showMarkSheet = false
                }
            },
        )
    }

    if (showTripNameDialog) {
        TripNameDialog(
            tripName = currentTripName ?: "",
            onDismiss = { showTripNameDialog = false },
            onSaveName = { newName ->
                snapshot.tripId?.let { viewModel.renameTrip(it, newName) }
            },
            onStopRecording = {
                showTripNameDialog = false
                viewModel.stop()
            },
        )
    }

    Box(Modifier.fillMaxSize()) {
        if (snapshot.status == RecordingStatus.RECORDING) {
            RecordingContent(
                container = container,
                snapshot = snapshot,
                points = points,
                tracesAboveRoads = tracesAboveRoads,
                directionDisplay = directionDisplay,
                mapMode = mapMode,
                map3dEnabled = map3dEnabled,
                heatmapMode = heatmapMode,
                showWaypoints = showWaypoints,
                waypoints = waypoints,
                hudMetrics = hudMetrics,
                legendShowUnits = legendShowUnits,
                liveSummary = liveSummary,
                feedbackHints = feedbackHints,
                tripName = currentTripName ?: "",
                onOpenTripNameDialog = { showTripNameDialog = true },
                onMarkPoint = { showMarkSheet = true },
                onToggleWaypoints = viewModel::toggleWaypoints,
                onCycleMapMode = viewModel::cycleMapMode,
                onCycleHeatmapMode = viewModel::cycleHeatmapMode,
                onOpenStats = onOpenStats,
            )
        } else {
            IdleContent(
                lastTrip = lastTrip,
                permissions = permissions,
                onStart = { onStartClicked() },
                onResumeOther = { showResumeOtherPicker = true },
            )
        }
    }
}

@Composable
private fun IdleContent(
    lastTrip: TripEntity?,
    permissions: PermissionsState,
    onStart: () -> Unit,
    onResumeOther: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val fmt = rememberMeasureFormatter()
    val powerManager = remember { context.getSystemService(PowerManager::class.java) }

    fun currentlyExemptedFromBatteryOptimization() = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true

    var batteryExempted by remember { mutableStateOf(currentlyExemptedFromBatteryOptimization()) }
    val batteryExemptLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            batteryExempted = currentlyExemptedFromBatteryOptimization()
        }
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) batteryExempted = currentlyExemptedFromBatteryOptimization()
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Button(
            onClick = onStart,
            shape = RoundedCornerShape(percent = 50),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            modifier = Modifier.height(120.dp).fillMaxWidth(0.6f),
        ) {
            Text(stringResource(R.string.record_start), style = MaterialTheme.typography.headlineSmall)
        }
        if (!permissions.fineLocationGranted && !permissions.coarseLocationGranted) {
            Text(
                stringResource(R.string.record_permission_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
        } else if (permissions.approximateLocationOnly) {
            // Not a blocker — the usual Start flow only requires a coarse+fine attempt, approximate
            // location doesn't stop it — purely informational so the user knows why the track may be
            // coarse before they tap Start.
            ApproximateLocationWarning(
                onOpenSettings = {
                    val uri = "package:${context.packageName}".toUri()
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        if (lastTrip != null) {
            Spacer(Modifier.height(32.dp))
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.record_last_trip_title), style = MaterialTheme.typography.labelLarge)
                    Text(
                        stringResource(
                            R.string.record_last_trip_summary,
                            fmt.distance(lastTrip.distanceMeters),
                            fmt.duration(lastTrip.movingTimeMillis),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        } else {
            // No last trip to prime ResumeTripDialog with (SPECS resume-another-trip): the picker is
            // still reachable directly from here so an older completed trip can be resumed even when
            // there's no "last" one to offer through the usual Start-tap dialog.
            Spacer(Modifier.height(24.dp))
            TextButton(onClick = onResumeOther) {
                Text(stringResource(R.string.record_resume_other))
            }
        }
        if (!batteryExempted) {
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.record_battery_optimization_reminder),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = {
                    // Requests the exemption directly rather than routing to the in-app Settings tab:
                    // RecordScreen has no NavController (AppShell owns navigation), and this is the same
                    // system dialog the Settings screen's own "Exempt" button opens.
                    batteryExemptLauncher.launch(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()),
                    )
                }) {
                    Text(stringResource(R.string.settings_battery_optimization_exempt_action))
                }
            }
        }
    }
}

@Composable
private fun ApproximateLocationWarning(
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(R.string.record_approximate_location_warning),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(onClick = onOpenSettings) {
                Text(stringResource(R.string.record_open_settings))
            }
        }
    }
}

/** Mirrors HistoryScreen.kt's `SelectedIdsSaver` pattern, adapted for the nullable single-selection
 *  list used below (empty list and "no selection" collapse to the same `null`, matching how
 *  [selectedWaypointIds] is only ever set to a non-empty list or null, never an empty one). */
private val SelectedWaypointIdsSaver: Saver<List<Long>?, Any> =
    listSaver(
        save = { it ?: emptyList() },
        restore = { it.takeIf { ids -> ids.isNotEmpty() } },
    )

@Composable
private fun RecordingContent(
    container: AppContainer,
    snapshot: RecordingSnapshot,
    points: List<TrackPointEntity>,
    tracesAboveRoads: Boolean,
    directionDisplay: DirectionDisplay,
    mapMode: MapMode,
    map3dEnabled: Boolean,
    heatmapMode: HeatmapMode,
    showWaypoints: Boolean,
    waypoints: List<WaypointEntity>,
    hudMetrics: List<HudMetric>,
    legendShowUnits: Boolean,
    liveSummary: TripSummary?,
    feedbackHints: FeedbackHintState,
    tripName: String,
    onOpenTripNameDialog: () -> Unit,
    onMarkPoint: () -> Unit,
    onToggleWaypoints: () -> Unit,
    onCycleMapMode: () -> Unit,
    onCycleHeatmapMode: () -> Unit,
    onOpenStats: (Long) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val darkTheme = LocalAppDarkTheme.current
    val fusedClient = remember { LocationServices.getFusedLocationProviderClient(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    // Depends only on darkTheme, not on any per-fix state — remembered so the hex conversion doesn't
    // re-run on every GPS fix's recomposition (~1/s while recording).
    val currentPositionColor =
        remember(darkTheme) { if (darkTheme) LocationPuckDark.toMapLibreHex() else LocationPuckLight.toMapLibreHex() }
    val currentPositionStrokeColor =
        remember(darkTheme) { if (darkTheme) SlateSurfaceDark.toMapLibreHex() else SlateSurfaceLight.toMapLibreHex() }

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    // Tracks the inputs that force a full clear + re-add (mode switch, anchor flip, hillshade
    // presence flip, or the SPEED/ALTITUDE ramp itself moving) — kept as plain remember (NOT keyed
    // on style) so a map-mode-triggered style reload doesn't lose track of what's already rendered.
    var lastRenderMode by remember { mutableStateOf<HeatmapMode?>(null) }
    var lastAboveRoads by remember { mutableStateOf<Boolean?>(null) }
    var lastHillshadeActive by remember { mutableStateOf<Boolean?>(null) }
    var speedBounds by remember { mutableStateOf(SpeedColorScale.bounds(emptyList())) }
    var altitudeBounds by remember { mutableStateOf<AltitudeColorScale.Bounds?>(null) }
    // Measured live so the Snackbar sits just above the actual action-row height instead of a
    // magic constant — important once large font scale or nav-bar insets grow that row.
    var actionsHeightPx by remember { mutableIntStateOf(0) }
    // Auto-follow is on by default; a manual pan/zoom (REASON_API_GESTURE) suspends it so the user's
    // framing isn't overridden by the next fix. The FAB re-enables it and snaps back to the last fix.
    var followEnabled by remember { mutableStateOf(true) }
    var selectedWaypointIds by rememberSaveable(stateSaver = SelectedWaypointIdsSaver) { mutableStateOf<List<Long>?>(null) }
    val tapTolerancePx = with(density) { WaypointTap.TAP_TOLERANCE_DP.dp.toPx() }
    val currentShowWaypoints = rememberUpdatedState(showWaypoints)
    // Same rememberUpdatedState pattern, for the same reason: recenterOnMe()/resetView() below are
    // captured into MapActionsMenu's `items`, which is memoized (see that remember block's own doc)
    // on keys that deliberately don't include every GPS fix — reading through this indirection keeps
    // both functions seeing the truly latest fix even when the item list itself wasn't rebuilt for it.
    val currentSnapshot = rememberUpdatedState(snapshot)

    // Single conversion shared by the trip track, camera bounds, and SPEED/ALTITUDE computation —
    // mirrors GlobalMapViewModel's own TrackPointEntity -> TrackRenderer.TrackPoint mapping.
    val trackPoints = remember(points) { points.map { it.toTrackPoint() } }

    // Hillshade is on whenever 3D relief is enabled, or the base map mode is TERRAIN (relief at a
    // flat camera — see MapMode's doc): both drive the exact same DEM layer, so they're ORed here.
    // Deliberately never drives the camera (owner's decision, see AGENTS.md) — it is a pure hillshade
    // switch, the live auto-follow camera below is completely untouched by it.
    val hillshadeActive = map3dEnabled || mapMode == MapMode.TERRAIN

    fun centerOn(
        lat: Double,
        lon: Double,
    ) {
        // Unconditional, like every other menu-item hint (Relief/Waypoints/Map mode/Display mode all
        // confirm their new state on every tap regardless of the prior one) — previously gated on
        // `!followEnabled`, which silently swallowed the hint whenever "Center on me" was tapped
        // while already following (e.g. right after a fresh recenter, or when follow was never
        // paused in the first place), reported as "resumed hint doesn't reliably appear".
        feedbackHints.show(context.getString(R.string.record_hint_follow_resumed))
        followEnabled = true
        map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), LIVE_POSITION_ZOOM))
    }

    fun recenterOnMe() {
        val lat = currentSnapshot.value.lastLat
        val lon = currentSnapshot.value.lastLon
        if (lat != null && lon != null) {
            centerOn(lat, lon)
            return
        }
        val hasFineLocation =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        if (!hasFineLocation) {
            scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.record_no_fix_yet)) }
            return
        }
        fusedClient.lastLocation
            .addOnSuccessListener { location ->
                if (location != null) {
                    centerOn(location.latitude, location.longitude)
                } else {
                    scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.record_no_fix_yet)) }
                }
            }
            .addOnFailureListener {
                scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.record_no_fix_yet)) }
            }
    }

    // MapActionsMenu's "Reset view" item: bearing/tilt back to 0 on the trip's bounds (if any points
    // are on screen yet) or the last fix, otherwise a no-op. Early-returns on every case with nothing
    // to reset instead of nesting the follow-paused queue inside two leaf branches — that queue is
    // written exactly once, right before the single return that actually moved the camera.
    fun resetView() {
        val currentMap = map ?: return
        if (trackPoints.isNotEmpty()) {
            TrackRenderer.cameraToBounds(currentMap, trackPoints, bearing = 0.0, tilt = 0.0)
        } else {
            val lat = currentSnapshot.value.lastLat
            val lon = currentSnapshot.value.lastLon
            if (lat == null || lon == null) return
            val position =
                CameraPosition.Builder()
                    .target(LatLng(lat, lon))
                    .zoom(LIVE_POSITION_ZOOM)
                    .bearing(0.0)
                    .tilt(0.0)
                    .build()
            currentMap.easeCamera(CameraUpdateFactory.newCameraPosition(position))
        }
        followEnabled = false
        feedbackHints.show(context.getString(R.string.record_hint_follow_paused))
    }

    Box(Modifier.fillMaxSize()) {
        TrackMap(
            modifier = Modifier.fillMaxSize(),
            mapMode = mapMode,
            // See TrackMap's onStyleLoading doc: drops the stale Style before a mode-triggered
            // reload starts so the track effect below (already `style?.let { }` guarded) doesn't
            // race to mutate an instance MapLibre has already superseded.
            onStyleLoading = { style = null },
            onMapReady = { readyMap, readyStyle ->
                map = readyMap
                style = readyStyle
                readyMap.addOnCameraMoveStartedListener { reason ->
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE && followEnabled) {
                        followEnabled = false
                        feedbackHints.show(context.getString(R.string.record_hint_follow_paused))
                    }
                }
            },
        )

        // Hillshade relief: added/removed before the track layers below so tracks always render on
        // top of it, regardless of which order these effects happen to run in on a given frame.
        LaunchedEffect(style, map3dEnabled, mapMode, darkTheme) {
            val s = style ?: return@LaunchedEffect
            if (hillshadeActive) {
                HillshadeRenderer.ensure(s, darkTheme)
            } else {
                HillshadeRenderer.remove(s)
            }
        }

        // Gates SPEED/ALTITUDE's recompute+re-render while the trip is live-growing: recomputing the
        // full segment list (and re-running setGeoJson on up to PAIR_THRESHOLD mini-features) on
        // every single GPS fix would visibly stall the UI — see LiveGradientGate's doc. Recreated on
        // every style change: a fresh style has nothing rendered yet, so its ramp should always be
        // (re)computed rather than reused from a superseded style's gate.
        val speedGate: LiveGradientGate<SpeedTrackCalculator.SpeedSegment, SpeedColorScale.Bounds> =
            remember(style) {
                LiveGradientGate { pts ->
                    val segments = SpeedTrackCalculator.speedSegments(mapOf(0L to pts))
                    segments to SpeedColorScale.bounds(segments.map { it.speedMps })
                }
            }
        val altitudeGate: LiveGradientGate<AltitudeTrackCalculator.AltitudeSegment, AltitudeColorScale.Bounds> =
            remember(style) {
                LiveGradientGate { pts ->
                    val segments = AltitudeTrackCalculator.altitudeSegments(mapOf(0L to pts))
                    segments to AltitudeColorScale.bounds(segments.map { it.altitudeM })
                }
            }

        // Same throttle for TRACES/CLASSIC/HALO's raw-point upload: re-serializing the full trip
        // FeatureCollection via setGeoJson on every accepted fix is just as costly as SPEED/
        // ALTITUDE's segment re-render once a trip runs into the thousands of points (Ultra
        // precision = 1 fix/s). No color ramp here, so the bare timing gate is enough. Keyed on
        // style like speedGate/altitudeGate above, so a fresh/reloaded style has no window armed yet
        // and always draws on its first tick.
        val liveTrackGate: LiveRenderGate<List<TrackRenderer.TrackPoint>> =
            remember(style) { LiveRenderGate(TRACK_RENDER_THROTTLE_MS) { it.size < 2 } }

        // Flips true the first time TrackRenderer.updateTripTrack actually draws for the CURRENT
        // trip — i.e. once TrackRenderer.TRIP_SOURCE_ID exists in the style — which is what
        // DirectionRenderer.apply needs to attach chevrons to (see its DisposableEffect below).
        // Reset (remember re-keyed) on style AND tripId change: a style reload has no source yet,
        // and stop+clear followed by a new recording gets a fresh tripId with an empty trip until
        // its own first draw, so a stale "ready" from the previous trip must not leak into it.
        var tripSourceReady by remember(style, snapshot.tripId) { mutableStateOf(false) }

        // The track render is an idempotent function of (loaded style, points, mode, options): each
        // of those is an effect key, so any change replays the draw and nothing else can trigger
        // one. Two invariants keep that true under cancellation — this effect restarts on every
        // sampled fix, so it is cancelled far more often than it completes:
        //   - the throttle only ever *postpones* a draw (LiveRenderGate.Decision.RenderAfter carries
        //     the window's remaining time, replayed at its end); it never drops one, and an upload
        //     with nothing to draw never arms the window in the first place — see LiveRenderGate's
        //     doc for why that one rule is what kept the live track invisible on a fresh screen;
        //   - the lastRender* sentinels are committed only after the draw actually ran, so a
        //     cancellation between clear() and the draw can never record "already rendered" over an
        //     empty map: the next run simply clears and draws again.
        LaunchedEffect(style, points, tracesAboveRoads, heatmapMode, hillshadeActive) {
            val s = style ?: return@LaunchedEffect

            // True when an input other than the points moved. Anchor, color ramp and mode are baked
            // into the layers at creation time, so those transitions need a full clear + rebuild —
            // and must bypass the throttle: the user just tapped the FAB or flipped a toggle.
            fun rebuildNeeded(rampChanged: Boolean = false) =
                lastRenderMode != heatmapMode ||
                    (lastAboveRoads != null && lastAboveRoads != tracesAboveRoads) ||
                    (lastHillshadeActive != null && lastHillshadeActive != hillshadeActive) ||
                    rampChanged

            fun commitOptions() {
                lastRenderMode = heatmapMode
                lastAboveRoads = tracesAboveRoads
                lastHillshadeActive = hillshadeActive
            }

            // Waits out whatever is left of the throttle window, then reports whether a draw is due.
            // False only when this exact point list is already on screen. A newer fix landing during
            // the wait cancels and restarts the whole effect, which re-decides against the fresher
            // list — never a race, never a lost frame.
            suspend fun renderDue(
                gate: LiveRenderGate<List<TrackRenderer.TrackPoint>>,
                force: Boolean,
            ): Boolean =
                when (val decision = gate.decide(trackPoints, System.currentTimeMillis(), force)) {
                    LiveRenderGate.Decision.RenderNow -> true
                    LiveRenderGate.Decision.UpToDate -> false
                    is LiveRenderGate.Decision.RenderAfter -> {
                        delay(decision.delayMs)
                        true
                    }
                }

            suspend fun uploadLiveTrack(draw: () -> Unit) {
                val rebuild = rebuildNeeded()
                if (!renderDue(liveTrackGate, force = rebuild)) return
                if (rebuild) TrackRenderer.clear(s)
                draw()
                liveTrackGate.commit(trackPoints, System.currentTimeMillis())
                commitOptions()
            }

            when (heatmapMode) {
                HeatmapMode.TRACES ->
                    uploadLiveTrack {
                        TrackRenderer.updateTripTrack(
                            s,
                            trackPoints,
                            aboveRoads = tracesAboveRoads,
                            opacity = 0.25f,
                            widthDp = 3f,
                        )
                        tripSourceReady = true
                    }
                HeatmapMode.CLASSIC ->
                    uploadLiveTrack {
                        TrackRenderer.updateTripTrack(
                            s,
                            trackPoints,
                            aboveRoads = tracesAboveRoads,
                            accentColorHex = TrackRenderer.CLASSIC_COLOR,
                            opacity = 1f,
                        )
                        tripSourceReady = true
                    }
                HeatmapMode.HALO ->
                    uploadLiveTrack { TrackRenderer.updateHeatmapHalo(s, trackPoints, aboveRoads = tracesAboveRoads) }
                HeatmapMode.SPEED -> {
                    if (!renderDue(speedGate.timing, force = rebuildNeeded())) return@LaunchedEffect
                    val render = speedGate.render(trackPoints, System.currentTimeMillis())
                    if (rebuildNeeded(render.rampChanged)) TrackRenderer.clear(s)
                    val bounds = render.boundsKey ?: SpeedColorScale.bounds(emptyList())
                    SpeedTrackRenderer.updateSpeedTracks(s, render.segments, bounds, aboveRoads = tracesAboveRoads)
                    speedBounds = bounds
                    commitOptions()
                }
                HeatmapMode.ALTITUDE -> {
                    if (!renderDue(altitudeGate.timing, force = rebuildNeeded())) return@LaunchedEffect
                    val render = altitudeGate.render(trackPoints, System.currentTimeMillis())
                    if (rebuildNeeded(render.rampChanged)) TrackRenderer.clear(s)
                    val bounds = render.boundsKey
                    if (bounds != null) {
                        AltitudeTrackRenderer.update(
                            s,
                            render.segments.map {
                                GradientTrackRenderer.Segment(it.fromLat, it.fromLon, it.toLat, it.toLon, it.altitudeM)
                            },
                            AltitudeColorScale.STOPS.map { stopSpec ->
                                val altitudeAtStop = bounds.minM + stopSpec.fraction * (bounds.maxM - bounds.minM)
                                altitudeAtStop.toFloat() to stopSpec.colorHex
                            },
                            bounds.minM,
                            bounds.maxM,
                            aboveRoads = tracesAboveRoads,
                        )
                    } else {
                        AltitudeTrackRenderer.remove(s)
                    }
                    altitudeBounds = bounds
                    commitOptions()
                }
            }
        }

        // Direction-of-travel overlay: shares TrackRenderer's live source, so it redraws itself
        // whenever that source's geojson changes — no separate points sync needed here (that's why
        // `points`/`trackPoints` aren't a key: keying on the full live track, which changes on
        // nearly every GPS fix, would tear down and recreate this animated overlay every few
        // seconds instead of just leaving it alone). `tripSourceReady` IS a key though — on a fresh
        // Record screen this effect's other keys (style, tracesAboveRoads, directionDisplay,
        // heatmapMode) are all already stable by the time the points-driven effect above creates
        // TrackRenderer.TRIP_SOURCE_ID, so without this key DirectionRenderer.apply's own
        // "source may not exist yet" bail-out (see its doc) would never get a chance to re-run once
        // the source actually exists — chevrons would just never show up on that first trip.
        // tripSourceReady resets to false on every style/tripId change (see its declaration above),
        // so a stop+clear followed by a new recording re-arms this the same way. Applies in TRACES
        // and CLASSIC modes: the chevrons reference the trip source, which is absent in every other
        // mode.
        DisposableEffect(style, tracesAboveRoads, directionDisplay, heatmapMode, tripSourceReady) {
            val s = style
            val animator =
                if (s != null &&
                    (heatmapMode == HeatmapMode.TRACES || heatmapMode == HeatmapMode.CLASSIC) &&
                    tripSourceReady
                ) {
                    DirectionRenderer.apply(
                        context,
                        s,
                        directionDisplay,
                        TrackRenderer.DEFAULT_OVERLAY_COLOR,
                        aboveRoads = tracesAboveRoads,
                    )
                } else {
                    s?.let { DirectionRenderer.clear(it) }
                    null
                }
            val observer =
                LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_PAUSE -> animator?.pause()
                        Lifecycle.Event.ON_RESUME -> animator?.resume()
                        else -> Unit
                    }
                }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                animator?.cancel()
                s?.let { DirectionRenderer.clear(it) }
            }
        }

        LaunchedEffect(style, snapshot.lastLat, snapshot.lastLon) {
            val s = style
            val lat = snapshot.lastLat
            val lon = snapshot.lastLon
            if (s != null && lat != null && lon != null) {
                CurrentPositionLayer.update(s, lat, lon, currentPositionColor, currentPositionStrokeColor)
                if (followEnabled) {
                    map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), LIVE_POSITION_ZOOM))
                }
            }
        }

        // Full rebuild only when the waypoint list itself (or the style) changes — not on a pure
        // visibility toggle, which the effect below handles via a cheap layer-property flip.
        LaunchedEffect(style, waypoints) {
            val s = style ?: return@LaunchedEffect
            WaypointMarkerRenderer.addOrUpdate(context, s, waypoints, showWaypoints)
        }

        LaunchedEffect(style, showWaypoints) {
            val s = style ?: return@LaunchedEffect
            WaypointMarkerRenderer.setVisible(s, showWaypoints)
        }

        // Waypoint tap-to-open: DisposableEffect(map), not onMapReady — onMapReady refires on every
        // style reload (mode/theme switch), which would stack duplicate click listeners. A tap that
        // hits a marker doesn't move the camera (no easeCamera here), so it never interferes with
        // auto-follow or REASON_API_GESTURE.
        DisposableEffect(map) {
            val currentMap = map ?: return@DisposableEffect onDispose {}
            val listener =
                MapLibreMap.OnMapClickListener { latLng ->
                    if (!currentShowWaypoints.value) return@OnMapClickListener false
                    val ids = WaypointTap.findWaypointIds(currentMap, latLng, tapTolerancePx)
                    if (ids.isNotEmpty()) {
                        selectedWaypointIds = ids
                        true
                    } else {
                        false
                    }
                }
            currentMap.addOnMapClickListener(listener)
            onDispose { currentMap.removeOnMapClickListener(listener) }
        }

        // HUD (start) and the trip-name button (end) share one row so they always sit on the same
        // baseline, at the same inset/padding/height (MAP_CONTROL_HEIGHT) — mirrors GlobalMapScreen's
        // own HUD+filter-chip row. The HUD's own horizontalScroll (an owner-picked, unbounded metric
        // count) is capped by weight(1f, fill = false) so a wide selection never grows under the
        // trip-name button. That button replaces the former always-visible Stop button: it now opens
        // [TripNameDialog], which carries Stop as its own (unchanged) danger action.
        Row(
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f, fill = false)) {
                liveSummary?.let { summary ->
                    StatsHud(
                        summary = summary,
                        metrics = hudMetrics,
                        autoPaused = snapshot.autoPaused,
                        onClick = { snapshot.tripId?.let(onOpenStats) },
                    )
                }
            }
            TripNameButton(tripName = tripName, autoPaused = snapshot.autoPaused, onClick = onOpenTripNameDialog)
        }

        val currentMapModeLabel = stringResource(mapModeLabelRes(mapMode))
        val currentModeLabel = stringResource(heatmapModeLabelRes(heatmapMode))
        val resetViewLabel = stringResource(R.string.map3d_reset_view)
        val waypointsLabel = stringResource(R.string.global_map_menu_waypoints)
        val waypointsShownDescription = stringResource(R.string.global_map_state_waypoints_shown)
        val waypointsHiddenDescription = stringResource(R.string.global_map_state_waypoints_hidden)
        val waypointsShownHint = stringResource(R.string.global_map_hint_waypoints_shown)
        val waypointsHiddenHint = stringResource(R.string.global_map_hint_waypoints_hidden)
        val mapModeMenuLabel = stringResource(R.string.global_map_menu_map_mode, currentMapModeLabel)
        val trackMenuLabel = stringResource(R.string.global_map_menu_track, currentModeLabel)
        val centerOnMeLabel = stringResource(R.string.global_map_center_on_me)
        // Rebuilt only when one of these actually changes the menu's content (icon/label/state), not
        // on every recomposition — this list was previously reconstructed (5 items + closures) on
        // every single GPS fix (~1/s while recording).
        val mapActionsMenuItems =
            remember(
                map,
                trackPoints,
                followEnabled,
                showWaypoints,
                mapMode,
                heatmapMode,
                resetViewLabel,
                waypointsLabel,
                waypointsShownDescription,
                waypointsHiddenDescription,
                waypointsShownHint,
                waypointsHiddenHint,
                mapModeMenuLabel,
                trackMenuLabel,
                centerOnMeLabel,
            ) {
                listOf(
                    MapMenuItem(
                        icon = Icons.Filled.RestartAlt,
                        label = resetViewLabel,
                        onClick = { resetView() },
                    ),
                    MapMenuItem(
                        icon = if (showWaypoints) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        label = waypointsLabel,
                        stateDescription = if (showWaypoints) waypointsShownDescription else waypointsHiddenDescription,
                        onClick = {
                            onToggleWaypoints()
                            feedbackHints.show(if (showWaypoints) waypointsHiddenHint else waypointsShownHint)
                        },
                    ),
                    MapMenuItem(
                        icon = Icons.Filled.Map,
                        label = mapModeMenuLabel,
                        stateDescription = currentMapModeLabel,
                        onClick = {
                            onCycleMapMode()
                            feedbackHints.show(context.getString(mapModeHintRes(nextMapMode(mapMode))))
                        },
                    ),
                    MapMenuItem(
                        icon = Icons.Filled.Timeline,
                        label = trackMenuLabel,
                        stateDescription = currentModeLabel,
                        onClick = {
                            onCycleHeatmapMode()
                            feedbackHints.show(context.getString(heatmapModeHintRes(nextHeatmapMode(heatmapMode))))
                        },
                    ),
                    MapMenuItem(
                        icon = Icons.Filled.MyLocation,
                        label = centerOnMeLabel,
                        onClick = { recenterOnMe() },
                    ),
                )
            }
        MapActionsMenu(
            modifier = Modifier.fillMaxSize(),
            fabModifier =
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            items = mapActionsMenuItems,
        )

        // Legend (when present) and the mark-point action share this bottom-start row, both bottom-
        // aligned within it so a taller RecordingActions column (its "waiting for fix" label) never
        // shifts the legend's own baseline. `end` reserves exactly the MapActionsMenu FAB's own
        // corner footprint (its 12.dp margin + MAP_CONTROL_HEIGHT + the 12.dp gap before it) so
        // this row never runs under the FAB, even when fully expanded.
        Box(
            modifier =
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(start = 12.dp, end = 12.dp + MAP_CONTROL_HEIGHT + 12.dp, bottom = 8.dp)
                    .onGloballyPositioned { actionsHeightPx = it.size.height },
        ) {
            if (heatmapMode == HeatmapMode.SPEED) {
                SpeedLegend(bounds = speedBounds, showUnits = legendShowUnits, modifier = Modifier.align(Alignment.BottomStart))
            } else if (heatmapMode == HeatmapMode.ALTITUDE) {
                val currentAltitudeBounds = altitudeBounds
                if (currentAltitudeBounds != null) {
                    AltitudeLegend(
                        bounds = currentAltitudeBounds,
                        showUnits = legendShowUnits,
                        modifier = Modifier.align(Alignment.BottomStart),
                    )
                } else {
                    Surface(
                        modifier = Modifier.align(Alignment.BottomStart),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Text(
                            stringResource(R.string.altitude_no_data),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
            }

            RecordingActions(
                hasFix = snapshot.lastLat != null && snapshot.lastLon != null,
                onMarkPoint = onMarkPoint,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }

        // Single shared anchor for both bottom-center overlays — previously each computed its own
        // offset independently (measured actions height + gap vs. a fixed 96.dp guess), which could
        // overlap at large font scale once the measured offset grew past the fixed one. Stacking them
        // in one Column keeps them mutually exclusive of overlap regardless of either's real size.
        val bottomOverlayAnchor = with(density) { actionsHeightPx.toDp() } + SNACKBAR_GAP_DP.dp
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomOverlayAnchor),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(SNACKBAR_GAP_DP.dp),
        ) {
            SnackbarHost(hostState = snackbarHostState) { data -> Snackbar(data) }
            FeedbackHintHost(state = feedbackHints)
        }
    }

    selectedWaypointIds?.let { ids ->
        WaypointDetailSheet(waypointIds = ids, container = container, onDismiss = { selectedWaypointIds = null })
    }
}

@Composable
private fun RecordingActions(
    hasFix: Boolean,
    onMarkPoint: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (!hasFix) {
            // Width-capped (wraps rather than growing sideways): this column sits bottom-end in the
            // same row as the legend (see the Box above) — an unbounded single line here could, on a
            // long translation, widen this column enough to crowd a SPEED/ALTITUDE legend shown at
            // the same time on a narrow screen.
            Text(
                stringResource(R.string.record_waiting_for_fix),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 88.dp).padding(bottom = 4.dp),
            )
        }
        FilledTonalIconButton(onClick = onMarkPoint, enabled = hasFix, modifier = Modifier.size(MAP_CONTROL_HEIGHT)) {
            Icon(Icons.Filled.EditLocation, contentDescription = stringResource(R.string.record_mark_point))
        }
    }
}

/**
 * Replaces the former always-visible Stop button (top row, end): opens [TripNameDialog] on tap,
 * where Stop now lives. Same footprint/style as [GlobalMapScreen][com.personaltrack.ui.map.GlobalMapScreen]'s
 * period-filter chip — opaque `surface` background (instead of a near-transparent default), 4.dp
 * elevation so it reads over every base map including SATELLITE, [MAP_CONTROL_HEIGHT] tall, capped
 * width with a single truncated+ellipsized line so a long trip name never grows past the HUD.
 *
 * Carries a small REC indicator ([RecordingIndicatorDot]) to the right of the name, inside the same
 * frame: blinking red while actively recording, a fixed (non-blinking) outline-colored dot while
 * [autoPaused] — this composable is only ever shown while [snapshot's status][RecordingSnapshot.status]
 * is RECORDING (see [RecordingContent]'s IDLE/RECORDING split), so [autoPaused] alone decides which.
 */
@Composable
private fun TripNameButton(
    tripName: String,
    autoPaused: Boolean,
    onClick: () -> Unit,
) {
    val statusDescription =
        stringResource(if (autoPaused) R.string.record_paused_indicator else R.string.record_recording_indicator)
    val contentDescription = stringResource(R.string.record_trip_name_button_desc, tripName) + " $statusDescription."
    Surface(
        onClick = onClick,
        modifier =
            Modifier
                .height(MAP_CONTROL_HEIGHT)
                .widthIn(max = 160.dp)
                .semantics { this.contentDescription = contentDescription },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                tripName,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(6.dp))
            RecordingIndicatorDot(autoPaused = autoPaused)
        }
    }
}

/** See [TripNameButton]'s own doc for when each of blinking/fixed applies. Reduced-motion (system
 *  "remove animations" accessibility setting, see [rememberReduceMotion]) drops the blink but keeps
 *  the dot itself fully opaque and correctly colored — flashing content is exactly what that setting
 *  asks to avoid, unlike [RecordingIndicatorDot]'s color, which still carries live status. */
@Composable
private fun RecordingIndicatorDot(autoPaused: Boolean) {
    val reduceMotion = rememberReduceMotion()
    val alpha: Float
    if (!autoPaused && !reduceMotion) {
        val infiniteTransition = rememberInfiniteTransition(label = "recordingIndicator")
        val animatedAlpha by
            infiniteTransition.animateFloat(
                initialValue = 1f,
                targetValue = 0.2f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(RECORDING_DOT_BLINK_MS, easing = LinearEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                label = "recordingIndicatorAlpha",
            )
        alpha = animatedAlpha
    } else {
        alpha = 1f
    }
    val color = if (autoPaused) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error
    Box(Modifier.size(RECORDING_DOT_SIZE_DP.dp).alpha(alpha).background(color, CircleShape))
}

@Composable
private fun BackgroundLocationRationaleDialog(
    onContinue: () -> Unit,
    onSkip: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onSkip,
        title = { Text(stringResource(R.string.record_background_rationale_title)) },
        text = { Text(stringResource(R.string.record_background_rationale_body)) },
        confirmButton = { TextButton(onClick = onContinue) { Text(stringResource(R.string.record_background_rationale_continue)) } },
        dismissButton = { TextButton(onClick = onSkip) { Text(stringResource(R.string.record_background_rationale_skip)) } },
    )
}

@Composable
private fun LocationDeniedDialog(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.record_permission_denied_title)) },
        text = { Text(stringResource(R.string.record_permission_denied_body)) },
        confirmButton = { TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.record_open_settings)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.record_mark_cancel)) } },
    )
}

/** Offered on every Start tap while a finished trip exists (SPECS resume): reopen it and keep
 *  appending to it, leave it alone and start a brand-new trip, or pick a different completed trip
 *  entirely via [onResumeOther] (opens [ResumeTripPicker]). Dismissing cancels every choice. */
@Composable
private fun ResumeTripDialog(
    tripName: String,
    tripDistance: String,
    onResume: () -> Unit,
    onResumeOther: () -> Unit,
    onNewTrip: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.record_resume_dialog_title)) },
        text = {
            Column {
                Text(stringResource(R.string.record_resume_dialog_text, tripName, tripDistance))
                TextButton(onClick = onResumeOther) {
                    Text(stringResource(R.string.record_resume_other))
                }
            }
        },
        confirmButton = { TextButton(onClick = onResume) { Text(stringResource(R.string.record_resume_confirm)) } },
        dismissButton = { TextButton(onClick = onNewTrip) { Text(stringResource(R.string.record_resume_new_trip)) } },
    )
}
