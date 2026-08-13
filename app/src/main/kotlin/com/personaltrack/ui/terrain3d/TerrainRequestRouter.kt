package com.personaltrack.ui.terrain3d

import java.net.URI

/** Where a request intercepted from the terrain-3D [android.webkit.WebView] should go. */
sealed interface TerrainRoute {
    /** Bundled MapLibre GL JS/CSS/style assets, served from `app/src/main/assets` via WebViewAssetLoader. */
    data object Asset : TerrainRoute

    /** A Terrarium-encoded elevation tile, `{z}/{x}/{y}.png`, fetched from the public AWS terrain bucket. */
    data class DemTile(val z: Int, val x: Int, val y: Int) : TerrainRoute

    /** The current trip(s) as GeoJSON — see [com.personaltrack.map.TerrainGeoJson]. */
    data object TrackData : TerrainRoute

    /**
     * The corridor-chunk manifest as GeoJSON — see [ChunkManifestGeoJson]. Unlike [TrackData] (a
     * `ByteArray` captured once for the screen's lifetime), the bytes served for this route change
     * as chunks move QUEUED -> DOWNLOADING -> READY, so [Terrain3dWebViewClient] serves it from a
     * live supplier rather than a captured constant.
     */
    data object ChunkManifest : TerrainRoute

    /**
     * A theme's base style JSON, `/styles/{liberty,dark}` on [TerrainRequestRouter.TILES_HOST].
     * [theme] is always `"liberty"` or `"dark"` — the regex is a closed list, not a `[^/]+`
     * wildcard, so a future OpenFreeMap style this route doesn't know about falls through to
     * [AllowNetwork] instead of being silently allow-listed for local caching.
     */
    data class StyleJson(val theme: String) : TerrainRoute

    /** The `/planet` TileJSON document that resolves the (volatile) vector tile URL template. */
    data object TileJson : TerrainRoute

    /**
     * An OpenFreeMap vector tile, `/planet/<snapshot>/{z}/{x}/{y}.pbf`. `<snapshot>` is a
     * rebuild-timestamp segment OpenFreeMap rotates on every planet regeneration (verified live,
     * e.g. `20260802_080001_pt`) — deliberately NOT captured or validated, only skipped over, so
     * this route keeps matching across snapshot rotations without a code change.
     */
    data class VectorTile(val z: Int, val x: Int, val y: Int) : TerrainRoute

    /**
     * A glyph (font) PBF, `/fonts/{fontstack}/{range}.pbf`. [fontstack] arrives already
     * percent-decoded (via [URI.getPath]), so `Noto%20Sans%20Regular` in the raw URL is
     * `"Noto Sans Regular"` here.
     */
    data class Glyph(val fontstack: String, val range: String) : TerrainRoute

    /**
     * A sprite asset under `/sprites/...` (`{name}.json`/`.png`, plain or `@2x`). [path] is the
     * full request path kept as one opaque cache key rather than decomposed further: the
     * directory segment (e.g. `ofm_f384`) is itself a rotating build id, no more meaningful to
     * parse out than the vector tile snapshot segment above.
     */
    data class Sprite(val path: String) : TerrainRoute

    /**
     * Residual bucket: any OpenFreeMap request this router doesn't classify into one of the typed
     * routes above. Never served from a local cache — left to the WebView's own network stack,
     * unchanged from this screen's pre-caching behavior. This is the safety net if OpenFreeMap
     * adds an endpoint this router doesn't know about yet: such a request degrades to "not
     * cached", not "blocked".
     */
    data object AllowNetwork : TerrainRoute

    /** Anything not explicitly recognized above. */
    data object Block : TerrainRoute
}

/**
 * Classifies every URL the terrain-3D WebView tries to load. This is the MECHANICAL enforcement
 * point of AGENTS.md's "no network calls except map-tile traffic" guardrail for this screen: an
 * Android `network_security_config.xml` can pin certificates or block cleartext, but it cannot
 * allow-list individual https:// domains — that decision has to be made in code, per request, by
 * whoever intercepts `shouldInterceptRequest`. [route] is that decision, kept pure (no Android
 * import, no [android.net.Uri]) so it is plain-JUnit testable and every branch is exhaustively
 * checked without spinning up a WebView.
 *
 * Only `https` is accepted, deliberately more restrictive than "same host, any scheme": a
 * same-origin `http://` request would still leak the URL path in cleartext, and nothing in this
 * screen's design needs it.
 *
 * `tiles.openfreemap.org` is the one OpenFreeMap host with typed routes eligible for local
 * caching (style JSON, TileJSON, vector tiles, glyphs, sprites — see [TerrainRoute]). Every other
 * `*.openfreemap.org` subdomain, and every unclassified path on `tiles.openfreemap.org` itself,
 * falls through to [TerrainRoute.AllowNetwork] — the same catch-all this router used for the
 * whole host before these typed routes existed. Note `glyphs.openfreemap.org`, suggested by the
 * original spec, does not resolve in production (verified live): real glyph requests are served
 * from `tiles.openfreemap.org/fonts/...` instead, which is what [TerrainRoute.Glyph] targets.
 */
object TerrainRequestRouter {
    private const val HTTPS_SCHEME = "https"
    private const val ASSET_HOST = "appassets.androidplatform.net"
    private const val ASSET_PATH_PREFIX = "/assets/"
    private const val TRACK_DATA_PATH = "/data/track.geojson"
    private const val CHUNK_MANIFEST_PATH = "/data/chunks.geojson"
    private const val DEM_HOST = "s3.amazonaws.com"
    private const val TILES_HOST = "tiles.openfreemap.org"
    private const val OPENFREEMAP_HOST_SUFFIX = ".openfreemap.org"
    private val DEM_TILE_PATH = Regex("""^/elevation-tiles-prod/terrarium/(\d+)/(\d+)/(\d+)\.png$""")
    private const val MAX_ZOOM = 22

    private val STYLE_JSON_PATH = Regex("""^/styles/(liberty|dark)$""")
    private const val TILEJSON_PATH = "/planet"
    private val VECTOR_TILE_PATH = Regex("""^/planet/.+/(\d+)/(\d+)/(\d+)\.pbf$""")
    private const val FONTS_PATH_PREFIX = "/fonts/"
    private val GLYPH_PATH = Regex("""^/fonts/([^/]+)/(\d+-\d+)\.pbf$""")
    private val SPRITE_PATH = Regex("""^/sprites/.+\.(json|png)$""")

    fun route(url: String): TerrainRoute {
        val uri =
            try {
                URI(url)
            } catch (e: Exception) {
                return TerrainRoute.Block
            }
        if (uri.scheme != HTTPS_SCHEME) return TerrainRoute.Block
        val host = uri.host ?: return TerrainRoute.Block
        val path = uri.path ?: ""
        return when {
            host == ASSET_HOST -> routeAssetHost(path)
            host == DEM_HOST -> routeDemHost(path)
            host == TILES_HOST -> routeTilesHost(path)
            host.endsWith(OPENFREEMAP_HOST_SUFFIX) -> TerrainRoute.AllowNetwork
            else -> TerrainRoute.Block
        }
    }

    private fun routeAssetHost(path: String): TerrainRoute =
        when {
            path.startsWith(ASSET_PATH_PREFIX) -> TerrainRoute.Asset
            path == TRACK_DATA_PATH -> TerrainRoute.TrackData
            path == CHUNK_MANIFEST_PATH -> TerrainRoute.ChunkManifest
            else -> TerrainRoute.Block
        }

    private fun routeDemHost(path: String): TerrainRoute {
        val match = DEM_TILE_PATH.matchEntire(path) ?: return TerrainRoute.Block
        val (zText, xText, yText) = match.destructured
        val z = zText.toLongOrNull() ?: return TerrainRoute.Block
        val x = xText.toLongOrNull() ?: return TerrainRoute.Block
        val y = yText.toLongOrNull() ?: return TerrainRoute.Block
        if (z !in 0..MAX_ZOOM) return TerrainRoute.Block
        val tilesAtZoom = 1L shl z.toInt()
        if (x !in 0 until tilesAtZoom || y !in 0 until tilesAtZoom) return TerrainRoute.Block
        return TerrainRoute.DemTile(z.toInt(), x.toInt(), y.toInt())
    }

    /**
     * `tiles.openfreemap.org` is a trusted, already-validated host (unlike `s3.amazonaws.com`'s
     * single fixed bucket path, it serves several distinct kinds of content) — so, unlike
     * [routeDemHost], a structurally-recognized-but-out-of-range request (bad zoom, unknown style
     * name, `.pbf`-less path under `/planet/...`) degrades to [TerrainRoute.AllowNetwork] rather
     * than [TerrainRoute.Block]: it's not classified for local caching, but it's still a legitimate
     * host, so the network is allowed to try. The one exception is `/fonts/...`: a path under that
     * prefix that doesn't match [GLYPH_PATH] is treated as malformed and [TerrainRoute.Block]ed,
     * the same call [DEM_TILE_PATH] makes for its own prefix — there's no plausible legitimate
     * glyph request shaped that way.
     */
    private fun routeTilesHost(path: String): TerrainRoute {
        STYLE_JSON_PATH.matchEntire(path)?.let { return TerrainRoute.StyleJson(it.groupValues[1]) }
        if (path == TILEJSON_PATH) return TerrainRoute.TileJson
        VECTOR_TILE_PATH.matchEntire(path)?.let { return vectorTileRoute(it) }
        if (path.startsWith(FONTS_PATH_PREFIX)) {
            val match = GLYPH_PATH.matchEntire(path) ?: return TerrainRoute.Block
            return TerrainRoute.Glyph(match.groupValues[1], match.groupValues[2])
        }
        if (SPRITE_PATH.matches(path)) return TerrainRoute.Sprite(path)
        return TerrainRoute.AllowNetwork
    }

    private fun vectorTileRoute(match: MatchResult): TerrainRoute {
        val (zText, xText, yText) = match.destructured
        val z = zText.toLongOrNull() ?: return TerrainRoute.AllowNetwork
        val x = xText.toLongOrNull() ?: return TerrainRoute.AllowNetwork
        val y = yText.toLongOrNull() ?: return TerrainRoute.AllowNetwork
        if (z !in 0..MAX_ZOOM) return TerrainRoute.AllowNetwork
        val tilesAtZoom = 1L shl z.toInt()
        if (x !in 0 until tilesAtZoom || y !in 0 until tilesAtZoom) return TerrainRoute.AllowNetwork
        return TerrainRoute.VectorTile(z.toInt(), x.toInt(), y.toInt())
    }
}
