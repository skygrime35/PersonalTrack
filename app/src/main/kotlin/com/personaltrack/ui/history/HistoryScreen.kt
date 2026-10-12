package com.personaltrack.ui.history

import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TripEntity
import com.personaltrack.recording.RecordingStatus

/**
 * Trip history (must-haves #3-split, #7, #10): a date-descending list of completed trips with
 * GPX import, and a detail view (rename/delete/export/split/crop) reachable by tapping an item.
 * List <-> detail navigation is local state on purpose — no [androidx.navigation.NavController]
 * is involved, so this screen is a single, self-contained destination in the app's bottom nav.
 */
@Composable
fun HistoryScreen(
    container: AppContainer,
    onOpenRecord: () -> Unit,
    onBack: () -> Unit,
) {
    val application = LocalContext.current.applicationContext as Application
    val viewModel: HistoryViewModel = viewModel(factory = HistoryViewModel.factory(application, container))
    val trips by viewModel.trips.collectAsStateWithLifecycle()
    val activeTrip by viewModel.activeTrip.collectAsStateWithLifecycle()
    val snapshot by container.recordingController.state.collectAsStateWithLifecycle()
    val mergePreview by viewModel.mergePreview.collectAsStateWithLifecycle()
    var selectedTripId by rememberSaveable { mutableStateOf<Long?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { message -> snackbarHostState.showSnackbar(message) }
    }

    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importGpx)
        }

    Scaffold(
        // Top status-bar inset is left to each destination's own TopAppBar (list, selection, and
        // detail all supply one — see HistoryListScreen/SelectionTopBar/DetailTopBar) so it is
        // applied exactly once. Reserving it here too stacked with the TopAppBar's own inset,
        // pushing titles ~2x the status-bar height below the top of the screen — same lesson as
        // MainActivity's shell Scaffold.
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val currentTripId = selectedTripId
        val preview = mergePreview
        when {
            preview != null ->
                MergePreviewScreen(
                    preview = preview,
                    container = container,
                    onBack = viewModel::closeMergePreview,
                    onMerge = {
                        val ids = preview.trips.map { it.id }.toSet()
                        viewModel.mergeTrips(ids) { viewModel.closeMergePreview() }
                    },
                    modifier = Modifier.padding(padding),
                )
            currentTripId == null -> {
                val recordingTrip = activeTrip?.takeIf { snapshot.status == RecordingStatus.RECORDING }
                HistoryListScreen(
                    trips = trips,
                    recordingTrip = recordingTrip,
                    recordingDistanceMeters = snapshot.distanceMeters,
                    recordingElapsedMillis = snapshot.elapsedMillis,
                    onOpenRecord = onOpenRecord,
                    onOpenTrip = { selectedTripId = it },
                    onImportClick = { importLauncher.launch(arrayOf("*/*")) },
                    onDeleteTrips = viewModel::deleteTrips,
                    onOpenMergePreview = viewModel::openMergePreview,
                    onBack = onBack,
                    modifier = Modifier.padding(padding),
                )
            }
            else ->
                TripDetailScreen(
                    tripId = currentTripId,
                    viewModel = viewModel,
                    container = container,
                    onBack = { selectedTripId = null },
                    onDeleted = { selectedTripId = null },
                    modifier = Modifier.padding(padding),
                )
        }
    }
}

/**
 * The trip list, plus its own multi-select mode (long-press a card to enter it): a contextual
 * header replaces the title/import row, tapping toggles membership instead of opening the trip.
 * The header's Delete action still dispatches to [onDeleteTrips] behind a confirmation dialog;
 * Merge instead opens [MergePreviewScreen] via [onOpenMergePreview] — [HistoryScreen] owns that
 * screen switch, mirroring how it owns the list <-> detail switch. Selection itself stays local to
 * this composable — it never needs to survive a switch to the detail screen, since opening a trip
 * is itself disabled while selecting — and outlives a merge-preview round trip via
 * [rememberSaveable], which is why the cleanup effect below exists: a successful merge deletes the
 * source trips out from under a selection this composable never sees change.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryListScreen(
    trips: List<TripEntity>,
    recordingTrip: TripEntity?,
    recordingDistanceMeters: Double,
    recordingElapsedMillis: Long,
    onOpenRecord: () -> Unit,
    onOpenTrip: (Long) -> Unit,
    onImportClick: () -> Unit,
    onDeleteTrips: (Set<Long>, () -> Unit) -> Unit,
    onOpenMergePreview: (Set<Long>) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selection = rememberTripSelection(trips, onOpenTrip)
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    val selectionActive = selection.active

    Column(modifier.fillMaxSize()) {
        HistoryHeader(
            selectionActive = selectionActive,
            selectedCount = selection.ids.size,
            onCancelSelection = { selection.clear() },
            onMergeClick = { onOpenMergePreview(selection.ids) },
            onDeleteClick = { showDeleteDialog = true },
            onBack = onBack,
            onImportClick = onImportClick,
        )
        if (trips.isEmpty() && recordingTrip == null) {
            HistoryEmptyState()
        } else {
            HistoryTripList(
                trips = trips,
                recordingTrip = recordingTrip,
                recordingDistanceMeters = recordingDistanceMeters,
                recordingElapsedMillis = recordingElapsedMillis,
                selectedIds = selection.ids,
                selectionActive = selectionActive,
                onOpenRecord = onOpenRecord,
                onTripClick = selection.onTripClick,
                onTripLongClick = selection.onTripLongClick,
            )
        }
    }

    if (showDeleteDialog) {
        DeleteSelectedDialog(
            count = selection.ids.size,
            onConfirm = {
                showDeleteDialog = false
                onDeleteTrips(selection.ids) { selection.clear() }
            },
            onDismiss = { showDeleteDialog = false },
        )
    }
}
