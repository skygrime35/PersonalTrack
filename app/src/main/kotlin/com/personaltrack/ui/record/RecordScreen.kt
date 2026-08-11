package com.personaltrack.ui.record

import android.Manifest
import android.content.Intent
import android.os.Build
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EditLocation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.map.TrackMap
import com.personaltrack.map.TrackRenderer
import com.personaltrack.recording.PermissionsState
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.formatDistance
import com.personaltrack.stats.formatDuration
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

private const val LIVE_POSITION_ZOOM = 17.0
private const val CURRENT_POSITION_COLOR = "#3B82F6"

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
        if (!permissions.fineLocationGranted) {
            Text(
                stringResource(R.string.record_permission_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    }
}

@Composable
private fun RecordingContent(
    snapshot: RecordingSnapshot,
    points: List<TrackPointEntity>,
    tracesAboveRoads: Boolean,
    onStop: () -> Unit,
    onMarkPoint: () -> Unit,
) {
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var lastAboveRoads by remember { mutableStateOf<Boolean?>(null) }

    Box(Modifier.fillMaxSize()) {
        TrackMap(
            modifier = Modifier.fillMaxSize(),
            onMapReady = { readyMap, readyStyle ->
                map = readyMap
                style = readyStyle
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

        LaunchedEffect(style, snapshot.lastLat, snapshot.lastLon) {
            val s = style
            val lat = snapshot.lastLat
            val lon = snapshot.lastLon
            if (s != null && lat != null && lon != null) {
                CurrentPositionLayer.update(s, lat, lon, CURRENT_POSITION_COLOR)
                map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), LIVE_POSITION_ZOOM))
            }
        }

        StatsBanner(
            snapshot = snapshot,
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(16.dp),
        )

        RecordingActions(
            hasFix = snapshot.lastLat != null && snapshot.lastLon != null,
            onStop = onStop,
            onMarkPoint = onMarkPoint,
            modifier = Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(24.dp),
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
    onStop: () -> Unit,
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
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedButton(onClick = onMarkPoint, enabled = hasFix) {
                Icon(Icons.Filled.EditLocation, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.record_mark_point))
            }
            Button(
                onClick = onStop,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Text(stringResource(R.string.record_stop))
            }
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
