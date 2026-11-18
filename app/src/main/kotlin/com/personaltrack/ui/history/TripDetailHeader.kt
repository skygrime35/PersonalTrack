package com.personaltrack.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.TrackMap
import com.personaltrack.ui.common.MapActionsMenu
import com.personaltrack.ui.common.MapMenuItem
import com.personaltrack.ui.common.TrackMapState
import com.personaltrack.ui.common.mapModeLabelRes
import com.personaltrack.ui.common.rememberMeasureFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailTopBar(
    title: String,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
    onFieldExport: (() -> Unit)? = null,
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
            onFieldExport?.let {
                IconButton(onClick = it) { Icon(Icons.Filled.Science, contentDescription = stringResource(R.string.field_lab_export_trip)) }
            }
            IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.history_delete)) }
        },
    )
}

@Composable
internal fun TripStatsRow(trip: TripEntity) {
    val fmt = rememberMeasureFormatter()
    val totalDuration = (trip.endTs ?: trip.startTs) - trip.startTs
    val avgSpeed = if (trip.movingTimeMillis > 0) trip.distanceMeters / (trip.movingTimeMillis / 1000.0) else 0.0
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        StatItem(stringResource(R.string.history_distance_label), fmt.distance(trip.distanceMeters))
        StatItem(stringResource(R.string.history_duration_label), fmt.duration(totalDuration))
        StatItem(stringResource(R.string.history_moving_time_label), fmt.duration(trip.movingTimeMillis))
        StatItem(stringResource(R.string.history_avg_speed_label), fmt.speed(avgSpeed))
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

/**
 * Map area of the trip detail: [TrackMap] plus the actions FAB. Kept outside the screen's scrollable column
 * on purpose (see [TripDetailScreen]). The callbacks go through [rememberUpdatedState] because the menu items
 * list is memoized and must never call a stale lambda.
 */
@Composable
internal fun TripMapBox(
    mapHeight: Dp,
    mapMode: MapMode,
    trackMapState: TrackMapState,
    onResetView: () -> Unit,
    onCycleMapMode: () -> Unit,
) {
    val currentOnResetView by rememberUpdatedState(onResetView)
    val currentOnCycleMapMode by rememberUpdatedState(onCycleMapMode)
    Box(Modifier.fillMaxWidth().height(mapHeight)) {
        TrackMap(
            mapMode = mapMode,
            // See TrackMap's onStyleLoading doc: drops the stale Style before a mode-triggered
            // reload starts so the effects below (already `style ?: return@...` guarded) don't
            // race to mutate an instance MapLibre has already superseded.
            onStyleLoading = trackMapState.onStyleLoading,
            onMapReady = trackMapState.onMapReady,
        )

        val currentMapModeLabel = stringResource(mapModeLabelRes(mapMode))
        val resetViewLabel = stringResource(R.string.map3d_reset_view)
        val mapModeMenuLabel = stringResource(R.string.global_map_menu_map_mode, currentMapModeLabel)
        // Remembered so the items list (and its onClick closures) isn't rebuilt on every
        // unrelated recomposition — only when one of the values its content actually depends
        // on changes. Deliberately NOT keyed on `points`/`trackPoints` (a `remember` key change
        // is checked via `List.equals()`, an O(n) walk on every recomposition just to decide
        // whether to rebuild — the exact cost class this memoization exists to avoid): `map`
        // and `points` are instead read live inside the click handler (property-delegate reads
        // resolve at invocation time, not at closure-creation time), so a map that finishes
        // loading — or a points list that changes — after this list was last built is never
        // stale, without needing either as a key.
        val mapActionsItems =
            remember(currentMapModeLabel, resetViewLabel, mapModeMenuLabel) {
                listOf(
                    MapMenuItem(
                        icon = Icons.Filled.RestartAlt,
                        label = resetViewLabel,
                        onClick = { currentOnResetView() },
                    ),
                    MapMenuItem(
                        icon = Icons.Filled.Map,
                        label = mapModeMenuLabel,
                        stateDescription = currentMapModeLabel,
                        onClick = { currentOnCycleMapMode() },
                    ),
                )
            }
        MapActionsMenu(
            modifier = Modifier.fillMaxSize(),
            fabModifier = Modifier.padding(8.dp),
            items = mapActionsItems,
        )
    }
}
