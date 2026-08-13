package com.personaltrack.ui.terrain3d

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.Keep
import androidx.compose.ui.graphics.toArgb
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewAssetLoader.AssetsPathHandler
import androidx.webkit.WebViewFeature
import com.personaltrack.map.Map3dSpec
import com.personaltrack.map.MapStyles
import com.personaltrack.map.vector.VectorTileStoreApi
import com.personaltrack.ui.theme.AccentOrangeDark
import com.personaltrack.ui.theme.AccentOrangeLight
import com.personaltrack.ui.theme.SlateDark
import com.personaltrack.ui.theme.SlateLight
import com.personaltrack.ui.theme.toMapLibreHex
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Builds and configures the [WebView] that hosts the true-3D terrain screen (vendored MapLibre GL
 * JS under `assets/terrain3d/`, see that folder's README.md). Not unit-testable: like
 * [com.personaltrack.map.TrackRenderer], this only allocates and wires real Android/WebView
 * objects — the part of the surface that IS pure and JVM-testable is
 * [TerrainRequestRouter], which this file defers every routing decision to.
 *
 * No `network_security_config.xml` backs this screen. That mechanism can pin certificates or
 * block cleartext for a *known* host list, but it cannot express "allow this specific tile
 * template, reject every other https:// URL" — the per-request decision [TerrainRequestRouter]
 * makes in [Terrain3dWebViewClient.shouldInterceptRequest] is the actual guardrail, and it is
 * covered by JUnit tests, unlike an XML allow-list would be.
 */
object Terrain3dWebView {
    private const val PAGE_URL = "https://appassets.androidplatform.net/assets/terrain3d/index.html"
    private const val DEM_CACHE_DIR_NAME = "dem-tiles"

    /**
     * Creates a fully configured [WebView] and starts loading the terrain-3D page. [trackGeoJson]
     * is a required, already-serialized payload — callers only invoke this once
     * `TerrainGeoJson.featureCollection(...)` has finished on a background thread, which is what
     * keeps `loadUrl` from firing before there is anything to drape a track over.
     *
     * [onMapReady]/[onStyleFallback]/[onError]/[onWorkerDiagnostic] are called back on the main
     * thread (the JS bridge below runs on a WebView-internal thread by default); [onRenderGone]
     * fires from [Terrain3dWebViewClient.onRenderProcessGone], already guaranteed main-thread by
     * the WebView contract.
     */
    fun create(
        context: Context,
        darkTheme: Boolean,
        demTileBytes: (Int, Int, Int) -> ByteArray?,
        trackGeoJson: ByteArray,
        onMapReady: () -> Unit,
        onStyleFallback: () -> Unit,
        onError: (String) -> Unit,
        onWorkerDiagnostic: (ok: Boolean, detail: String) -> Unit,
        onRenderGone: () -> Unit,
        // Defaults to null = today's network-only behavior for every OpenFreeMap route (style
        // JSON, TileJSON, vector tiles, glyphs, sprites): [Terrain3dWebViewClient] only attempts a
        // local read/fill when a store is actually wired in. The real caller (Terrain3dScreen, a
        // later chantier) supplies a non-null store once the corridor-download engine exists; until
        // then every existing call site keeps compiling and behaving exactly as before.
        vectorTileStore: VectorTileStoreApi? = null,
        // Live supplier for `TerrainRoute.ChunkManifest` — called synchronously on every
        // `/data/chunks.geojson` request (same speed contract as [demTileBytes]/[vectorTileStore]).
        // Defaults to a static empty FeatureCollection so every existing call site keeps compiling;
        // the real caller (Terrain3dScreen) supplies a snapshot kept fresh by its own collector.
        chunkManifest: () -> ByteArray = { ChunkManifestGeoJson.EMPTY },
        // Fired (main thread) when app.js's `chunks-fill` click handler requests a manual download
        // for one chunk — see [TerrainBridge.onChunkDownloadRequested]. The raw `chunkKey` string is
        // handed back unparsed: this file has no reason to know [ChunkManifestGeoJson]'s key format
        // or import the corridor-prefetch engine, same separation as every other bridge callback here.
        onChunkDownloadRequested: (chunkKey: String) -> Unit = {},
    ): WebView {
        val webView = WebView(context)
        configureSettings(webView, darkTheme)
        // `com.personaltrack.BuildConfig.DEBUG` isn't available: `buildFeatures.buildConfig` is off
        // in app/build.gradle.kts and enabling it is outside this fix's scope. The debuggable flag
        // from the manifest (`android:debuggable`, set by AGP per build type) is the same signal.
        val isDebugBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebugBuild) WebView.setWebContentsDebuggingEnabled(true)

        val mainHandler = Handler(Looper.getMainLooper())
        val bridge =
            TerrainBridge(mainHandler, onMapReady, onStyleFallback, onError, onWorkerDiagnostic, onChunkDownloadRequested)
        webView.addJavascriptInterface(bridge, "TerrainBridge")

        val assetLoader =
            WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", AssetsPathHandler(context))
                .build()
        val demDiskCache = DemTileDiskCache(File(context.cacheDir, DEM_CACHE_DIR_NAME))
        webView.webViewClient =
            Terrain3dWebViewClient(assetLoader, demTileBytes, demDiskCache, trackGeoJson, vectorTileStore, chunkManifest, onRenderGone)
        // This screen's page fails silently in ways `onError` above can't catch (e.g. the worker
        // bootstrap described in app.js) — logcat via the console is the only channel left, so this
        // is the first use of android.util.Log in the repo, scoped to that silent-failure class of bug.
        webView.webChromeClient =
            object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    Log.w("Terrain3d", "console: ${message.message()} @${message.sourceId()}:${message.lineNumber()}")
                    return true
                }
            }

        webView.loadUrl(pageUrl(darkTheme))
        return webView
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureSettings(
        webView: WebView,
        darkTheme: Boolean,
    ) {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.setGeolocationEnabled(false)
        settings.builtInZoomControls = false
        settings.textZoom = 100
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            // The page already themes itself from the `dark` query param; the platform's own
            // algorithmic (force-dark) pass on top would re-darken an already-dark map style.
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false)
        }
        webView.setBackgroundColor((if (darkTheme) SlateDark else SlateLight).toArgb())
    }

    /** Query-param page URL: every value the JS side needs comes from Kotlin, nothing is duplicated in app.js. */
    private fun pageUrl(darkTheme: Boolean): String =
        Uri.parse(PAGE_URL).buildUpon()
            .appendQueryParameter("dark", if (darkTheme) "1" else "0")
            .appendQueryParameter("style", MapStyles.forTheme(darkTheme))
            .appendQueryParameter("exaggeration", Map3dSpec.TERRAIN_EXAGGERATION.toString())
            .appendQueryParameter("pitch", Map3dSpec.DEFAULT_PITCH.toString())
            .appendQueryParameter("demUrl", Map3dSpec.TERRARIUM_TILE_URL)
            .appendQueryParameter("attribTerrain", Map3dSpec.ATTRIBUTION)
            .appendQueryParameter("attribLibre", Map3dSpec.MAPLIBRE_ATTRIBUTION)
            .appendQueryParameter("trackColor", trackColorHex(darkTheme))
            .build()
            .toString()

    /** Same per-theme accent [com.personaltrack.ui.theme.PersonalTrackTheme] uses for `colorScheme.secondary` — kept in sync by reusing the token instead of a new literal. */
    private fun trackColorHex(darkTheme: Boolean): String = (if (darkTheme) AccentOrangeDark else AccentOrangeLight).toMapLibreHex()
}

/**
 * Shared across every [Terrain3dWebView.create] call (this screen is rebuilt from scratch on each
 * open — see `Terrain3dScreen`'s KDoc) rather than one client per screen open, so repeated tile/DEM
 * fetches reuse connections instead of paying a fresh TCP/TLS handshake each time. One client for
 * every cache-fill kind (DEM, style JSON, TileJSON, vector tiles, glyphs, sprites) — all of it is
 * `tiles.openfreemap.org`/`s3.amazonaws.com` traffic with the same generous-but-bounded timeout
 * needs, no reason to duplicate the pool. Timeouts are generous but bounded: cache-fill callbacks
 * run off an OkHttp dispatcher thread, never on `shouldInterceptRequest`'s own thread (see
 * [AsyncCacheFill]), but an unbounded hang would still leak a dispatcher thread indefinitely on a
 * bad connection.
 */
private val terrainHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
}

/**
 * Deduplicated async cache-aside fill, generalizing the pattern this file used to hand-roll only
 * for DEM tiles (a `MutableSet` of in-flight keys plus a bespoke [okhttp3.Callback] — see the
 * 0.3.6 postmortem on [Terrain3dWebViewClient.shouldInterceptRequest] staying non-blocking) into
 * one small component every locally-cacheable route in [Terrain3dWebViewClient] shares. [fill]
 * enqueues [fetch]'s request on [client]'s own bounded dispatcher — never on the caller's thread —
 * and invokes [onSuccess] with the raw response body exactly once, only for a genuine HTTP 200; a
 * [key] already in flight is a no-op, so a burst of `shouldInterceptRequest` calls for the same
 * resource (e.g. several sub-tiles of one screen redraw) costs exactly one download. Failures and
 * non-200s are silently dropped — same "never cache a transient error" contract the DEM path had.
 */
private class AsyncCacheFill<K : Any>(private val client: OkHttpClient) {
    private val inFlight: MutableSet<K> = ConcurrentHashMap.newKeySet()

    fun fill(
        key: K,
        fetch: () -> Request,
        onSuccess: (ByteArray) -> Unit,
    ) {
        if (!inFlight.add(key)) return
        client.newCall(fetch()).enqueue(
            object : okhttp3.Callback {
                override fun onFailure(
                    call: okhttp3.Call,
                    e: java.io.IOException,
                ) {
                    inFlight.remove(key)
                }

                override fun onResponse(
                    call: okhttp3.Call,
                    response: okhttp3.Response,
                ) {
                    response.use {
                        if (it.code == 200) {
                            runCatching { it.body?.bytes() }.getOrNull()?.let(onSuccess)
                        }
                    }
                    inFlight.remove(key)
                }
            },
        )
    }
}

/**
 * Routes every request the terrain-3D page makes through [TerrainRequestRouter], the mechanical
 * enforcement point for this screen's "no network calls except map-tile traffic" scope.
 *
 * VITAL RULE (regressed once already, shipped in 0.3.6, fixed same version): every local read on
 * [shouldInterceptRequest]'s path — [demTileBytes], [demDiskCache], and now [vectorTileStore]'s
 * `tileBytes`/`metaGet` — MUST stay synchronous and fast (indexed local disk/SQLite reads only,
 * never a coroutine, never `runBlocking`, never a network call). `shouldInterceptRequest` runs on
 * a small thread pool the WebView shares across EVERY intercepted request of the page; blocking it
 * on I/O heavier than a local read starves that pool and can stall the whole screen from loading.
 * Every new route added here reads locally-or-returns-null exactly like the pre-existing DEM path;
 * the actual network fill for a cache miss is always scheduled through [AsyncCacheFill], strictly
 * asynchronous.
 */
private class Terrain3dWebViewClient(
    private val assetLoader: WebViewAssetLoader,
    private val demTileBytes: (Int, Int, Int) -> ByteArray?,
    private val demDiskCache: DemTileDiskCache,
    private val trackGeoJson: ByteArray,
    private val vectorTileStore: VectorTileStoreApi?,
    private val chunkManifest: () -> ByteArray,
    private val onRenderGone: () -> Unit,
) : WebViewClient() {
    private val cacheFill = AsyncCacheFill<String>(terrainHttpClient)

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? =
        when (val route = TerrainRequestRouter.route(request.url.toString())) {
            TerrainRoute.Asset -> assetResponse(request)
            is TerrainRoute.DemTile -> demResponse(route)
            TerrainRoute.TrackData -> WebResourceResponse("application/json", "utf-8", ByteArrayInputStream(trackGeoJson))
            TerrainRoute.ChunkManifest -> chunkManifestResponse()
            is TerrainRoute.StyleJson -> styleJsonResponse(route, request)
            TerrainRoute.TileJson -> tileJsonResponse(request)
            is TerrainRoute.VectorTile -> vectorTileResponse(route, request)
            is TerrainRoute.Glyph -> glyphResponse(route, request)
            is TerrainRoute.Sprite -> spriteResponse(route, request)
            // Whitelisted host (OpenFreeMap): let the WebView's own network stack handle it.
            TerrainRoute.AllowNetwork -> null
            // Empty 200, not a null "let it through": null here would fall back to real network
            // fetch for a host TerrainRequestRouter just rejected.
            TerrainRoute.Block -> WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }

    /**
     * Unlike every other route in this file, [chunkManifest] is NOT a cache-aside proxy over a
     * network fetch (plan §B.1): it is a Kotlin→JS render of live corridor state, always answered
     * from the supplier — no store lookup, no [AsyncCacheFill], no cache miss possible. The supplier
     * itself must stay synchronous/cheap (same contract as [demTileBytes]) — see
     * [Terrain3dWebView.create]'s KDoc for that requirement on the real caller.
     */
    private fun chunkManifestResponse(): WebResourceResponse =
        WebResourceResponse("application/json", "utf-8", ByteArrayInputStream(chunkManifest()))

    private fun assetResponse(request: WebResourceRequest): WebResourceResponse? {
        val response = assetLoader.shouldInterceptRequest(request.url) ?: return null
        val path = request.url.path.orEmpty()
        when {
            // MimeTypeMap has no ".mjs" entry, so AssetsPathHandler falls back to
            // application/octet-stream — a <script type="module"> served with that MIME type is
            // silently refused by the WebView's module loader, and the whole page never runs.
            path.endsWith(".mjs") -> response.mimeType = "text/javascript"
            path.endsWith(".json") -> response.mimeType = "application/json"
        }
        return response
    }

    /**
     * MUST stay non-blocking. shouldInterceptRequest runs on a small WebView-internal thread pool
     * shared by EVERY intercepted request of the page: a synchronous OkHttp fetch here (shipped
     * once, 0.3.6) let a burst of DEM tile requests on a slow mobile network starve that pool for
     * up to 10s each — assets, style and track requests queued behind them, and the whole screen
     * never loaded. Only fast local reads are allowed on this path; the network fill is async.
     */
    private fun demResponse(route: TerrainRoute.DemTile): WebResourceResponse? {
        val local = demTileBytes(route.z, route.x, route.y) ?: demDiskCache.get(route.z, route.x, route.y)
        if (local == null) {
            // Cache miss: let the WebView's own network stack serve the page (exact pre-cache
            // behavior), and fill the disk cache in the background for the next look at this area.
            scheduleDemCacheFill(route)
            return null
        }
        return WebResourceResponse("image/png", null, ByteArrayInputStream(local))
    }

    /**
     * Async cache-aside fill of the canonical Terrarium URL via [AsyncCacheFill]. Costs one
     * duplicate download the first time an area is viewed (the WebView fetches the tile for
     * display in parallel) — accepted: it is the only way to populate a reusable cache without
     * ever blocking the interceptor thread, and revisits then cost zero network.
     */
    private fun scheduleDemCacheFill(route: TerrainRoute.DemTile) {
        val url =
            Map3dSpec.TERRARIUM_TILE_URL
                .replace("{z}", route.z.toString())
                .replace("{x}", route.x.toString())
                .replace("{y}", route.y.toString())
        cacheFill.fill(
            key = "dem:${route.z}/${route.x}/${route.y}",
            fetch = { Request.Builder().url(url).build() },
        ) { bytes -> demDiskCache.put(route.z, route.x, route.y, bytes) }
    }

    /**
     * Style JSON, TileJSON, vector tiles, glyphs and sprites all read from [vectorTileStore] — a
     * standalone SQLite store owned by the corridor-prefetch chantier (see
     * [com.personaltrack.map.vector.VectorTileStoreApi]'s KDoc). Every one of the five functions
     * below follows the exact same shape as [demResponse]: local read (sub-millisecond, safe on
     * this thread) or, on a miss, `null` (network passthrough) plus an async fill via
     * [AsyncCacheFill]. When [vectorTileStore] is null (nothing wired in yet — see
     * [Terrain3dWebView.create]'s KDoc), every one of these degrades to `null`: exactly today's
     * network-only behavior, no local caching attempted.
     */
    private fun styleJsonResponse(
        route: TerrainRoute.StyleJson,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        val store = vectorTileStore ?: return null
        val key = styleMetaKey(route.theme)
        val local = store.metaGet(key) ?: return scheduleMetaFillAndReturnNull(store, key, request)
        return WebResourceResponse("application/json", "utf-8", ByteArrayInputStream(local))
    }

    private fun tileJsonResponse(request: WebResourceRequest): WebResourceResponse? {
        val store = vectorTileStore ?: return null
        val local = store.metaGet(TILEJSON_META_KEY) ?: return scheduleMetaFillAndReturnNull(store, TILEJSON_META_KEY, request)
        return WebResourceResponse("application/json", "utf-8", ByteArrayInputStream(local))
    }

    private fun vectorTileResponse(
        route: TerrainRoute.VectorTile,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        val store = vectorTileStore ?: return null
        val local = store.tileBytes(route.z, route.x, route.y)
        if (local == null) {
            val url = request.url.toString()
            cacheFill.fill(
                key = "tile:${route.z}/${route.x}/${route.y}",
                fetch = { Request.Builder().url(url).build() },
            ) { bytes -> store.put(route.z, route.x, route.y, maybeGunzip(bytes), BROWSE_FILL_AREA_ID) }
            return null
        }
        return WebResourceResponse("application/x-protobuf", null, ByteArrayInputStream(local))
    }

    private fun glyphResponse(
        route: TerrainRoute.Glyph,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        val store = vectorTileStore ?: return null
        val key = glyphMetaKey(route.fontstack, route.range)
        val local = store.metaGet(key) ?: return scheduleMetaFillAndReturnNull(store, key, request)
        return WebResourceResponse("application/x-protobuf", null, ByteArrayInputStream(local))
    }

    private fun spriteResponse(
        route: TerrainRoute.Sprite,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        val store = vectorTileStore ?: return null
        val key = spriteMetaKey(route.path)
        val local = store.metaGet(key) ?: return scheduleMetaFillAndReturnNull(store, key, request)
        return if (route.path.endsWith(".png")) {
            WebResourceResponse("image/png", null, ByteArrayInputStream(local))
        } else {
            WebResourceResponse("application/json", "utf-8", ByteArrayInputStream(local))
        }
    }

    /** Shared cache-miss path for every `meta`-backed route (all but [vectorTileResponse]): schedule the fill, return `null`. */
    private fun scheduleMetaFillAndReturnNull(
        store: VectorTileStoreApi,
        key: String,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        val url = request.url.toString()
        cacheFill.fill(
            key = "meta:$key",
            fetch = { Request.Builder().url(url).build() },
        ) { bytes -> store.metaPut(key, maybeGunzip(bytes)) }
        return null
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean = request.url.host != WebViewAssetLoader.DEFAULT_DOMAIN

    override fun onRenderProcessGone(
        view: WebView,
        detail: RenderProcessGoneDetail,
    ): Boolean {
        // Android 8+ contract: an unhandled render-process crash kills the whole app process.
        // Destroying the WebView and reporting it up as a screen-level error state is the
        // documented way to survive it instead.
        view.destroy()
        onRenderGone()
        return true
    }

    private companion object {
        /**
         * Meta-table key contract — [VectorTileStoreApi.metaGet]/`metaPut` are a plain key/value
         * slot with no schema of their own, so these four helpers ARE the contract a future caller
         * (the corridor-prefetch chantier, when it pre-seeds this store) must match key-for-key:
         * - style JSON: `"style:liberty"` / `"style:dark"` — one entry per theme (both themes are
         *   cached; each is ~20-40 KB and sprites/glyphs/tiles are shared across themes anyway, so
         *   there's no reason to evict one when switching).
         * - TileJSON: [TILEJSON_META_KEY] (`"tilejson"`) — a single entry, not partitioned by
         *   theme: `liberty` and `dark` resolve to the same `/planet` TileJSON.
         * - glyph: `"glyph:{fontstack}:{range}"`, e.g. `"glyph:Noto Sans Regular:0-255"` —
         *   [TerrainRoute.Glyph.fontstack] is already percent-decoded by [TerrainRequestRouter].
         * - sprite: `"sprite:{path}"`, e.g. `"sprite:/sprites/ofm_f384/ofm@2x.png"` — the full
         *   request path from [TerrainRoute.Sprite.path] used verbatim as the opaque key suffix.
         */
        private fun styleMetaKey(theme: String) = "style:$theme"

        private const val TILEJSON_META_KEY = "tilejson"

        private fun glyphMetaKey(
            fontstack: String,
            range: String,
        ) = "glyph:$fontstack:$range"

        private fun spriteMetaKey(path: String) = "sprite:$path"

        /**
         * [VectorTileStoreApi.put] requires an owning area id for its refcounting/GC model — real
         * corridor downloads will presumably use their own id range (see that file's mention of a
         * `CORRIDOR_AREA_ID_OFFSET`). A vector tile filled here, though, is an opportunistic
         * browse-time cache-aside fill (the user simply panned/zoomed near a tile nobody explicitly
         * queued for download) — not a deliberate corridor or offline-area download — so it can't
         * honestly claim ownership under either scheme. It is attributed to this reserved
         * pseudo-area instead. **[CONTRAT — tentative, unconfirmed]**: this id and its GC story
         * (nothing currently calls `deleteArea(BROWSE_FILL_AREA_ID)`) need sign-off from whoever
         * owns `VectorTileStore.kt` before this path sees real traffic.
         */
        private const val BROWSE_FILL_AREA_ID = 0L

        /**
         * OpenFreeMap vector tiles and glyph PBFs are served `content-encoding: gzip` (verified
         * live); the style JSON/sprites were not observed gzipped but nothing guarantees that stays
         * true. Rather than branch per route on an assumption, every cache-fill runs its bytes
         * through this: gzip's magic bytes (`0x1f 0x8b`) are checked directly, so a plain (already
         * decompressed, e.g. by OkHttp's transparent gzip handling) body round-trips unchanged.
         * Decompressing once here — not at serve time — means [VectorTileStoreApi] and this file's
         * `meta` reads always see and return plain bytes; no `Content-Encoding` header ever needs
         * to be replicated by [WebResourceResponse]'s 3-arg constructor, which can't express one.
         */
        private fun maybeGunzip(bytes: ByteArray): ByteArray {
            if (bytes.size < 2 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return bytes
            return runCatching { GZIPInputStream(bytes.inputStream()).use { it.readBytes() } }.getOrDefault(bytes)
        }
    }
}

/**
 * `window.TerrainBridge` as seen from app.js. Every method must keep its exact runtime name —
 * `addJavascriptInterface` exposes them to the page by reflection — so [Keep] plus the explicit
 * proguard-rules.pro rule are both load-bearing, not redundant. That rule keeps every
 * `@JavascriptInterface`-annotated method on the whole class, not one rule per method, so
 * [onWorkerDiagnostic] needed no proguard change when it was added.
 */
@Keep
private class TerrainBridge(
    private val mainHandler: Handler,
    // Callback properties must NOT share the @JavascriptInterface methods' names: inside the class,
    // a bare `onError(message)` resolves to the member FUNCTION (member functions beat a same-name
    // property's invoke convention), so `mainHandler.post { onError(message) }` would post the
    // bridge method itself — an infinite self-repost loop that never reaches the real callback.
    // That exact bug shipped once: onWorkerDiagnostic() "worked" from JS but its Kotlin callback
    // (log + overlay) never ran.
    private val mapReadyCallback: () -> Unit,
    private val styleFallbackCallback: () -> Unit,
    private val errorCallback: (String) -> Unit,
    private val workerDiagnosticCallback: (ok: Boolean, detail: String) -> Unit,
    private val chunkDownloadRequestedCallback: (String) -> Unit,
) {
    @JavascriptInterface
    fun onMapReady() {
        mainHandler.post(mapReadyCallback)
    }

    @JavascriptInterface
    fun onStyleFallback() {
        mainHandler.post(styleFallbackCallback)
    }

    @JavascriptInterface
    fun onError(message: String) {
        mainHandler.post { errorCallback(message) }
    }

    /**
     * app.js's worker-bootstrap diagnostic (see `installBundledWorker` there): always called once,
     * success or failure, plus a second time from its post-`onMapReady` watchdog if a strategy was
     * chosen but the track source never actually loaded. [ok] is computed entirely on the JS side
     * (`chosen !== null` and, for the watchdog call, `trackSourceLoaded`) — Kotlin never parses
     * [detail], which is opaque JSON kept only for logging and, on failure, for display so the user
     * can screenshot it.
     */
    @JavascriptInterface
    fun onWorkerDiagnostic(
        ok: Boolean,
        detail: String,
    ) {
        mainHandler.post { workerDiagnosticCallback(ok, detail) }
    }

    /**
     * app.js's `chunks-fill` click handler in MANUAL mode (plan §B.2): the user tapped a chunk whose
     * `status` is `"MISSING"` and wants it downloaded. [chunkKey] is passed through unparsed — see
     * [ChunkManifestGeoJson.parseChunkKey] for the Kotlin-side inverse of the key this class's own
     * manifest builder produces.
     */
    @JavascriptInterface
    fun onChunkDownloadRequested(chunkKey: String) {
        mainHandler.post { chunkDownloadRequestedCallback(chunkKey) }
    }
}
