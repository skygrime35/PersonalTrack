package com.personaltrack.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import com.personaltrack.R
import com.personaltrack.data.db.WaypointMediaEntity
import com.personaltrack.data.db.WaypointMediaType
import java.io.File

@Composable
internal fun EditableMediaRow(
    type: WaypointMediaType,
    path: String,
    title: String,
    description: String,
    onOpen: () -> Unit,
    onTitleChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        MediaThumbnail(type = type, path = path, onOpen = onOpen)
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            label = { Text(stringResource(R.string.waypoint_media_title_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        OutlinedTextField(
            value = description,
            onValueChange = onDescriptionChange,
            label = { Text(stringResource(R.string.waypoint_media_description_label)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        TextButton(onClick = onRemove, modifier = Modifier.padding(top = 4.dp)) {
            Text(stringResource(R.string.waypoint_sheet_remove_media))
        }
    }
}

@Composable
internal fun MediaItem(
    media: WaypointMediaEntity,
    onOpen: () -> Unit,
) {
    MediaThumbnail(type = media.type, path = media.path, onOpen = onOpen, modifier = Modifier.padding(top = 8.dp))
    if (media.title.isNotBlank()) {
        Text(media.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
    }
    if (media.description.isNotBlank()) {
        Text(media.description, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MediaThumbnail(
    type: WaypointMediaType,
    path: String,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val file = remember(path) { File(context.filesDir, path) }
    val viewFullScreenLabel = stringResource(R.string.waypoint_sheet_view_full_screen)

    Box(modifier.fillMaxWidth()) {
        when (type) {
            WaypointMediaType.PHOTO ->
                AsyncImage(
                    model = file,
                    contentDescription = stringResource(R.string.waypoint_sheet_photo_desc),
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier.fillMaxWidth().height(200.dp)
                            .clickable(onClickLabel = viewFullScreenLabel, role = Role.Button, onClick = onOpen),
                )
            WaypointMediaType.VIDEO -> {
                val request =
                    remember(path) {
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
                            .clickable(onClickLabel = viewFullScreenLabel, role = Role.Button, onClick = onOpen),
                )
                val playDesc = stringResource(R.string.waypoint_sheet_play_video)
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(onClick = onOpen) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = playDesc, tint = Color.White)
                    }
                }
            }
        }
    }
}
