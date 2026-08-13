package com.personaltrack.ui.offline

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.data.db.OfflineAreaState
import com.personaltrack.map.DownloadProgress
import com.personaltrack.map.GeoBounds
import com.personaltrack.map.MapStyles
import com.personaltrack.map.TileEstimate
import com.personaltrack.map.corridor.CorridorProgress
import com.personaltrack.map.dem.DemSpec
import com.personaltrack.ui.theme.LocalAppDarkTheme

/** Local, in-screen navigation (must-have #4): no destination here needs a back-stack entry of its own. */
private sealed interface OfflineRoute {
    data object AreaList : OfflineRoute

    data object AddChoice : OfflineRoute

    data object AddPacks : OfflineRoute

    data object AddCustom : OfflineRoute
}

/** Saves [OfflineRoute] by name so the in-progress wizard step survives configuration changes. */
private val OfflineRouteSaver: Saver<OfflineRoute, String> =
    Saver(
        save = { route ->
            when (route) {
                OfflineRoute.AreaList -> "AreaList"
                OfflineRoute.AddChoice -> "AddChoice"
                OfflineRoute.AddPacks -> "AddPacks"
                OfflineRoute.AddCustom -> "AddCustom"
            }
        },
        restore = { value ->
            when (value) {
                "AddChoice" -> OfflineRoute.AddChoice
                "AddPacks" -> OfflineRoute.AddPacks
                "AddCustom" -> OfflineRoute.AddCustom
                else -> OfflineRoute.AreaList
            }
        },
    )

@Composable
fun OfflineMapsScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val viewModel: OfflineMapsViewModel =
        viewModel(
            factory =
                viewModelFactory {
                    initializer {
                        OfflineMapsViewModel(
                            container.offlineContentManager,
                            container.offlineAreaDao,
                        )
                    }
                },
        )
    val styleUrl = MapStyles.forTheme(LocalAppDarkTheme.current)
    val corridorProgress by container.corridorPrefetchManager.progress.collectAsStateWithLifecycle()
    var route by rememberSaveable(stateSaver = OfflineRouteSaver) { mutableStateOf<OfflineRoute>(OfflineRoute.AreaList) }

    BackHandler(enabled = route != OfflineRoute.AreaList) {
        route =
            when (route) {
                OfflineRoute.AreaList -> OfflineRoute.AreaList
                OfflineRoute.AddChoice -> OfflineRoute.AreaList
                OfflineRoute.AddPacks -> OfflineRoute.AddChoice
                OfflineRoute.AddCustom -> OfflineRoute.AddChoice
            }
    }

    when (route) {
        OfflineRoute.AreaList ->
            OfflineAreaListScreen(
                viewModel = viewModel,
                styleUrl = styleUrl,
                corridorProgress = corridorProgress,
                onAdd = { route = OfflineRoute.AddChoice },
                onBack = onBack,
            )
        OfflineRoute.AddChoice ->
            AddOfflineAreaChoiceScreen(
                onBack = { route = OfflineRoute.AreaList },
                onPickPacks = { route = OfflineRoute.AddPacks },
                onPickCustom = { route = OfflineRoute.AddCustom },
            )
        OfflineRoute.AddPacks ->
            AddPacksScreen(
                styleUrl = styleUrl,
                onBack = { route = OfflineRoute.AddChoice },
                onDownload = { name, kind, bounds, minZoom, maxZoom, selection ->
                    viewModel.startDownload(name, kind, bounds, minZoom, maxZoom, styleUrl, selection)
                    route = OfflineRoute.AreaList
                },
            )
        OfflineRoute.AddCustom ->
            AddCustomAreaScreen(
                onBack = { route = OfflineRoute.AddChoice },
                onDownload = { name, bounds, minZoom, maxZoom, selection ->
                    viewModel.startDownload(name, OfflineAreaKind.CUSTOM, bounds, minZoom, maxZoom, styleUrl, selection)
                    route = OfflineRoute.AreaList
                },
            )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OfflineAreaListScreen(
    viewModel: OfflineMapsViewModel,
    styleUrl: String,
    corridorProgress: CorridorProgress,
    onAdd: () -> Unit,
    onBack: () -> Unit,
) {
    val areas by viewModel.areas.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<OfflineAreaUi?>(null) }
    var pendingAddTerrain by remember { mutableStateOf<OfflineAreaEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.offline_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.offline_back))
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.offline_add))
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // Informative only — no action here, all corridor controls live in Settings → 3D map downloads.
            Text(
                stringResource(
                    R.string.settings_3d_downloads_corridor_status,
                    corridorProgress.queuedCount,
                    formatBytes(corridorProgress.totalReadyBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (areas.isEmpty()) {
                EmptyOfflineAreas(Modifier.weight(1f))
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(areas, key = { it.entity.id }) { area ->
                        OfflineAreaCard(
                            area = area,
                            onRetryBase = { viewModel.retryBase(area.entity.id, styleUrl) },
                            onRetryTerrain = { viewModel.retryTerrain(area.entity.id) },
                            onAddTerrainRequest = { pendingAddTerrain = area.entity },
                            onDelete = { pendingDelete = area },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { area ->
        val entity = area.entity
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.offline_delete_confirm_title)) },
            text = { Text(stringResource(R.string.offline_delete_confirm_body, entity.name, formatBytes(area.totalSizeBytes))) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(entity.id)
                    pendingDelete = null
                }) { Text(stringResource(R.string.offline_delete)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.offline_cancel)) } },
        )
    }

    pendingAddTerrain?.let { entity ->
        val bounds = GeoBounds(entity.minLat, entity.minLon, entity.maxLat, entity.maxLon)
        val estimate = remember(entity.id) { DemSpec.estimate(bounds, entity.maxZoom) }
        AlertDialog(
            onDismissRequest = { pendingAddTerrain = null },
            title = { Text(stringResource(R.string.offline_add_terrain_confirm_title)) },
            text = {
                Text(
                    when (estimate) {
                        is TileEstimate.Ok ->
                            stringResource(
                                R.string.offline_add_terrain_confirm_body,
                                estimate.tileCount.toString(),
                                formatBytes(estimate.sizeBytes),
                                entity.name,
                            )
                        is TileEstimate.TooLarge -> stringResource(R.string.offline_add_terrain_too_large)
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = estimate is TileEstimate.Ok,
                    onClick = {
                        viewModel.addTerrain(entity.id)
                        pendingAddTerrain = null
                    },
                ) { Text(stringResource(R.string.offline_add_terrain)) }
            },
            dismissButton = { TextButton(onClick = { pendingAddTerrain = null }) { Text(stringResource(R.string.offline_cancel)) } },
        )
    }
}

@Composable
private fun EmptyOfflineAreas(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Filled.Public,
                contentDescription = null,
                modifier = Modifier.height(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.offline_empty_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.offline_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OfflineAreaCard(
    area: OfflineAreaUi,
    onRetryBase: () -> Unit,
    onRetryTerrain: () -> Unit,
    onAddTerrainRequest: () -> Unit,
    onDelete: () -> Unit,
) {
    val entity = area.entity
    Card(colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    Text(entity.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(
                            if (entity.kind == OfflineAreaKind.PACK) R.string.offline_kind_pack else R.string.offline_kind_custom,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.offline_delete))
                }
            }
            Spacer(Modifier.height(8.dp))
            when (area.displayState) {
                OfflineAreaState.READY -> {
                    Text(
                        "${stringResource(R.string.offline_state_ready)} · ${formatBytes(area.totalSizeBytes)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (entity.includeTerrain) {
                        Text(
                            stringResource(R.string.offline_terrain_ready, formatBytes(entity.terrainSizeBytes)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val bounds = GeoBounds(entity.minLat, entity.minLon, entity.maxLat, entity.maxLon)
                        val terrainEstimate = remember(entity.id, entity.maxZoom) { DemSpec.estimate(bounds, entity.maxZoom) }
                        if (terrainEstimate is TileEstimate.Ok) {
                            TextButton(onClick = onAddTerrainRequest) { Text(stringResource(R.string.offline_add_terrain)) }
                        } else {
                            Text(
                                stringResource(R.string.offline_add_terrain_too_large),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
                else -> {
                    if (area.displayState == OfflineAreaState.DOWNLOADING) {
                        Text(stringResource(R.string.offline_state_downloading), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(4.dp))
                        val fraction = area.aggregateFraction
                        val progressModifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics {
                                    liveRegion = LiveRegionMode.Polite
                                    if (fraction != null) {
                                        stateDescription = "${(fraction * 100).toInt()}%"
                                    }
                                }
                        if (fraction != null) {
                            LinearProgressIndicator(progress = { fraction }, modifier = progressModifier)
                        } else {
                            LinearProgressIndicator(modifier = progressModifier)
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    if (entity.includeBaseMap) {
                        ContentStatusLine(
                            labelRes = R.string.offline_content_map,
                            state = entity.state,
                            progress = area.baseProgress,
                            onRetry = onRetryBase,
                        )
                    }
                    if (entity.includeTerrain) {
                        entity.terrainState?.let { terrainState ->
                            ContentStatusLine(
                                labelRes = R.string.offline_content_terrain,
                                state = terrainState,
                                progress = area.terrainProgress,
                                onRetry = onRetryTerrain,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One content's (map or terrain) own status line — its progress while downloading, or its own Retry when FAILED. */
@Composable
private fun ContentStatusLine(
    labelRes: Int,
    state: OfflineAreaState,
    progress: DownloadProgress?,
    onRetry: () -> Unit,
) {
    val label = stringResource(labelRes)
    when (state) {
        OfflineAreaState.DOWNLOADING -> {
            val fraction = progress?.let { if (it.total <= 0) null else (it.completed.toFloat() / it.total.toFloat()).coerceIn(0f, 1f) }
            Text(
                if (fraction != null) {
                    stringResource(R.string.offline_content_downloading_progress, label, (fraction * 100).toInt())
                } else {
                    stringResource(R.string.offline_content_downloading, label)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OfflineAreaState.READY ->
            Text(
                stringResource(R.string.offline_content_ready, label),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        OfflineAreaState.FAILED ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    stringResource(R.string.offline_content_failed, label),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onRetry) { Text(stringResource(R.string.offline_retry)) }
            }
    }
}
