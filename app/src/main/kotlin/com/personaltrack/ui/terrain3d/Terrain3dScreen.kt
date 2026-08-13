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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewCompat
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.CorridorChunkEntity
import com.personaltrack.data.settings.ChunkSizeChoice
import com.personaltrack.data.settings.Terrain3dDownloadMode
import com.personaltrack.map.CorridorChunks
import com.personaltrack.map.TerrainGeoJson
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.corridor.CorridorPrefetchManager
import com.personaltrack.ui.theme.LocalAppDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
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
 * always finds real data. [container] supplies every backing store/engine this screen wires into the
 * WebView: [com.personaltrack.data.AppContainer.demTileStore] for DEM tiles,
 * [com.personaltrack.data.AppContainer.vectorTileStore] for the local base-map cache, and
 * [com.personaltrack.data.AppContainer.corridorPrefetchManager] for the `/data/chunks.geojson`
 * manifest (plan §B) and the MANUAL mode "tap to download" bridge callback.
 */
@Composable
fun Terrain3dScreen(
    tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
    container: AppContainer,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val darkTheme = LocalAppDarkTheme.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    var geoJsonBytes by remember { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(tracksByTrip) {
        geoJsonBytes = withContext(Dispatchers.Default) { TerrainGeoJson.featureCollection(tracksByTrip).toByteArray() }
    }

    // C.1 first-access dialog: shown (as an overlay, independent of [phase] — plan §C.2) as long as
    // the mode is still ASK. Every trip through this dialog or Settings resolves it to AUTO/MANUAL,
    // so once dismissed it never reappears unless the user explicitly resets it in Settings.
    val downloadMode by
        container.settings.terrain3dDownloadMode.collectAsStateWithLifecycle(initialValue = Terrain3dDownloadMode.ASK)

    var phase by remember { mutableStateOf(Phase.LOADING) }
    var offlineBannerVisible by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    // Independent of [phase]: app.js's worker-bootstrap diagnostic can arrive before `onMapReady`
    // (all strategies failed) or ~8s after it (a strategy was chosen but the worker pool turned out
    // dead anyway — see app.js's scheduleWorkerWatchdog). Either way `phase` may already read READY
    // (the base map still renders without a working worker pool), so this is a separate overlay
    // drawn on top rather than another [Phase] value.
    var workerDiagnosticDetail by remember { mutableStateOf<String?>(null) }

    // B.1 chunk manifest: kept fresh from CorridorPrefetchManager's live state and pushed to app.js
    // via a throttled evaluateJavascript ping (plan §4). `chunkManifestBytes` itself is read
    // synchronously by the `chunkManifest` supplier below every time app.js re-fetches
    // /data/chunks.geojson — the WebView never blocks on this collector.
    var chunkManifestBytes by remember { mutableStateOf(ChunkManifestGeoJson.EMPTY) }
    LaunchedEffect(container, tracksByTrip) {
        val allPoints = tracksByTrip.values.asSequence().flatten().map { it.lat to it.lon }.toList()
        combine(
            container.corridorPrefetchManager.chunks,
            container.settings.terrain3dDownloadMode,
            container.settings.chunkSizeChoice,
            container.settings.corridorRadiusMeters,
        ) { chunks, mode, chunkSize, radiusMeters -> ManifestInputs(chunks, mode, chunkSize, radiusMeters) }
            // Keeps only the most recent state while the throttle delay below is in flight — several
            // chunk completions arriving in a burst must not each wait their own turn through this
            // collector, only the latest snapshot after the burst matters.
            .conflate()
            .collect { inputs ->
                chunkManifestBytes = withContext(Dispatchers.Default) { buildChunkManifest(inputs, allPoints) }
                delay(CHUNK_PUSH_THROTTLE_MS)
                webView?.evaluateJavascript("window.terrainChunksUpdated && window.terrainChunksUpdated()", null)
            }
    }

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
                    demTileBytes = container.demTileStore::tileBytes,
                    trackGeoJson = bytes,
                    vectorTileStore = container.vectorTileStore,
                    chunkManifest = { chunkManifestBytes },
                    onChunkDownloadRequested = { chunkKey ->
                        ChunkManifestGeoJson.parseChunkKey(chunkKey)?.let { (z, x, y) ->
                            container.corridorPrefetchManager.enqueueChunk(z, x, y)
                        }
                    },
                    onMapReady = { phase = Phase.READY },
                    onStyleFallback = { offlineBannerVisible = true },
                    // Surfaced to the user only via onRenderGone/timeout below: a lone JS `error`
                    // event doesn't necessarily mean the map died. Still logged so logcat has the
                    // message instead of the error silently vanishing.
                    onError = { message -> Log.w("Terrain3d", "js error: $message") },
                    onWorkerDiagnostic = { ok, detail ->
                        Log.w("Terrain3d", "worker diagnostic (ok=$ok): $detail")
                        if (!ok) workerDiagnosticDetail = detail
                    },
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

        val diagnosticDetail = workerDiagnosticDetail
        if (diagnosticDetail != null) {
            WorkerDiagnosticOverlay(
                detail = diagnosticDetail,
                onBack = onBack,
                onDismiss = { workerDiagnosticDetail = null },
            )
        }

        if (downloadMode == Terrain3dDownloadMode.ASK) {
            FirstAccessDownloadModeDialog(
                onAuto = { coroutineScope.launch { container.settings.setTerrain3dDownloadMode(Terrain3dDownloadMode.AUTO) } },
                onManual = { coroutineScope.launch { container.settings.setTerrain3dDownloadMode(Terrain3dDownloadMode.MANUAL) } },
            )
        }
    }
}

/**
 * First-access prompt (plan §C.2): shown once, the first time this screen opens, as long as
 * [com.personaltrack.data.settings.SettingsRepository.terrain3dDownloadMode] still reads ASK (its
 * DataStore default). Non-dismissable without a choice — same pattern as `SettingsScreen`'s
 * `showRestartRequired` dialog, the only other "this choice can't be postponed" precedent in this
 * repo. [onAuto]/[onManual] persist the choice; the dialog itself has no local state; it simply stops
 * being shown once `downloadMode` flows past ASK.
 */
@Composable
private fun FirstAccessDownloadModeDialog(
    onAuto: () -> Unit,
    onManual: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { },
        title = { Text(stringResource(R.string.terrain3d_first_access_title)) },
        text = { Text(stringResource(R.string.terrain3d_first_access_body)) },
        confirmButton = {
            Button(onClick = onAuto) { Text(stringResource(R.string.terrain3d_first_access_auto)) }
        },
        dismissButton = {
            TextButton(onClick = onManual) { Text(stringResource(R.string.terrain3d_first_access_manual)) }
        },
    )
}

/**
 * Inputs [buildChunkManifest] needs from the corridor engine + settings — grouped into one data
 * class purely so [kotlinx.coroutines.flow.combine] has a single value to conflate/collect, not a
 * public contract of its own.
 */
private data class ManifestInputs(
    val chunks: List<CorridorChunkEntity>,
    val mode: Terrain3dDownloadMode,
    val chunkSize: ChunkSizeChoice,
    val radiusMeters: Int,
)

/**
 * Off-main-thread (see the `Dispatchers.Default` call site) build of the `/data/chunks.geojson`
 * bytes: resolves the current grid zoom from [ManifestInputs.chunkSize] (same
 * [CorridorPrefetchManager.gridZoomFor] table the engine itself enqueues against — single source of
 * truth), then in MANUAL mode derives the candidate "not yet downloaded" cells around the visible
 * track via [CorridorChunks.chunksForTrip] (the same pure helper the engine's own backfill path
 * uses), letting [ChunkManifestGeoJson.build] filter out anything already covered by a real row.
 */
private fun buildChunkManifest(
    inputs: ManifestInputs,
    allPoints: List<Pair<Double, Double>>,
): ByteArray {
    val gridZ = CorridorPrefetchManager.gridZoomFor(inputs.chunkSize)
    val missing =
        if (inputs.mode == Terrain3dDownloadMode.MANUAL && allPoints.isNotEmpty()) {
            CorridorChunks.chunksForTrip(allPoints, gridZ, inputs.radiusMeters.toDouble())
        } else {
            emptySet()
        }
    return ChunkManifestGeoJson.build(inputs.chunks, gridZ, inputs.mode, missing)
}

/** Minimum spacing between two `terrainChunksUpdated()` pushes to app.js — plan §4's "throttlé ~2s". */
private const val CHUNK_PUSH_THROTTLE_MS = 2_000L

/**
 * Shown over the map (any [Phase]) when app.js's worker-bootstrap diagnostic reports no strategy
 * ever worked, or a chosen strategy's worker pool turned out dead anyway (see
 * [Terrain3dWebView.create]'s `onWorkerDiagnostic`). The raw diagnostic JSON is displayed verbatim
 * — never parsed here, only logged and shown — as small selectable monospace text so the user can
 * screenshot or copy it for a bug report instead of this screen just staying a blank/blue map.
 */
@Composable
private fun WorkerDiagnosticOverlay(
    detail: String,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.96f),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = stringResource(R.string.terrain3d_engine_unavailable), textAlign = TextAlign.Center)
            SelectionContainer(modifier = Modifier.padding(top = 16.dp)) {
                Text(text = detail, fontFamily = FontFamily.Monospace, fontSize = 11.sp, textAlign = TextAlign.Center)
            }
            Row(
                modifier = Modifier.padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Dismisses the panel only — the map behind it may well be alive (e.g. a post-rebuild
                // watchdog false alarm); Back still fully exits the screen for a genuinely dead engine.
                Button(onClick = onDismiss) {
                    Text(text = stringResource(R.string.terrain3d_diag_dismiss))
                }
                Button(onClick = onBack) {
                    Text(text = stringResource(R.string.terrain3d_back))
                }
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
