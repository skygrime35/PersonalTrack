package com.personaltrack.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personaltrack.R

/**
 * The shared media action row of the mark-point and waypoint sheets: photo, video and gallery, with
 * the same icons and labels on both. Each sheet keeps its own callbacks; [enabled] gates the whole row.
 */
@Composable
internal fun MediaActionRow(
    enabled: Boolean,
    onPhoto: () -> Unit,
    onVideo: () -> Unit,
    onGallery: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MediaActionButton(
            icon = Icons.Filled.PhotoCamera,
            label = stringResource(R.string.record_mark_add_photo),
            enabled = enabled,
            onClick = onPhoto,
        )
        MediaActionButton(
            icon = Icons.Filled.Videocam,
            label = stringResource(R.string.record_mark_add_video),
            enabled = enabled,
            onClick = onVideo,
        )
        MediaActionButton(
            icon = Icons.Filled.PhotoLibrary,
            label = stringResource(R.string.record_mark_from_gallery),
            enabled = enabled,
            onClick = onGallery,
        )
    }
}

/** One of the three compact media actions on the action row: icon + short label, equal widths. */
@Composable
private fun RowScope.MediaActionButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        modifier = Modifier.weight(1f),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(
            label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}
