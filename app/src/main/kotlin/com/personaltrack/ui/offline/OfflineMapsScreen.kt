package com.personaltrack.ui.offline

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.map.MapStyles
import com.personaltrack.map.bounds
import com.personaltrack.ui.common.rememberAppLocale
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
                container = container,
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
    onAdd: () -> Unit,
    onBack: () -> Unit,
) {
    val areas by viewModel.areas.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<OfflineAreaUi?>(null) }
    var pendingAddTerrain by remember { mutableStateOf<OfflineAreaEntity?>(null) }
    val locale = rememberAppLocale()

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
        DeleteAreaDialog(
            area = area,
            locale = locale,
            onConfirm = {
                viewModel.delete(area.entity.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    pendingAddTerrain?.let { entity ->
        AddTerrainDialog(
            entity = entity,
            locale = locale,
            onConfirm = {
                viewModel.addTerrain(entity.id)
                pendingAddTerrain = null
            },
            onDismiss = { pendingAddTerrain = null },
        )
    }
}
