package com.personaltrack.ui.terrain3d

import android.util.Log
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.WebViewCompat
import com.personaltrack.R
import com.personaltrack.map.TerrainGeoJson
import com.personaltrack.map.TrackRenderer
import com.personaltrack.ui.theme.LocalAppDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How long [Terrain3dScreen] waits for `onMapReady` before giving up and showing [Phase.Error]. */
private const val READY_TIMEOUT_MS = 15_000L

private enum class Phase { LOADING, READY, ERROR, WEBVIEW_UNAVAILABLE }

/**
 * Fullscreen true-3D terrain view: a [WebView] running vendored MapLibre GL JS
 * (`assets/terrain3d/`), draping the given trips' tracks over a Terrarium DEM. Exclusive with
 * every other map surface in the app — nothing else may hold a live GL/MapLibre engine while this
 * screen is on screen, so callers must not compose this alongside [com.personaltrack.map.TrackMap].
 *
 * [tracksByTrip] is serialized off the main thread via [TerrainGeoJson] before the WebView is even
 * created — `loadUrl` never fires until that payload exists, so app.js's `fetch('/data/track.geojson')`
 * always finds real data. [demTileBytes] returns `null` for any tile the offline DEM store doesn't
 * have (there is no such store yet; callers currently pass a lambda that always returns `null`,
 * which routes every DEM tile to the real network — see AGENTS/ARCHITECTURE.md).
 */
@Composable
fun Terrain3dScreen(
    tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
    demTileBytes: (Int, Int, Int) -> ByteArray?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val darkTheme = LocalAppDarkTheme.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var geoJsonBytes by remember { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(tracksByTrip) {
        geoJsonBytes = withContext(Dispatchers.Default) { TerrainGeoJson.featureCollection(tracksByTrip).toByteArray() }
    }

    var phase by remember { mutableStateOf(Phase.LOADING) }
    var offlineBannerVisible by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    // Deferred to the point the GeoJSON payload exists — the WebView is only created (and starts
    // loading the page) once there is real track data for it to fetch.
    LaunchedEffect(geoJsonBytes) {
        val bytes = geoJsonBytes ?: return@LaunchedEffect
        if (WebViewCompat.getCurrentWebViewPackage(context) == null) {
            phase = Phase.WEBVIEW_UNAVAILABLE
            return@LaunchedEffect
        }
        val created =
            runCatching {
                Terrain3dWebView.create(
                    context = context,
                    darkTheme = darkTheme,
                    demTileBytes = demTileBytes,
                    trackGeoJson = bytes,
                    onMapReady = { phase = Phase.READY },
                    onStyleFallback = { offlineBannerVisible = true },
                    // Surfaced to the user only via onRenderGone/timeout below: a lone JS `error`
                    // event doesn't necessarily mean the map died. Still logged so logcat has the
                    // message instead of the error silently vanishing.
                    onError = { message -> Log.w("Terrain3d", "js error: $message") },
                    onRenderGone = { phase = Phase.ERROR },
                )
            }.getOrNull()
        webView = created
        if (created == null) phase = Phase.WEBVIEW_UNAVAILABLE
    }

    // Safety-net timeout: if the page never calls back (bad bundle, engine that never fires
    // `load`), don't leave the user staring at a spinner forever.
    LaunchedEffect(webView) {
        if (webView == null) return@LaunchedEffect
        delay(READY_TIMEOUT_MS)
        if (phase == Phase.LOADING) phase = Phase.ERROR
    }

    DisposableEffect(lifecycleOwner, webView) {
        val currentWebView = webView
        if (currentWebView == null) {
            onDispose { }
        } else {
            val observer =
                LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> currentWebView.onResume()
                        Lifecycle.Event.ON_PAUSE -> currentWebView.onPause()
                        else -> Unit
                    }
                }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                // about:blank first: stops any in-flight terrain/track work before teardown, so
                // destroy() never races a pending shouldInterceptRequest callback.
                currentWebView.loadUrl("about:blank")
                currentWebView.stopLoading()
                currentWebView.destroy()
            }
        }
    }

    BackHandler(onBack = onBack)

    Box(
        modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
    ) {
        val currentWebView = webView
        if (currentWebView != null) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { currentWebView })
        }

        when (phase) {
            Phase.LOADING -> {
                val loadingDescription = stringResource(R.string.terrain3d_loading)
                CircularProgressIndicator(
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .semantics { contentDescription = loadingDescription },
                )
            }
            Phase.ERROR ->
                MessageOverlay(text = stringResource(R.string.terrain3d_error), onBack = onBack)
            Phase.WEBVIEW_UNAVAILABLE ->
                MessageOverlay(text = stringResource(R.string.terrain3d_webview_unavailable), onBack = onBack)
            Phase.READY -> Unit
        }

        if (offlineBannerVisible && phase == Phase.READY) {
            Surface(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                        .padding(top = 64.dp, start = 16.dp, end = 16.dp),
                tonalElevation = 4.dp,
                shape = MaterialTheme.shapes.medium,
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(text = stringResource(R.string.terrain3d_offline_banner))
                    IconButton(onClick = { offlineBannerVisible = false }) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.terrain3d_offline_banner_dismiss),
                        )
                    }
                }
            }
        }

        IconButton(
            onClick = onBack,
            modifier =
                Modifier
                    .align(Alignment.TopStart)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .padding(8.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.terrain3d_back),
            )
        }

        if (phase == Phase.READY) {
            FloatingActionButton(
                onClick = { webView?.evaluateJavascript("resetView()", null) },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = stringResource(R.string.terrain3d_reset_view),
                )
            }
        }
    }
}

@Composable
private fun MessageOverlay(
    text: String,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = text, textAlign = TextAlign.Center)
        Button(onClick = onBack, modifier = Modifier.padding(top = 16.dp)) {
            Text(text = stringResource(R.string.terrain3d_back))
        }
    }
}
