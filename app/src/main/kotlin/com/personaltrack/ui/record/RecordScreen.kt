package com.personaltrack.ui.record

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EditLocation
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.CurrentPositionLayer
import com.personaltrack.map.DirectionRenderer
import com.personaltrack.map.TrackMap
import com.personaltrack.map.TrackRenderer
import com.personaltrack.recording.PermissionsState
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.formatDistance
import com.personaltrack.stats.formatDuration
import com.personaltrack.ui.common.FeedbackHintHost
import com.personaltrack.ui.common.FeedbackHintState
import com.personaltrack.ui.common.rememberFeedbackHintState
import com.personaltrack.ui.theme.LocalAppDarkTheme
import com.personaltrack.ui.theme.LocationPuckDark
import com.personaltrack.ui.theme.LocationPuckLight
import com.personaltrack.ui.theme.SlateSurfaceDark
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.toMapLibreHex
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

private const val LIVE_POSITION_ZOOM = 17.0
private const val SNACKBAR_GAP_DP = 16

/**
 * Record tab (SPECS must-haves 5, 6): IDLE shows a big Start button plus the last trip summary;
 * RECORDING shows the live map with the growing track, a stats banner and Stop/Mark-point actions.
 * The first Start without location permission drives fine-then-background requests via
 * [RecordPermissionFlow]; a denial routes to the system app-settings screen.
 */
@Composable
fun RecordScreen(container: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val viewModel: RecordViewModel =
        viewModel(factory = remember { RecordViewModelFactory(container, context.applicationContext) })

    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val points by viewModel.tripPoints.collectAsStateWithLifecycle()
    val lastTrip by viewModel.lastCompletedTrip.collectAsStateWithLifecycle()
    val tracesAboveRoads by container.settings.tracesAboveRoads.collectAsStateWithLifecycle(initialValue = true)
    val directionDisplay by container.settings.directionDisplay.collectAsStateWithLifecycle(initialValue = DirectionDisplay.OFF)
    // No hillshade wiring here (see AGENTS.md/0.5.0 notes): the map mode is still applied to the
    // style so RecordScreen matches the user's chosen base map, TERRAIN just renders flat like STANDARD.
    val mapMode by container.settings.mapMode.collectAsStateWithLifecycle(initialValue = MapMode.STANDARD)
    val feedbackHints = rememberFeedbackHintState(container.settings)

    var permissions by remember { mutableStateOf(PermissionsState.from(context)) }
    var backgroundRationaleShown by rememberSaveable { mutableStateOf(false) }
    var showBackgroundRationale by remember { mutableStateOf(false) }
    var showSettingsPrompt by remember { mutableStateOf(false) }
    var showMarkSheet by remember { mutableStateOf(false) }

    fun proceed() {
        val current = PermissionsState.from(context)
        permissions = current
        when (RecordPermissionFlow.nextStep(current, backgroundRationaleShown)) {
            RecordPermissionFlow.Step.REQUEST_FINE -> Unit // handled by the launcher below
            RecordPermissionFlow.Step.EXPLAIN_BACKGROUND -> showBackgroundRationale = true
            RecordPermissionFlow.Step.START -> viewModel.start()
        }
    }

    val fineLocationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissions = PermissionsState.from(context)
            if (granted) proceed() else showSettingsPrompt = true
        }
    val backgroundLocationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            permissions = PermissionsState.from(context)
            proceed()
        }

    fun onStartClicked() {
        val current = PermissionsState.from(context)
        permissions = current
        if (RecordPermissionFlow.nextStep(current, backgroundRationaleShown) == RecordPermissionFlow.Step.REQUEST_FINE) {
            fineLocationLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            proceed()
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

    if (showMarkSheet) {
        val lat = snapshot.lastLat
        val lon = snapshot.lastLon
        MarkPointSheet(
            hasFix = lat != null && lon != null,
            onDismiss = { showMarkSheet = false },
            onPreparePhotoCapture = { viewModel.preparePhotoCapture() },
            onSave = { name, note, photoPath ->
                if (lat != null && lon != null) {
                    scope.launch {
                        viewModel.saveWaypoint(snapshot.tripId, lat, lon, name, note, photoPath)
                        showMarkSheet = false
                    }
                }
            },
        )
    }

    Box(Modifier.fillMaxSize()) {
        if (snapshot.status == RecordingStatus.RECORDING) {
            RecordingContent(
                snapshot = snapshot,
                points = points,
                tracesAboveRoads = tracesAboveRoads,
                directionDisplay = directionDisplay,
                mapMode = mapMode,
                feedbackHints = feedbackHints,
                onStop = { viewModel.stop() },
                onMarkPoint = { showMarkSheet = true },
            )
        } else {
            IdleContent(
                lastTrip = lastTrip,
                permissions = permissions,
                onStart = { onStartClicked() },
            )
        }
    }
}

@Composable
private fun IdleContent(
    lastTrip: TripEntity?,
    permissions: PermissionsState,
    onStart: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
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
        modifier = Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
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
            // Not a blocker (canRecord only requires coarse+fine attempt via the usual Start flow) —
            // purely informational so the user knows why the track may be coarse before they tap Start.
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
                            formatDistance(lastTrip.distanceMeters),
                            formatDuration(lastTrip.movingTimeMillis),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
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

@Composable
private fun RecordingContent(
    snapshot: RecordingSnapshot,
    points: List<TrackPointEntity>,
    tracesAboveRoads: Boolean,
    directionDisplay: DirectionDisplay,
    mapMode: MapMode,
    feedbackHints: FeedbackHintState,
    onStop: () -> Unit,
    onMarkPoint: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val darkTheme = LocalAppDarkTheme.current
    val fusedClient = remember { LocationServices.getFusedLocationProviderClient(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val currentPositionColor = if (darkTheme) LocationPuckDark.toMapLibreHex() else LocationPuckLight.toMapLibreHex()
    val currentPositionStrokeColor = if (darkTheme) SlateSurfaceDark.toMapLibreHex() else SlateSurfaceLight.toMapLibreHex()

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var lastAboveRoads by remember { mutableStateOf<Boolean?>(null) }
    // Measured live so the Snackbar sits just above the actual action-row height instead of a
    // magic constant — important once large font scale or nav-bar insets grow that row.
    var actionsHeightPx by remember { mutableIntStateOf(0) }
    // Auto-follow is on by default; a manual pan/zoom (REASON_API_GESTURE) suspends it so the user's
    // framing isn't overridden by the next fix. The FAB re-enables it and snaps back to the last fix.
    var followEnabled by remember { mutableStateOf(true) }

    fun centerOn(
        lat: Double,
        lon: Double,
    ) {
        if (!followEnabled) feedbackHints.show(context.getString(R.string.record_hint_follow_resumed))
        followEnabled = true
        map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), LIVE_POSITION_ZOOM))
    }

    fun recenterOnMe() {
        val lat = snapshot.lastLat
        val lon = snapshot.lastLon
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

        // Re-adds the layer (instead of the usual incremental setGeoJson) whenever the setting flips,
        // so the anchor point picks up the new aboveRoads value.
        LaunchedEffect(style, points, tracesAboveRoads) {
            style?.let { s ->
                if (lastAboveRoads != null && lastAboveRoads != tracesAboveRoads) {
                    TrackRenderer.removeTripTrack(s)
                }
                lastAboveRoads = tracesAboveRoads
                TrackRenderer.updateTripTrack(
                    s,
                    points.map { TrackRenderer.TrackPoint(it.lat, it.lon, it.segment) },
                    aboveRoads = tracesAboveRoads,
                )
            }
        }

        // Direction-of-travel overlay: shares TrackRenderer's live source, so it redraws itself
        // whenever that source's geojson changes — no separate points sync needed here. `points`
        // is read via rememberUpdatedState below rather than as a DisposableEffect key: keying on
        // the full live track (which changes on nearly every GPS fix) would tear down and recreate
        // this animated overlay every few seconds instead of just leaving it alone.
        val latestPoints = rememberUpdatedState(points)
        DisposableEffect(style, tracesAboveRoads, directionDisplay) {
            val s = style
            val animator =
                if (s != null && latestPoints.value.isNotEmpty()) {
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

        StatsBanner(
            snapshot = snapshot,
            modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(16.dp),
        )

        Button(
            onClick = onStop,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp),
        ) {
            Text(stringResource(R.string.record_stop))
        }

        RecenterFab(
            followEnabled = followEnabled,
            onClick = { recenterOnMe() },
            modifier = Modifier.align(Alignment.BottomEnd).systemBarsPadding().padding(24.dp),
        )

        RecordingActions(
            hasFix = snapshot.lastLat != null && snapshot.lastLon != null,
            onMarkPoint = onMarkPoint,
            modifier =
                Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(24.dp)
                    .onGloballyPositioned { actionsHeightPx = it.size.height },
        )

        val snackbarBottomPadding = with(density) { actionsHeightPx.toDp() } + SNACKBAR_GAP_DP.dp
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = snackbarBottomPadding),
        ) { data -> Snackbar(data) }

        FeedbackHintHost(
            state = feedbackHints,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp),
        )
    }
}

@Composable
private fun RecenterFab(
    followEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stateDescriptionText =
        stringResource(
            if (followEnabled) R.string.record_recenter_state_on else R.string.record_recenter_state_off,
        )
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier.semantics { stateDescription = stateDescriptionText },
        containerColor =
            if (followEnabled) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        contentColor =
            if (followEnabled) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
    ) {
        Icon(
            Icons.Filled.MyLocation,
            contentDescription = stringResource(R.string.record_recenter),
        )
    }
}

@Composable
private fun StatsBanner(
    snapshot: RecordingSnapshot,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column {
                Text(stringResource(R.string.record_stat_duration), style = MaterialTheme.typography.labelSmall)
                Text(formatDuration(snapshot.elapsedMillis), style = MaterialTheme.typography.titleMedium)
            }
            Column {
                Text(stringResource(R.string.record_stat_distance), style = MaterialTheme.typography.labelSmall)
                Text(formatDistance(snapshot.distanceMeters), style = MaterialTheme.typography.titleMedium)
            }
            if (snapshot.autoPaused) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                ) {
                    Text(
                        stringResource(R.string.record_auto_paused_badge),
                        color = MaterialTheme.colorScheme.onSecondary,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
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
            Text(
                stringResource(R.string.record_waiting_for_fix),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        FilledTonalIconButton(onClick = onMarkPoint, enabled = hasFix, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Filled.EditLocation, contentDescription = stringResource(R.string.record_mark_point))
        }
    }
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
