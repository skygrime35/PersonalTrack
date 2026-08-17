package com.personaltrack.ui.common

import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.personaltrack.R
import com.personaltrack.data.db.WaypointMediaType
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.File

/**
 * Full-screen in-app viewer for a waypoint's photo or video, opened over a [Dialog] so it draws
 * edge-to-edge above the current screen. Replaces the system viewer previously reached via an
 * ACTION_VIEW intent — see [WaypointDetailSheet].
 */
@Composable
fun MediaViewerOverlay(
    type: WaypointMediaType,
    path: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val file = remember(path) { File(context.filesDir, path) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // Fixed black/white, not colorScheme tokens: a media lightbox is deliberately
        // theme-invariant (cinema pattern) — a neutral black stage in light and dark alike.
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when (type) {
                WaypointMediaType.PHOTO ->
                    PhotoViewer(file = file, contentDescription = stringResource(R.string.waypoint_sheet_photo_desc))
                WaypointMediaType.VIDEO -> VideoViewer(file = file)
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp),
            ) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.media_viewer_close), tint = Color.White)
            }
        }
    }
}

/** Pinch-to-zoom (bounded [1, 5]) and pan (bounded to the scaled image), double-tap resets to 1x. */
@Composable
private fun PhotoViewer(
    file: File,
    contentDescription: String,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .onSizeChanged { containerSize = it }
                .pointerInput(Unit) {
                    coroutineScope {
                        launch {
                            detectTapGestures(
                                onDoubleTap = {
                                    scale = 1f
                                    offset = Offset.Zero
                                },
                            )
                        }
                        launch {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val newScale = (scale * zoom).coerceIn(1f, 5f)
                                val maxX = (containerSize.width * (newScale - 1) / 2f).coerceAtLeast(0f)
                                val maxY = (containerSize.height * (newScale - 1) / 2f).coerceAtLeast(0f)
                                offset =
                                    if (newScale <= 1f) {
                                        Offset.Zero
                                    } else {
                                        Offset(
                                            (offset.x + pan.x * newScale).coerceIn(-maxX, maxX),
                                            (offset.y + pan.y * newScale).coerceIn(-maxY, maxY),
                                        )
                                    }
                                scale = newScale
                            }
                        }
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = file,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
        )
    }
}

/** In-app video playback via [VideoView] + [MediaController]; no extra dependency needed. */
@Composable
private fun VideoViewer(file: File) {
    var hasError by remember { mutableStateOf(false) }
    var videoView by remember { mutableStateOf<VideoView?>(null) }

    DisposableEffect(file) {
        onDispose { videoView?.stopPlayback() }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                VideoView(context).apply {
                    videoView = this
                    setMediaController(MediaController(context).also { it.setAnchorView(this) })
                    setVideoPath(file.absolutePath)
                    setOnPreparedListener { it.start() }
                    setOnCompletionListener { /* stay on the final frame, do not close the viewer */ }
                    setOnErrorListener { _, _, _ ->
                        hasError = true
                        true
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (hasError) {
            Text(stringResource(R.string.media_viewer_video_error), color = Color.White)
        }
    }
}
