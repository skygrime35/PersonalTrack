package com.personaltrack.ui.history

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.ui.common.rememberMeasureFormatter

/** [rememberSaveable] has no built-in [Saver] for [Set]; stores the selection as a plain [List] instead. */
private val SelectedIdsSaver: Saver<Set<Long>, Any> =
    listSaver(
        save = { it.toList() },
        restore = { it.toSet() },
    )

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
    var selectedIds by rememberSaveable(stateSaver = SelectedIdsSaver) { mutableStateOf(emptySet<Long>()) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    val selectionActive = selectedIds.isNotEmpty()

    // Drops ids no longer present in `trips` from the selection — the only way that happens is a
    // merge started from this same selection deleting its source trips (see the class doc above);
    // without this, a stale id lingers in `selectedIds` (surviving here via rememberSaveable across
    // the MergePreviewScreen round trip) and keeps selection mode showing a wrong count. Nothing to
    // reconcile outside selection mode — skips building the full-list HashSet on every `trips`
    // change (GPX import, a trip completing, ...) while selectedIds is empty, the common case.
    LaunchedEffect(trips) {
        if (selectedIds.isEmpty()) return@LaunchedEffect
        val liveIds = trips.mapTo(HashSet()) { it.id }
        if (selectedIds.any { it !in liveIds }) selectedIds = selectedIds.intersect(liveIds)
    }

    // Stable (built once, never rebuilt): read `selectedIds` live at invocation time instead of
    // closing over the `selectionActive` snapshot, so `items(trips)` below can hand every row the
    // same callback reference — was a fresh closure allocated per row on every recomposition.
    val onTripClick =
        remember {
            { id: Long ->
                if (selectedIds.isNotEmpty()) {
                    selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                } else {
                    onOpenTrip(id)
                }
            }
        }
    val onTripLongClick = remember { { id: Long -> if (selectedIds.isEmpty()) selectedIds = setOf(id) } }

    BackHandler(enabled = selectionActive) { selectedIds = emptySet() }

    Column(modifier.fillMaxSize()) {
        if (selectionActive) {
            SelectionTopBar(
                count = selectedIds.size,
                onCancel = { selectedIds = emptySet() },
                onMergeClick = { onOpenMergePreview(selectedIds) },
                onDeleteClick = { showDeleteDialog = true },
            )
        } else {
            TopAppBar(
                title = { Text(stringResource(R.string.history_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.history_back))
                    }
                },
                actions = {
                    TextButton(onClick = onImportClick) {
                        Icon(Icons.Filled.FileUpload, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.history_import_gpx))
                    }
                },
            )
        }
        if (trips.isEmpty() && recordingTrip == null) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.history_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (recordingTrip != null) {
                    item(key = "recording") {
                        RecordingNowCard(
                            trip = recordingTrip,
                            distanceMeters = recordingDistanceMeters,
                            elapsedMillis = recordingElapsedMillis,
                            onClick = onOpenRecord,
                        )
                    }
                }
                items(trips, key = { it.id }) { trip ->
                    TripListItem(
                        trip = trip,
                        selected = trip.id in selectedIds,
                        selectionActive = selectionActive,
                        onClick = onTripClick,
                        onLongClick = onTripLongClick,
                    )
                }
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = {
                Text(
                    pluralStringResource(
                        R.plurals.history_delete_selected_dialog_title,
                        selectedIds.size,
                        selectedIds.size,
                    ),
                )
            },
            text = { Text(stringResource(R.string.history_delete_selected_dialog_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    onDeleteTrips(selectedIds) { selectedIds = emptySet() }
                }) { Text(stringResource(R.string.history_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text(stringResource(R.string.history_cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionTopBar(
    count: Int,
    onCancel: () -> Unit,
    onMergeClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    TopAppBar(
        title = { Text(pluralStringResource(R.plurals.history_selected_count, count, count)) },
        navigationIcon = {
            IconButton(onClick = onCancel) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.history_selection_cancel))
            }
        },
        actions = {
            IconButton(onClick = onMergeClick, enabled = count >= 2) {
                Icon(Icons.Filled.CallMerge, contentDescription = stringResource(R.string.history_merge))
            }
            IconButton(onClick = onDeleteClick) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.history_delete))
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TripListItem(
    trip: TripEntity,
    selected: Boolean,
    selectionActive: Boolean,
    onClick: (Long) -> Unit,
    onLongClick: (Long) -> Unit,
) {
    val fmt = rememberMeasureFormatter()
    Card(
        modifier =
            Modifier.fillMaxWidth().combinedClickable(onClick = { onClick(trip.id) }, onLongClick = { onLongClick(trip.id) }),
        colors =
            if (selected) {
                CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            } else {
                CardDefaults.cardColors()
            },
    ) {
        Row(
            modifier =
                Modifier.padding(16.dp).semantics(mergeDescendants = true) {
                    if (selectionActive) this.selected = selected
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionActive) {
                Icon(
                    imageVector = if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
            }
            Column {
                Text(trip.name ?: TripNaming.defaultName(trip.startTs), style = MaterialTheme.typography.titleMedium)
                Text(
                    text = TripNaming.defaultName(trip.startTs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.padding(top = 4.dp))
                Text(
                    text = "${fmt.distance(trip.distanceMeters)} · ${fmt.duration((trip.endTs ?: trip.startTs) - trip.startTs)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/**
 * Live card for the trip currently RECORDING (feature: in-progress recordings surfaced in
 * History): no long-press, no selection checkbox even while selection mode is active elsewhere —
 * this trip is never a selection candidate, only a shortcut back to the Record screen.
 */
@Composable
private fun RecordingNowCard(
    trip: TripEntity,
    distanceMeters: Double,
    elapsedMillis: Long,
    onClick: () -> Unit,
) {
    val fmt = rememberMeasureFormatter()
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier =
                    Modifier.size(10.dp)
                        .background(MaterialTheme.colorScheme.error, CircleShape),
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = stringResource(R.string.history_recording_now),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    text = trip.name ?: TripNaming.defaultName(trip.startTs),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.padding(top = 4.dp))
                Text(
                    text = "${fmt.distance(distanceMeters)} · ${fmt.duration(elapsedMillis)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
