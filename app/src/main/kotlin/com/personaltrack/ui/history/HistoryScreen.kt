package com.personaltrack.ui.history

import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.stats.formatDistance
import com.personaltrack.stats.formatDuration

/**
 * Trip history (must-haves #3-split, #7, #10): a date-descending list of completed trips with
 * GPX import, and a detail view (rename/delete/export/split/crop) reachable by tapping an item.
 * List <-> detail navigation is local state on purpose — no [androidx.navigation.NavController]
 * is involved, so this screen is a single, self-contained destination in the app's bottom nav.
 */
@Composable
fun HistoryScreen(container: AppContainer) {
    val application = LocalContext.current.applicationContext as Application
    val viewModel: HistoryViewModel = viewModel(factory = HistoryViewModel.factory(application, container))
    val trips by viewModel.trips.collectAsStateWithLifecycle()
    var selectedTripId by rememberSaveable { mutableStateOf<Long?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { message -> snackbarHostState.showSnackbar(message) }
    }

    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importGpx)
        }

    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        val currentTripId = selectedTripId
        if (currentTripId == null) {
            HistoryListScreen(
                trips = trips,
                onOpenTrip = { selectedTripId = it },
                onImportClick = { importLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.padding(padding),
            )
        } else {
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

@Composable
private fun HistoryListScreen(
    trips: List<TripEntity>,
    onOpenTrip: (Long) -> Unit,
    onImportClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.history_title), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onImportClick) {
                Icon(Icons.Filled.FileUpload, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.history_import_gpx))
            }
        }
        if (trips.isEmpty()) {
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
                items(trips, key = { it.id }) { trip ->
                    TripListItem(trip, onClick = { onOpenTrip(trip.id) })
                }
            }
        }
    }
}

@Composable
private fun TripListItem(
    trip: TripEntity,
    onClick: () -> Unit,
) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp).semantics(mergeDescendants = true) {}) {
            Text(trip.name ?: TripNaming.defaultName(trip.startTs), style = MaterialTheme.typography.titleMedium)
            Text(
                text = TripNaming.defaultName(trip.startTs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.padding(top = 4.dp))
            Text(
                text = "${formatDistance(trip.distanceMeters)} · ${formatDuration((trip.endTs ?: trip.startTs) - trip.startTs)}",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
