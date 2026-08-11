package com.personaltrack.ui.offline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.map.GeoBounds
import com.personaltrack.map.MapPack
import com.personaltrack.map.OfflineAreaManager
import com.personaltrack.map.PredefinedPacks
import com.personaltrack.map.TileEstimate

/** First step of "Add" (must-have #4): choose between a predefined pack and a custom framed area. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddOfflineAreaChoiceScreen(
    onBack: () -> Unit,
    onPickPacks: () -> Unit,
    onPickCustom: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.offline_add_choice_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.offline_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ChoiceCard(
                icon = Icons.Filled.Layers,
                title = stringResource(R.string.offline_add_packs),
                subtitle = stringResource(R.string.offline_add_packs_desc),
                onClick = onPickPacks,
            )
            ChoiceCard(
                icon = Icons.Filled.Map,
                title = stringResource(R.string.offline_add_custom),
                subtitle = stringResource(R.string.offline_add_custom_desc),
                onClick = onPickCustom,
            )
        }
    }
}

@Composable
private fun ChoiceCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClickLabel = title, role = Role.Button, onClick = onClick)) {
        Row(Modifier.padding(16.dp)) {
            Icon(icon, contentDescription = null)
            Column(Modifier.padding(start = 16.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private sealed interface PackListItem {
    data class Header(val labelRes: Int) : PackListItem

    data class Row(val pack: MapPack) : PackListItem
}

/** Packs grouped France / Europe / World (must-have #4), each with its [OfflineAreaManager.estimate]. Tap starts the download. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPacksScreen(
    styleUrl: String,
    onBack: () -> Unit,
    onDownload: (name: String, kind: OfflineAreaKind, bounds: GeoBounds, minZoom: Int, maxZoom: Int) -> Unit,
) {
    val items =
        listOf(PackListItem.Header(R.string.offline_packs_group_france)) +
            PredefinedPacks.FRENCH_REGIONS.map { PackListItem.Row(it) } +
            listOf(PackListItem.Header(R.string.offline_packs_group_europe)) +
            PredefinedPacks.EUROPEAN_COUNTRIES.map { PackListItem.Row(it) } +
            listOf(PackListItem.Header(R.string.offline_packs_group_world)) +
            PredefinedPacks.OTHER_COUNTRIES.map { PackListItem.Row(it) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.offline_packs_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.offline_back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(items) { item ->
                when (item) {
                    is PackListItem.Header ->
                        Text(
                            stringResource(item.labelRes),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    is PackListItem.Row -> {
                        val estimate =
                            remember(item.pack) {
                                OfflineAreaManager.estimate(item.pack.bounds, minZoom = PACK_MIN_ZOOM, item.pack.maxZoom)
                            }
                        val tooLarge = estimate is TileEstimate.TooLarge
                        Card(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .clickable(enabled = !tooLarge, onClickLabel = item.pack.name, role = Role.Button) {
                                        onDownload(
                                            item.pack.name,
                                            OfflineAreaKind.PACK,
                                            item.pack.bounds,
                                            PACK_MIN_ZOOM,
                                            item.pack.maxZoom,
                                        )
                                    },
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(item.pack.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    if (tooLarge) {
                                        stringResource(R.string.offline_packs_too_large)
                                    } else {
                                        val ok = estimate as TileEstimate.Ok
                                        stringResource(R.string.offline_custom_estimate, ok.tileCount.toString(), formatBytes(ok.sizeBytes))
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color =
                                        if (tooLarge) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Packs cover whole countries/regions: a low min zoom keeps the low-detail overview tiles too. */
private const val PACK_MIN_ZOOM = 0
