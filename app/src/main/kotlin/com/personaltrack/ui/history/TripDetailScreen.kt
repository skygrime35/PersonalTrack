package com.personaltrack.ui.history

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.outlined.Terrain
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.map.DirectionRenderer
import com.personaltrack.map.HillshadeRenderer
import com.personaltrack.map.Map3dSpec
import com.personaltrack.map.TrackMap
import com.personaltrack.map.TrackRenderer
import com.personaltrack.stats.formatDistance
import com.personaltrack.stats.formatDuration
import com.personaltrack.stats.formatSpeed
import com.personaltrack.ui.common.MapActionsMenu
import com.personaltrack.ui.common.MapMenuItem
import com.personaltrack.ui.common.mapModeLabelRes
import com.personaltrack.ui.theme.LocalAppDarkTheme
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import java.io.File

private enum class EditMode { NONE, SPLIT, CROP }

/** Ordinal/name-based saver: [EditMode] is a plain enum, so [rememberSaveable] needs an explicit saver. */
private val EditModeSaver: Saver<EditMode, String> =
    Saver(
        save = { it.name },
        restore = { EditMode.valueOf(it) },
    )

/**
 * Trip detail: track map (+ waypoint markers), stats and the rename/delete/export/split/crop
 * actions (must-haves #3-split, #7). [tripId] and [viewModel] come from [HistoryScreen]; this
 * composable owns none of the data itself, only the edit-mode UI state.
 */
@Composable
fun TripDetailScreen(
    tripId: Long,
    viewModel: HistoryViewModel,
    container: AppContainer,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val trip by viewModel.observeTrip(tripId).collectAsStateWithLifecycle(initialValue = null)
    val points by viewModel.observePoints(tripId).collectAsStateWithLifecycle(initialValue = emptyList())
    val waypoints by viewModel.observeWaypoints(tripId).collectAsStateWithLifecycle(initialValue = emptyList())
    val tracesAboveRoads by container.settings.tracesAboveRoads.collectAsStateWithLifecycle(initialValue = true)
    val directionDisplay by container.settings.directionDisplay.collectAsStateWithLifecycle(initialValue = DirectionDisplay.OFF)
    val map3dEnabled by viewModel.map3dEnabled.collectAsStateWithLifecycle()
    val mapMode by viewModel.mapMode.collectAsStateWithLifecycle()
    val darkTheme = LocalAppDarkTheme.current

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var markerIndex by remember { mutableStateOf<Map<Long, WaypointEntity>>(emptyMap()) }
    var selectedWaypoint by remember { mutableStateOf<WaypointEntity?>(null) }

    var editMode by rememberSaveable(stateSaver = EditModeSaver) { mutableStateOf(EditMode.NONE) }
    var splitFraction by rememberSaveable { mutableFloatStateOf(0.5f) }
    var cropStartIndex by rememberSaveable { mutableIntStateOf(0) }
    var cropEndIndex by rememberSaveable { mutableIntStateOf(0) }
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = true) {
        if (editMode != EditMode.NONE) {
            editMode = EditMode.NONE
        } else {
            onBack()
        }
    }

    LaunchedEffect(points) {
        cropStartIndex = 0
        cropEndIndex = (points.size - 1).coerceAtLeast(0)
    }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
            uri?.let { viewModel.exportGpx(tripId, it) }
        }

    // Hillshade is on whenever 3D is enabled, or the base map mode is TERRAIN (relief at a flat
    // camera — see MapMode's doc): both drive the exact same DEM layer, so they're ORed here.
    val hillshadeActive = map3dEnabled || mapMode == MapMode.TERRAIN

    // Hillshade relief: added/removed before the track effects below so tracks always render on top
    // of it, regardless of which order these effects happen to run in on a given frame.
    LaunchedEffect(style, map3dEnabled, mapMode, darkTheme) {
        val s = style ?: return@LaunchedEffect
        if (hillshadeActive) {
            HillshadeRenderer.ensure(s, darkTheme)
        } else {
            HillshadeRenderer.remove(s)
        }
    }

    // Camera framing: fit once per data load, not on every slider drag during split/crop preview.
    // Preserves the user's current orientation while in 3D instead of snapping back to north-up/flat.
    LaunchedEffect(style, points, map3dEnabled) {
        val m = map
        if (m != null && points.isNotEmpty()) {
            if (map3dEnabled) {
                TrackRenderer.cameraToBounds(
                    m,
                    points.toTrackPoints(),
                    bearing = m.cameraPosition.bearing,
                    tilt = m.cameraPosition.tilt,
                )
            } else {
                TrackRenderer.cameraToBounds(m, points.toTrackPoints())
            }
        }
    }

    // 3D entry/exit camera motion: eases to the default pitch when 3D turns on, and back to a flat
    // north-up view when it turns off. lastApplied3d starts null so the very first composition (3D
    // already on from a restored setting) also gets its pitch applied.
    var lastApplied3d by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(map, map3dEnabled) {
        val m = map ?: return@LaunchedEffect
        if (lastApplied3d == map3dEnabled) return@LaunchedEffect
        lastApplied3d = map3dEnabled
        if (map3dEnabled) {
            m.easeCamera(CameraUpdateFactory.tiltTo(Map3dSpec.DEFAULT_PITCH), 600)
        } else {
            val flat = CameraPosition.Builder(m.cameraPosition).tilt(0.0).bearing(0.0).build()
            m.easeCamera(CameraUpdateFactory.newCameraPosition(flat), 600)
        }
    }

    // Synchronous (not LaunchedEffect): the direction overlay below runs synchronously in the same
    // commit and must find the trip source already created, whatever the effect ordering. Not keyed
    // on splitFraction/cropStartIndex/cropEndIndex: those change continuously while dragging the
    // split/crop slider, and a full source/layer teardown+rebuild on every drag frame is expensive.
    // Their live updates are instead pushed incrementally by the LaunchedEffect below.
    DisposableEffect(style, points, editMode, tracesAboveRoads, map3dEnabled, mapMode) {
        val s = style ?: return@DisposableEffect onDispose {}
        TrackRenderer.clear(s)
        SplitPreviewRenderer.clear(s)
        when (editMode) {
            EditMode.NONE ->
                if (points.isNotEmpty()) {
                    TrackRenderer.addTripTrack(
                        s,
                        points.toTrackPoints(),
                        TrackRenderer.DEFAULT_OVERLAY_COLOR,
                        aboveRoads = tracesAboveRoads,
                    )
                }
            EditMode.SPLIT -> {
                val idx = TripEditMath.clampSplitIndex(TripEditMath.indexForFraction(points.size, splitFraction), points.size)
                SplitPreviewRenderer.show(
                    s,
                    points.take(idx).toTrackPoints(),
                    points.drop(idx).toTrackPoints(),
                    aboveRoads = tracesAboveRoads,
                )
            }
            EditMode.CROP -> {
                val kept =
                    if (points.isEmpty()) {
                        emptyList()
                    } else {
                        points.subList(
                            cropStartIndex,
                            (cropEndIndex + 1).coerceAtMost(points.size),
                        )
                    }
                val removed = points.take(cropStartIndex) + points.drop((cropEndIndex + 1).coerceAtMost(points.size))
                SplitPreviewRenderer.show(s, removed.toTrackPoints(), kept.toTrackPoints(), aboveRoads = tracesAboveRoads)
            }
        }
        onDispose {}
    }

    // Drives the split/crop preview during a slider drag: only updates the existing sources'
    // GeoJSON data (see SplitPreviewRenderer.update) instead of the full rebuild above, which stays
    // reserved for entering/leaving edit mode or a change in the underlying point data.
    LaunchedEffect(style, editMode, splitFraction, cropStartIndex, cropEndIndex, tracesAboveRoads) {
        val s = style ?: return@LaunchedEffect
        if (points.isEmpty()) return@LaunchedEffect
        when (editMode) {
            EditMode.SPLIT -> {
                val idx = TripEditMath.clampSplitIndex(TripEditMath.indexForFraction(points.size, splitFraction), points.size)
                SplitPreviewRenderer.update(
                    s,
                    points.take(idx).toTrackPoints(),
                    points.drop(idx).toTrackPoints(),
                    aboveRoads = tracesAboveRoads,
                )
            }
            EditMode.CROP -> {
                val kept =
                    points.subList(cropStartIndex, (cropEndIndex + 1).coerceAtMost(points.size))
                val removed = points.take(cropStartIndex) + points.drop((cropEndIndex + 1).coerceAtMost(points.size))
                SplitPreviewRenderer.update(s, removed.toTrackPoints(), kept.toTrackPoints(), aboveRoads = tracesAboveRoads)
            }
            EditMode.NONE -> Unit
        }
    }

    // Direction-of-travel overlay: only in the plain view (not during split/crop preview, where the
    // trip source is cleared above); shares TrackRenderer's source, so no separate points sync.
    DisposableEffect(style, points, tracesAboveRoads, directionDisplay, editMode) {
        val s = style
        val animator =
            if (s != null && editMode == EditMode.NONE && points.isNotEmpty()) {
                DirectionRenderer.apply(context, s, directionDisplay, TrackRenderer.DEFAULT_OVERLAY_COLOR, aboveRoads = tracesAboveRoads)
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

    LaunchedEffect(map, waypoints) {
        val m = map ?: return@LaunchedEffect
        m.markers.toList().forEach { m.removeMarker(it) }
        val index = mutableMapOf<Long, WaypointEntity>()
        waypoints.forEach { waypoint ->
            val marker =
                m.addMarker(
                    MarkerOptions()
                        .position(LatLng(waypoint.lat, waypoint.lon))
                        .title(waypoint.name.ifBlank { null }),
                )
            index[marker.id] = waypoint
        }
        markerIndex = index
        m.setOnMarkerClickListener { marker ->
            selectedWaypoint = markerIndex[marker.id]
            selectedWaypoint != null
        }
    }

    Column(modifier.fillMaxSize()) {
        DetailTopBar(
            title = trip?.name ?: trip?.let { TripNaming.defaultName(it.startTs) } ?: "",
            onBack = onBack,
            onRename = { showRenameDialog = true },
            onDelete = { showDeleteDialog = true },
            onExport = { trip?.let { exportLauncher.launch(viewModel.suggestedFileName(it)) } },
        )

        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f)) {
            TrackMap(
                mapMode = mapMode,
                // See TrackMap's onStyleLoading doc: drops the stale Style before a mode-triggered
                // reload starts so the effects below (already `style ?: return@...` guarded) don't
                // race to mutate an instance MapLibre has already superseded.
                onStyleLoading = { style = null },
                onMapReady = { m, s ->
                    map = m
                    style = s
                },
            )

            val currentMapModeLabel = stringResource(mapModeLabelRes(mapMode))
            MapActionsMenu(
                modifier = Modifier.fillMaxSize(),
                fabModifier = Modifier.padding(8.dp),
                compact = true,
                items =
                    listOf(
                        MapMenuItem(
                            icon = Icons.Filled.RestartAlt,
                            label = stringResource(R.string.map3d_reset_view),
                            visible = map3dEnabled,
                            onClick = {
                                val m = map
                                if (m != null && points.isNotEmpty()) {
                                    TrackRenderer.cameraToBounds(m, points.toTrackPoints(), bearing = 0.0, tilt = Map3dSpec.DEFAULT_PITCH)
                                }
                            },
                        ),
                        MapMenuItem(
                            icon = if (map3dEnabled) Icons.Filled.Terrain else Icons.Outlined.Terrain,
                            label = stringResource(if (map3dEnabled) R.string.map3d_toggle_off else R.string.map3d_toggle_on),
                            stateDescription = stringResource(if (map3dEnabled) R.string.state_on else R.string.state_off),
                            onClick = { viewModel.toggleMap3d() },
                        ),
                        MapMenuItem(
                            icon = Icons.Filled.Map,
                            label = stringResource(R.string.global_map_menu_map_mode, currentMapModeLabel),
                            stateDescription = currentMapModeLabel,
                            dismissOnClick = false,
                            onClick = { viewModel.cycleMapMode() },
                        ),
                    ),
            )
        }

        trip?.let { TripStatsRow(it) }

        EditActionsRow(
            editMode = editMode,
            canEdit = points.size >= 2,
            onSelectMode = { mode -> editMode = if (editMode == mode) EditMode.NONE else mode },
        )

        when (editMode) {
            EditMode.SPLIT ->
                SplitControls(
                    fraction = splitFraction,
                    onFractionChange = { splitFraction = it },
                    onCancel = { editMode = EditMode.NONE },
                    onConfirm = {
                        val idx = TripEditMath.clampSplitIndex(TripEditMath.indexForFraction(points.size, splitFraction), points.size)
                        val atTs = points.getOrNull(idx)?.ts
                        if (atTs != null) {
                            viewModel.split(tripId, atTs) { success -> if (success) editMode = EditMode.NONE }
                        }
                    },
                )
            EditMode.CROP ->
                CropControls(
                    range = cropStartIndex.toFloat()..cropEndIndex.toFloat(),
                    valueRange = 0f..(points.size - 1).coerceAtLeast(0).toFloat(),
                    onRangeChange = { range ->
                        cropStartIndex = TripEditMath.clampCropStart(range.start.toInt(), cropEndIndex)
                        cropEndIndex = TripEditMath.clampCropEnd(range.endInclusive.toInt(), cropStartIndex, points.size)
                    },
                    onCancel = { editMode = EditMode.NONE },
                    onConfirm = {
                        val startTs = points.getOrNull(cropStartIndex)?.ts
                        val endTs = points.getOrNull(cropEndIndex)?.ts
                        if (startTs != null && endTs != null) {
                            viewModel.cropRange(tripId, startTs, endTs) { success -> if (success) editMode = EditMode.NONE }
                        }
                    },
                )
            EditMode.NONE -> Unit
        }
    }

    if (showRenameDialog) {
        RenameDialog(
            initialName = trip?.name ?: "",
            onDismiss = { showRenameDialog = false },
            onConfirm = { newName ->
                viewModel.rename(tripId, newName)
                showRenameDialog = false
            },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.history_delete_dialog_title)) },
            text = { Text(stringResource(R.string.history_delete_dialog_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    viewModel.delete(tripId, onDeleted)
                }) { Text(stringResource(R.string.history_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text(stringResource(R.string.history_cancel)) }
            },
        )
    }

    selectedWaypoint?.let { waypoint ->
        WaypointDialog(waypoint = waypoint, onDismiss = { selectedWaypoint = null })
    }
}

@Composable
private fun DetailTopBar(
    title: String,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(
            onClick = onBack,
        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.history_back)) }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRename) { Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.history_rename)) }
        IconButton(onClick = onExport) { Icon(Icons.Filled.FileDownload, contentDescription = stringResource(R.string.history_export_gpx)) }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.history_delete)) }
    }
}

@Composable
private fun TripStatsRow(trip: TripEntity) {
    val totalDuration = (trip.endTs ?: trip.startTs) - trip.startTs
    val avgSpeed = if (trip.movingTimeMillis > 0) trip.distanceMeters / (trip.movingTimeMillis / 1000.0) else 0.0
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        StatItem(stringResource(R.string.history_distance_label), formatDistance(trip.distanceMeters))
        StatItem(stringResource(R.string.history_duration_label), formatDuration(totalDuration))
        StatItem(stringResource(R.string.history_moving_time_label), formatDuration(trip.movingTimeMillis))
        StatItem(stringResource(R.string.history_avg_speed_label), formatSpeed(avgSpeed))
    }
}

@Composable
private fun StatItem(
    label: String,
    value: String,
) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun EditActionsRow(
    editMode: EditMode,
    canEdit: Boolean,
    onSelectMode: (EditMode) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { onSelectMode(EditMode.SPLIT) }, enabled = canEdit) {
            Icon(Icons.Filled.ContentCut, contentDescription = null)
            Text(stringResource(if (editMode == EditMode.SPLIT) R.string.history_cancel else R.string.history_split))
        }
        TextButton(onClick = { onSelectMode(EditMode.CROP) }, enabled = canEdit) {
            Icon(Icons.Filled.Crop, contentDescription = null)
            Text(stringResource(if (editMode == EditMode.CROP) R.string.history_cancel else R.string.history_crop))
        }
    }
}

@Composable
private fun SplitControls(
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(stringResource(R.string.history_split_instructions), style = MaterialTheme.typography.bodySmall)
        Slider(value = fraction, onValueChange = onFractionChange)
        ConfirmCancelRow(onCancel = onCancel, onConfirm = onConfirm)
    }
}

@Composable
private fun CropControls(
    range: ClosedFloatingPointRange<Float>,
    valueRange: ClosedFloatingPointRange<Float>,
    onRangeChange: (ClosedFloatingPointRange<Float>) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(stringResource(R.string.history_crop_instructions), style = MaterialTheme.typography.bodySmall)
        RangeSlider(value = range, onValueChange = onRangeChange, valueRange = valueRange)
        ConfirmCancelRow(onCancel = onCancel, onConfirm = onConfirm)
    }
}

@Composable
private fun ConfirmCancelRow(
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        TextButton(onClick = onCancel) { Text(stringResource(R.string.history_cancel)) }
        TextButton(onClick = onConfirm) { Text(stringResource(R.string.history_confirm)) }
    }
}

@Composable
private fun RenameDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_rename_dialog_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.history_rename_dialog_label)) },
                singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text(stringResource(R.string.history_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.history_cancel)) } },
    )
}

@Composable
private fun WaypointDialog(
    waypoint: WaypointEntity,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(waypoint.name.ifBlank { stringResource(R.string.history_title) }) },
        text = {
            Column {
                Text(waypoint.note.ifBlank { stringResource(R.string.history_waypoint_no_note) })
                waypoint.photoPath?.let { path ->
                    AsyncImage(
                        model = File(context.filesDir, path),
                        contentDescription = waypoint.name.ifBlank { stringResource(R.string.history_title) },
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(160.dp).padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.history_close)) } },
    )
}

private fun List<TrackPointEntity>.toTrackPoints(): List<TrackRenderer.TrackPoint> =
    map {
        TrackRenderer.TrackPoint(it.lat, it.lon, it.segment, it.ts, it.speedMps, it.altitude)
    }
