package com.personaltrack.ui.history

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoints
import com.personaltrack.ui.common.TrackMapState
import com.personaltrack.ui.common.WaypointDetailSheet
import com.personaltrack.ui.common.WaypointSelectionSaver
import com.personaltrack.ui.common.rememberTrackMapState
import com.personaltrack.ui.fieldlab.rememberFieldTripExport

/**
 * Map height cap in landscape: a fraction of the available screen height (see [TripDetailScreen]'s
 * [BoxWithConstraints]), so a wide/short layout never lets the map push stats/edit controls off-screen.
 */
private const val MAP_HEIGHT_FRACTION = 0.45f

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
    val trip by viewModel.observeTrip(tripId).collectAsStateWithLifecycle(initialValue = null)
    val points by viewModel.observePoints(tripId).collectAsStateWithLifecycle(initialValue = emptyList())
    val waypoints by viewModel.observeWaypoints(tripId).collectAsStateWithLifecycle(initialValue = emptyList())
    val mapSettings = rememberTripMapSettings(viewModel, container)

    val trackMapState = rememberTrackMapState()
    var selectedWaypointIds by rememberSaveable(stateSaver = WaypointSelectionSaver) { mutableStateOf<List<Long>?>(null) }

    // Mapped once per data load instead of on every split/crop slider drag frame (each frame only
    // needs take/drop on this pre-mapped list, not a fresh O(n) re-map — see the throttled preview
    // LaunchedEffect in TripPreviewDragEffect). Real split/crop indices/timestamps at confirm time
    // still come off the untouched `points` list, unaffected by this.
    val trackPoints = remember(points) { points.toTrackPoints() }

    val edit = rememberTripEditState(points)
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }

    // Computed once per (points.size, splitFraction) pair instead of at each of the three call sites
    // (full-render effect, throttled drag-preview effect, split confirm) re-deriving the same
    // clamped index from scratch.
    val splitIndex = remember(points.size, edit.splitFraction) { edit.splitIndexFor(points.size) }

    BackHandler(enabled = true) {
        if (edit.editMode != EditMode.NONE) edit.editMode = EditMode.NONE else onBack()
    }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
            uri?.let { viewModel.exportGpx(tripId, it) }
        }

    TripMapEffects(trackMapState, points, trackPoints, waypoints, edit, splitIndex, mapSettings) { ids -> selectedWaypointIds = ids }

    TripDetailLayout(
        modifier = modifier,
        tripId = tripId,
        viewModel = viewModel,
        trip = trip,
        points = points,
        mapMode = mapSettings.mapMode,
        trackMapState = trackMapState,
        edit = edit,
        splitIndex = splitIndex,
        onBack = onBack,
        onRename = { showRenameDialog = true },
        onDelete = { showDeleteDialog = true },
        onExport = { trip?.let { exportLauncher.launch(viewModel.suggestedFileName(it)) } },
        onFieldExport = rememberFieldTripExport(container, tripId),
    )

    TripDetailOverlays(
        tripId = tripId,
        viewModel = viewModel,
        container = container,
        tripName = trip?.name,
        waypoints = waypoints,
        showRenameDialog = showRenameDialog,
        showDeleteDialog = showDeleteDialog,
        selectedWaypointIds = selectedWaypointIds,
        onCloseRename = { showRenameDialog = false },
        onCloseDelete = { showDeleteDialog = false },
        onCloseWaypoint = { selectedWaypointIds = null },
        onDeleted = onDeleted,
    )
}

@Composable
private fun TripDetailOverlays(
    tripId: Long,
    viewModel: HistoryViewModel,
    container: AppContainer,
    tripName: String?,
    waypoints: List<WaypointEntity>,
    showRenameDialog: Boolean,
    showDeleteDialog: Boolean,
    selectedWaypointIds: List<Long>?,
    onCloseRename: () -> Unit,
    onCloseDelete: () -> Unit,
    onCloseWaypoint: () -> Unit,
    onDeleted: () -> Unit,
) {
    if (showRenameDialog) {
        RenameDialog(
            initialName = tripName ?: "",
            onDismiss = onCloseRename,
            onConfirm = { newName ->
                viewModel.rename(tripId, newName)
                onCloseRename()
            },
        )
    }

    if (showDeleteDialog) {
        DeleteTripDialog(
            onDismiss = onCloseDelete,
            onConfirm = {
                onCloseDelete()
                viewModel.delete(tripId, onDeleted)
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
            onDismiss = onCloseWaypoint,
        )
    }
}

@Composable
private fun TripDetailLayout(
    modifier: Modifier,
    tripId: Long,
    viewModel: HistoryViewModel,
    trip: TripEntity?,
    points: List<TrackPointEntity>,
    mapMode: MapMode,
    trackMapState: TrackMapState,
    edit: TripEditState,
    splitIndex: Int,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
    onFieldExport: (() -> Unit)?,
) {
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
                onRename = onRename,
                onDelete = onDelete,
                onExport = onExport,
                onFieldExport = onFieldExport,
            )

            TripMapBox(
                mapHeight = mapHeight,
                mapMode = mapMode,
                trackMapState = trackMapState,
                onResetView = {
                    // Live reads at invocation time: a map that finished loading after composition is never stale.
                    val m = trackMapState.mapState.value
                    if (m != null && points.isNotEmpty()) {
                        TrackRenderer.cameraToBounds(m, points.toTrackPoints(), bearing = 0.0, tilt = 0.0)
                    }
                },
                onCycleMapMode = { viewModel.cycleMapMode() },
            )

            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                trip?.let { TripStatsRow(it) }

                EditActionsRow(
                    editMode = edit.editMode,
                    canEdit = points.size >= 2,
                    onSelectMode = { mode -> edit.editMode = if (edit.editMode == mode) EditMode.NONE else mode },
                )

                TripEditControls(
                    edit = edit,
                    points = points,
                    splitIndex = splitIndex,
                    onSplit = { atTs, onDone -> viewModel.split(tripId, atTs, onDone) },
                    onCrop = { startTs, endTs, onDone -> viewModel.cropRange(tripId, startTs, endTs, onDone) },
                )
            }
        }
    }
}
