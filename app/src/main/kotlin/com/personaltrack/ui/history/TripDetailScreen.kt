package com.personaltrack.ui.history

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.map.DirectionRenderer
import com.personaltrack.map.HillshadeRenderer
import com.personaltrack.map.TrackMap
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.TrackThinning
import com.personaltrack.stats.formatDistance
import com.personaltrack.stats.formatDuration
import com.personaltrack.stats.formatSpeed
import com.personaltrack.ui.common.MapActionsMenu
import com.personaltrack.ui.common.MapMenuItem
import com.personaltrack.ui.common.WaypointDetailSheet
import com.personaltrack.ui.common.mapModeLabelRes
import com.personaltrack.ui.map.WaypointMarkerRenderer
import com.personaltrack.ui.map.WaypointTap
import com.personaltrack.ui.theme.LocalAppDarkTheme
import kotlinx.coroutines.delay
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import kotlin.math.ceil

private enum class EditMode { NONE, SPLIT, CROP }

/** Ordinal/name-based saver: [EditMode] is a plain enum, so [rememberSaveable] needs an explicit saver. */
private val EditModeSaver: Saver<EditMode, String> =
    Saver(
        save = { it.name },
        restore = { EditMode.valueOf(it) },
    )

/**
 * [rememberSaveable] has no built-in [Saver] for a nullable [List]; same pattern as HistoryScreen's
 * `SelectedIdsSaver`, adapted to a nullable, order-preserving list (null means "no waypoint tapped",
 * as opposed to an empty selection — the tap handler only ever assigns a non-empty list, so the
 * null <-> empty-list round trip below is safe).
 */
private val SelectedWaypointIdsSaver: Saver<List<Long>?, Any> =
    listSaver(
        save = { it ?: emptyList() },
        restore = { if (it.isEmpty()) null else it },
    )

/**
 * Map height cap in landscape: a fraction of the available screen height (see [TripDetailScreen]'s
 * [BoxWithConstraints]), so a wide/short layout never lets the map push stats/edit controls off-screen.
 */
private const val MAP_HEIGHT_FRACTION = 0.45f

/** Points above which the map render/preview gets thinned — see [thinnedForPreview]. */
internal const val PREVIEW_POINT_THRESHOLD = 3000

/**
 * Minimum delay between two split/crop preview GeoJSON updates while dragging the slider — same
 * cadence family as [com.personaltrack.map.LiveGradientGate]'s live-refresh gate, applied locally
 * here via a debounced [LaunchedEffect] instead of a shared gate class.
 */
private const val PREVIEW_UPDATE_THROTTLE_MS = 200L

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
    var selectedWaypointIds by rememberSaveable(stateSaver = SelectedWaypointIdsSaver) { mutableStateOf<List<Long>?>(null) }
    val tapTolerancePx = with(LocalDensity.current) { WaypointTap.TAP_TOLERANCE_DP.dp.toPx() }

    // Mapped once per data load instead of on every split/crop slider drag frame (each frame only
    // needs take/drop on this pre-mapped list, not a fresh O(n) re-map — see the throttled preview
    // LaunchedEffect below). Real split/crop indices/timestamps at confirm time still come off the
    // untouched `points` list, unaffected by this.
    val trackPoints = remember(points) { points.toTrackPoints() }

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
    // Always preserves the user's current orientation instead of snapping back to north-up/flat —
    // the 3D toggle is a pure hillshade switch and never moves the camera.
    LaunchedEffect(style, points) {
        val m = map
        if (m != null && points.isNotEmpty()) {
            TrackRenderer.cameraToBounds(
                m,
                points.toTrackPoints(),
                bearing = m.cameraPosition.bearing,
                tilt = m.cameraPosition.tilt,
            )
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
                        points.toTrackPoints().thinnedForPreview(),
                        TrackRenderer.DEFAULT_OVERLAY_COLOR,
                        aboveRoads = tracesAboveRoads,
                    )
                }
            EditMode.SPLIT -> {
                val idx = TripEditMath.clampSplitIndex(TripEditMath.indexForFraction(points.size, splitFraction), points.size)
                SplitPreviewRenderer.show(
                    s,
                    points.take(idx).toTrackPoints().thinnedForPreview(),
                    points.drop(idx).toTrackPoints().thinnedForPreview(),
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
                SplitPreviewRenderer.show(
                    s,
                    removed.toTrackPoints().thinnedForPreview(),
                    kept.toTrackPoints().thinnedForPreview(),
                    aboveRoads = tracesAboveRoads,
                )
            }
        }
        onDispose {}
    }

    // Drives the split/crop preview during a slider drag: only updates the existing sources'
    // GeoJSON data (see SplitPreviewRenderer.update) instead of the full rebuild above, which stays
    // reserved for entering/leaving edit mode or a change in the underlying point data. Reruns on
    // every drag frame (splitFraction/cropStartIndex/cropEndIndex change on each pointer move), so
    // its body is throttled to PREVIEW_UPDATE_THROTTLE_MS: a fast drag cancels+restarts this
    // LaunchedEffect before the delay elapses, so intermediate frames never reach the update call,
    // while the trailing frame (drag pause or release) always survives long enough to fire —
    // bounding the update rate without ever skipping the final, exact selection. take/drop happen on
    // the already-mapped `trackPoints` (see above) instead of re-mapping `points` on every frame.
    var lastPreviewRenderTs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(style, editMode, splitFraction, cropStartIndex, cropEndIndex, tracesAboveRoads) {
        val s = style ?: return@LaunchedEffect
        if (points.isEmpty() || editMode == EditMode.NONE) return@LaunchedEffect
        val elapsedSinceLastRender = System.currentTimeMillis() - lastPreviewRenderTs
        if (elapsedSinceLastRender < PREVIEW_UPDATE_THROTTLE_MS) {
            delay(PREVIEW_UPDATE_THROTTLE_MS - elapsedSinceLastRender)
        }
        lastPreviewRenderTs = System.currentTimeMillis()
        when (editMode) {
            EditMode.SPLIT -> {
                val idx = TripEditMath.clampSplitIndex(TripEditMath.indexForFraction(points.size, splitFraction), points.size)
                SplitPreviewRenderer.update(
                    s,
                    trackPoints.take(idx).thinnedForPreview(),
                    trackPoints.drop(idx).thinnedForPreview(),
                    aboveRoads = tracesAboveRoads,
                )
            }
            EditMode.CROP -> {
                val kept =
                    trackPoints.subList(cropStartIndex, (cropEndIndex + 1).coerceAtMost(trackPoints.size))
                val removed =
                    trackPoints.take(cropStartIndex) + trackPoints.drop((cropEndIndex + 1).coerceAtMost(trackPoints.size))
                SplitPreviewRenderer.update(
                    s,
                    removed.thinnedForPreview(),
                    kept.thinnedForPreview(),
                    aboveRoads = tracesAboveRoads,
                )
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

    // Waypoint pins: same shared renderer as GlobalMapScreen ([WaypointMarkerRenderer]) instead of the
    // native Marker/annotation API, so a waypoint's color/shape/emoji styling shows here too. Always
    // visible on the trip detail — unlike the global map, there's no toggle for this screen.
    LaunchedEffect(style, waypoints) {
        val s = style ?: return@LaunchedEffect
        WaypointMarkerRenderer.addOrUpdate(context, s, waypoints, visible = true)
    }

    // Waypoint tap-to-open: DisposableEffect(map), not onMapReady — onMapReady refires on every style
    // reload (mode/theme switch), which would stack duplicate click listeners (same lesson as
    // GlobalMapScreen's identical effect).
    DisposableEffect(map) {
        val currentMap = map ?: return@DisposableEffect onDispose {}
        val listener =
            MapLibreMap.OnMapClickListener { latLng ->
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

    BoxWithConstraints(modifier.fillMaxSize()) {
        // Map height: 4:3 of the available width when that fits (portrait — visually unchanged from
        // before), capped to MAP_HEIGHT_FRACTION of the screen so a wide/short landscape layout never
        // lets the map push the stats/edit controls below the fold. The map stays OUTSIDE the
        // scrollable column below on purpose: it's an interactive MapLibre view, and a pan-drag inside
        // a scrollable column would fight the column's own drag-to-scroll gesture.
        val mapHeight = (maxWidth / (4f / 3f)).coerceAtMost(maxHeight * MAP_HEIGHT_FRACTION)

        Column(Modifier.fillMaxSize()) {
            DetailTopBar(
                title = trip?.name ?: trip?.let { TripNaming.defaultName(it.startTs) } ?: "",
                onBack = onBack,
                onRename = { showRenameDialog = true },
                onDelete = { showDeleteDialog = true },
                onExport = { trip?.let { exportLauncher.launch(viewModel.suggestedFileName(it)) } },
            )

            Box(Modifier.fillMaxWidth().height(mapHeight)) {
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
                                onClick = {
                                    val m = map
                                    if (m != null && points.isNotEmpty()) {
                                        TrackRenderer.cameraToBounds(m, points.toTrackPoints(), bearing = 0.0, tilt = 0.0)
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

            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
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
                                val idx =
                                    TripEditMath.clampSplitIndex(TripEditMath.indexForFraction(points.size, splitFraction), points.size)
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

    selectedWaypointIds?.let { tappedIds ->
        // Preserves the pre-migration semantics: the sheet navigates the WHOLE trip's waypoints
        // (chevrons walk every waypoint on this trip, not just the ones stacked under the tap), only
        // opening on whichever one was actually tapped first.
        val ids = waypoints.map { it.id }
        val initialIndex = ids.indexOf(tappedIds.first()).coerceAtLeast(0)
        WaypointDetailSheet(
            waypointIds = ids,
            initialIndex = initialIndex,
            container = container,
            onDismiss = { selectedWaypointIds = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailTopBar(
    title: String,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.history_back))
            }
        },
        actions = {
            IconButton(onClick = onRename) { Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.history_rename)) }
            IconButton(onClick = onExport) {
                Icon(Icons.Filled.FileDownload, contentDescription = stringResource(R.string.history_export_gpx))
            }
            IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.history_delete)) }
        },
    )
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
        val splitDesc = stringResource(R.string.history_split_slider_desc)
        Slider(
            value = fraction,
            onValueChange = onFractionChange,
            modifier = Modifier.semantics { contentDescription = splitDesc },
        )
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
        val cropDesc = stringResource(R.string.history_crop_slider_desc)
        RangeSlider(
            value = range,
            onValueChange = onRangeChange,
            valueRange = valueRange,
            modifier = Modifier.semantics { contentDescription = cropDesc },
        )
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

private fun List<TrackPointEntity>.toTrackPoints(): List<TrackRenderer.TrackPoint> =
    map {
        TrackRenderer.TrackPoint(it.lat, it.lon, it.segment, it.ts, it.speedMps, it.altitude)
    }

/**
 * Thins [this] for what actually reaches the map's GeoJSON layer: the plain track render and the
 * live split/crop preview (rebuilt on entering edit mode, then updated on every slider drag frame —
 * the only map-render path in the app with no point-count guard). Reuses [TrackThinning]'s
 * per-segment uniform stride, the same technique [com.personaltrack.map.SpeedTrackCalculator] and
 * [com.personaltrack.map.AltitudeTrackCalculator] already apply above their own thresholds, so
 * segment boundaries and endpoints always survive. Split/crop INDICES (see [TripEditMath]) and the
 * timestamps used at confirm time are computed separately, straight off the full, untouched point
 * list — only the rendered preview is thinned, never the operation itself.
 */
internal fun List<TrackRenderer.TrackPoint>.thinnedForPreview(threshold: Int = PREVIEW_POINT_THRESHOLD): List<TrackRenderer.TrackPoint> {
    if (size <= threshold) return this
    val stride = ceil(size.toDouble() / threshold).toInt().coerceAtLeast(2)
    return TrackThinning.thin(this, stride)
}
