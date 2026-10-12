package com.personaltrack.ui.record

import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import com.personaltrack.R
import com.personaltrack.data.db.WaypointMediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Media and form pieces of [MarkPointSheet], extracted so the sheet itself stays a thin state owner. */

@Composable
internal fun NameAndNoteFields(
    name: String,
    onNameChange: (String) -> Unit,
    note: String,
    onNoteChange: (String) -> Unit,
    hasFix: Boolean,
) {
    OutlinedTextField(
        value = name,
        onValueChange = onNameChange,
        label = { Text(stringResource(R.string.record_mark_name_label)) },
        singleLine = true,
        enabled = hasFix,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    )
    OutlinedTextField(
        value = note,
        onValueChange = onNoteChange,
        label = { Text(stringResource(R.string.record_mark_note_label)) },
        minLines = 2,
        enabled = hasFix,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}

/**
 * Gallery picker whose picked media are imported concurrently on [Dispatchers.IO] and handed to
 * [onImported] in the original pick order.
 */
@Composable
internal fun rememberGalleryImportLauncher(
    onImported: (List<MediaDraft>) -> Unit,
): ManagedActivityResultLauncher<PickVisualMediaRequest, List<@JvmSuppressWildcards Uri>> {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    return rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            // Each import does file I/O (copy + decode) independently, so they run concurrently
            // on Dispatchers.IO rather than sequentially — withContext already hands `async` below
            // a CoroutineScope on that dispatcher, so no separate coroutineScope{} wrapper is
            // needed (and would shadow the `coroutineScope` val above). uris.map + awaitAll()
            // preserves the original ordering of the picked media.
            val imported =
                withContext(Dispatchers.IO) {
                    uris.map { uri -> async { WaypointCapture.importFromUri(context, uri) } }.awaitAll()
                }.filterNotNull()
            onImported(imported.map { MediaDraft(it.type, it.relativePath, "", "") })
        }
    }
}

@Composable
internal fun MediaDraftList(
    drafts: List<MediaDraft>,
    onDraftsChange: (List<MediaDraft>) -> Unit,
    onDiscardCapture: (String) -> Unit,
) {
    drafts.forEachIndexed { index, draft ->
        MediaDraftRow(
            draft = draft,
            onChange = { changed -> onDraftsChange(drafts.mapIndexed { i, d -> if (i == index) changed else d }) },
            onRemove = {
                onDiscardCapture(draft.relativePath)
                onDraftsChange(drafts.filterIndexed { i, _ -> i != index })
            },
        )
    }
}

@Composable
internal fun MediaDraftRow(
    draft: MediaDraft,
    onChange: (MediaDraft) -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        MediaThumbnail(draft = draft)
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            OutlinedTextField(
                value = draft.title,
                onValueChange = { value -> onChange(draft.copy(title = value)) },
                label = { Text(stringResource(R.string.record_mark_media_title_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.description,
                onValueChange = { value -> onChange(draft.copy(description = value)) },
                label = { Text(stringResource(R.string.record_mark_media_description_label)) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.record_mark_remove_media))
        }
    }
}

@Composable
internal fun MediaActionRow(
    hasFix: Boolean,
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
            enabled = hasFix,
            onClick = onPhoto,
        )
        MediaActionButton(
            icon = Icons.Filled.Videocam,
            label = stringResource(R.string.record_mark_add_video),
            enabled = hasFix,
            onClick = onVideo,
        )
        MediaActionButton(
            icon = Icons.Filled.PhotoLibrary,
            label = stringResource(R.string.record_mark_from_gallery),
            enabled = hasFix,
            onClick = onGallery,
        )
    }
}

@Composable
internal fun SheetButtons(
    saveEnabled: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        TextButton(onClick = onCancel) { Text(stringResource(R.string.record_mark_cancel)) }
        Button(
            onClick = onSave,
            enabled = saveEnabled,
            modifier = Modifier.padding(start = 8.dp),
        ) {
            Text(stringResource(R.string.record_mark_save))
        }
    }
}

/** One of the three compact media actions on the sheet's single action row: icon + short label, equal widths. */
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

@Composable
private fun MediaThumbnail(
    draft: MediaDraft,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Box(modifier = modifier.size(64.dp), contentAlignment = Alignment.Center) {
        val model =
            if (draft.type == WaypointMediaType.VIDEO) {
                ImageRequest.Builder(context)
                    .data(File(context.filesDir, draft.relativePath))
                    .decoderFactory(VideoFrameDecoder.Factory())
                    .build()
            } else {
                File(context.filesDir, draft.relativePath)
            }
        AsyncImage(
            model = model,
            contentDescription =
                if (draft.type == WaypointMediaType.VIDEO) null else stringResource(R.string.record_mark_photo_preview_desc),
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize().clip(RoundedCornerShape(8.dp)),
        )
        if (draft.type == WaypointMediaType.VIDEO) {
            Box(
                modifier =
                    Modifier
                        .size(28.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = stringResource(R.string.record_mark_video_preview_desc),
                    tint = Color.White,
                )
            }
        }
    }
}
