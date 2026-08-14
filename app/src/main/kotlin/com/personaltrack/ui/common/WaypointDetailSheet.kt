package com.personaltrack.ui.common

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.db.WaypointMediaEntity
import com.personaltrack.data.db.WaypointMediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Read-only waypoint detail: name, timestamp, note and every attached media item (photos inline,
 * videos as a tappable thumbnail opening the system player). Shared between the record flow's
 * "just marked" confirmation and history's marker tap — see [com.personaltrack.ui.history.TripDetailScreen].
 * Loads [waypointId] itself (one-shot, off the main thread); nothing renders until that load completes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaypointDetailSheet(
    waypointId: Long,
    container: AppContainer,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var waypoint by remember { mutableStateOf<WaypointEntity?>(null) }
    var media by remember { mutableStateOf<List<WaypointMediaEntity>>(emptyList()) }

    LaunchedEffect(waypointId) {
        withContext(Dispatchers.IO) {
            waypoint = container.waypointDao.get(waypointId)
            media = container.waypointDao.getMediaForWaypoint(waypointId)
        }
    }

    val currentWaypoint = waypoint ?: return

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                currentWaypoint.name.ifBlank { stringResource(R.string.waypoint_sheet_untitled) },
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                formatTimestamp(currentWaypoint.ts),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (currentWaypoint.note.isNotBlank()) {
                Text(
                    currentWaypoint.note,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
                )
            }
            media.forEach { item ->
                MediaItem(item)
            }
        }
    }
}

@Composable
private fun MediaItem(media: WaypointMediaEntity) {
    val context = LocalContext.current
    val file = remember(media.path) { File(context.filesDir, media.path) }

    val noPlayerMessage = stringResource(R.string.waypoint_sheet_no_player)
    Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        when (media.type) {
            WaypointMediaType.PHOTO ->
                AsyncImage(
                    model = file,
                    contentDescription = stringResource(R.string.waypoint_sheet_photo_desc),
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier.fillMaxWidth().height(200.dp)
                            .clickable { openMedia(context, media, "image/jpeg", noPlayerMessage) },
                )
            WaypointMediaType.VIDEO -> {
                val request =
                    remember(media.path) {
                        ImageRequest.Builder(context)
                            .data(file)
                            .decoderFactory(VideoFrameDecoder.Factory())
                            .build()
                    }
                AsyncImage(
                    model = request,
                    contentDescription = stringResource(R.string.waypoint_sheet_video_thumb_desc),
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier.fillMaxWidth().height(200.dp)
                            .clickable { openMedia(context, media, "video/mp4", noPlayerMessage) },
                )
                val playDesc = stringResource(R.string.waypoint_sheet_play_video)
                IconButton(
                    onClick = { openMedia(context, media, "video/mp4", noPlayerMessage) },
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = playDesc, tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
    }
    if (media.title.isNotBlank()) {
        Text(media.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
    }
    if (media.description.isNotBlank()) {
        Text(media.description, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun mediaViewIntent(
    context: Context,
    media: WaypointMediaEntity,
    mimeType: String,
): Intent {
    val uri =
        FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            File(context.filesDir, media.path),
        )
    return Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

private fun openMedia(
    context: Context,
    media: WaypointMediaEntity,
    mimeType: String,
    noPlayerMessage: String,
) {
    runCatching { context.startActivity(mediaViewIntent(context, media, mimeType)) }
        .onFailure { Toast.makeText(context, noPlayerMessage, Toast.LENGTH_SHORT).show() }
}

private fun formatTimestamp(ts: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ts))
