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
import com.personaltrack.ui.theme.AccentOrangeDark
import com.personaltrack.ui.theme.AccentOrangeLight
import com.personaltrack.ui.theme.SlateDark
import com.personaltrack.ui.theme.SlateLight
import com.personaltrack.ui.theme.toMapLibreHex
import java.io.ByteArrayInputStream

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
    ): WebView {
        val webView = WebView(context)
        configureSettings(webView, darkTheme)
        // `com.personaltrack.BuildConfig.DEBUG` isn't available: `buildFeatures.buildConfig` is off
        // in app/build.gradle.kts and enabling it is outside this fix's scope. The debuggable flag
        // from the manifest (`android:debuggable`, set by AGP per build type) is the same signal.
        val isDebugBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebugBuild) WebView.setWebContentsDebuggingEnabled(true)

        val mainHandler = Handler(Looper.getMainLooper())
        val bridge = TerrainBridge(mainHandler, onMapReady, onStyleFallback, onError, onWorkerDiagnostic)
        webView.addJavascriptInterface(bridge, "TerrainBridge")

        val assetLoader =
            WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", AssetsPathHandler(context))
                .build()
        webView.webViewClient = Terrain3dWebViewClient(assetLoader, demTileBytes, trackGeoJson, onRenderGone)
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
 * Routes every request the terrain-3D page makes through [TerrainRequestRouter], the mechanical
 * enforcement point for this screen's "no network calls except map-tile traffic" scope.
 */
private class Terrain3dWebViewClient(
    private val assetLoader: WebViewAssetLoader,
    private val demTileBytes: (Int, Int, Int) -> ByteArray?,
    private val trackGeoJson: ByteArray,
    private val onRenderGone: () -> Unit,
) : WebViewClient() {
    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? =
        when (val route = TerrainRequestRouter.route(request.url.toString())) {
            TerrainRoute.Asset -> assetResponse(request)
            is TerrainRoute.DemTile -> demResponse(route)
            TerrainRoute.TrackData -> WebResourceResponse("application/json", "utf-8", ByteArrayInputStream(trackGeoJson))
            // Whitelisted host (OpenFreeMap): let the WebView's own network stack handle it.
            TerrainRoute.AllowNetwork -> null
            // Empty 200, not a null "let it through": null here would fall back to real network
            // fetch for a host TerrainRequestRouter just rejected.
            TerrainRoute.Block -> WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }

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

    private fun demResponse(route: TerrainRoute.DemTile): WebResourceResponse? {
        val bytes = demTileBytes(route.z, route.x, route.y) ?: return null
        return WebResourceResponse("image/png", null, ByteArrayInputStream(bytes))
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
}
