package com.personaltrack.ui.offline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.data.db.OfflineAreaState
import com.personaltrack.map.DownloadProgress
import com.personaltrack.map.TileEstimate
import com.personaltrack.map.bounds
import com.personaltrack.map.dem.DemSpec
import com.personaltrack.ui.common.rememberAppLocale
import java.util.Locale

@Composable
internal fun EmptyOfflineAreas(modifier: Modifier = Modifier) {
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
internal fun OfflineAreaCard(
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
                OfflineAreaState.READY -> AreaReadyBody(area, onAddTerrainRequest)
                else -> AreaProgressBody(area, onRetryBase, onRetryTerrain)
            }
        }
    }
}

@Composable
private fun AreaReadyBody(
    area: OfflineAreaUi,
    onAddTerrainRequest: () -> Unit,
) {
    val entity = area.entity
    val locale = rememberAppLocale()
    Text(
        "${stringResource(R.string.offline_state_ready)} · ${formatBytes(area.totalSizeBytes, locale)}",
        style = MaterialTheme.typography.bodyMedium,
    )
    if (entity.includeTerrain) {
        Text(
            stringResource(R.string.offline_terrain_ready, formatBytes(entity.terrainSizeBytes, locale)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        val bounds = entity.bounds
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

@Composable
private fun AreaProgressBody(
    area: OfflineAreaUi,
    onRetryBase: () -> Unit,
    onRetryTerrain: () -> Unit,
) {
    val entity = area.entity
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

@Composable
internal fun DeleteAreaDialog(
    area: OfflineAreaUi,
    locale: Locale,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val entity = area.entity
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.offline_delete_confirm_title)) },
        text = { Text(stringResource(R.string.offline_delete_confirm_body, entity.name, formatBytes(area.totalSizeBytes, locale))) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.offline_delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.offline_cancel)) } },
    )
}

@Composable
internal fun AddTerrainDialog(
    entity: OfflineAreaEntity,
    locale: Locale,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val bounds = entity.bounds
    val estimate = remember(entity.id) { DemSpec.estimate(bounds, entity.maxZoom) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.offline_add_terrain_confirm_title)) },
        text = {
            Text(
                when (estimate) {
                    is TileEstimate.Ok ->
                        stringResource(
                            R.string.offline_add_terrain_confirm_body,
                            estimate.tileCount.toString(),
                            formatBytes(estimate.sizeBytes, locale),
                            entity.name,
                        )
                    is TileEstimate.TooLarge -> stringResource(R.string.offline_add_terrain_too_large)
                },
            )
        },
        confirmButton = {
            TextButton(enabled = estimate is TileEstimate.Ok, onClick = onConfirm) {
                Text(stringResource(R.string.offline_add_terrain))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.offline_cancel)) } },
    )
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
