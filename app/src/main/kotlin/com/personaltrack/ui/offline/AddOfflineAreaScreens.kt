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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.map.GeoBounds
import com.personaltrack.map.OfflineAreaManager
import com.personaltrack.map.OfflineContentSelection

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

/** Packs grouped France / Europe / World (must-have #4), each with its [OfflineAreaManager.estimate]. Tap starts the download. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPacksScreen(
    styleUrl: String,
    onBack: () -> Unit,
    onDownload: (
        name: String,
        kind: OfflineAreaKind,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        selection: OfflineContentSelection,
    ) -> Unit,
) {
    val items = packListItems()

    var selection by rememberSaveable { mutableStateOf(OfflineContentSelection.BASE_MAP) }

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
            item {
                OfflineContentSelector(
                    selection = selection,
                    onSelectionChange = { selection = it },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            items(
                items,
                key = { item ->
                    when (item) {
                        is PackListItem.Header -> "header:${item.labelRes}"
                        is PackListItem.Row -> item.pack.name
                    }
                },
                contentType = { item ->
                    when (item) {
                        is PackListItem.Header -> "header"
                        is PackListItem.Row -> "row"
                    }
                },
            ) { item ->
                PackListEntry(item, selection, onDownload)
            }
        }
    }
}
