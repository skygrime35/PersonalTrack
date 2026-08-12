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

    /** OpenFreeMap vector tiles/glyphs/sprites: the one third-party host this screen is allowed to reach. */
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
 */
object TerrainRequestRouter {
    private const val HTTPS_SCHEME = "https"
    private const val ASSET_HOST = "appassets.androidplatform.net"
    private const val ASSET_PATH_PREFIX = "/assets/"
    private const val TRACK_DATA_PATH = "/data/track.geojson"
    private const val DEM_HOST = "s3.amazonaws.com"
    private const val OPENFREEMAP_HOST_SUFFIX = ".openfreemap.org"
    private val DEM_TILE_PATH = Regex("""^/elevation-tiles-prod/terrarium/(\d+)/(\d+)/(\d+)\.png$""")
    private const val MAX_ZOOM = 22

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
            host.endsWith(OPENFREEMAP_HOST_SUFFIX) -> TerrainRoute.AllowNetwork
            else -> TerrainRoute.Block
        }
    }

    private fun routeAssetHost(path: String): TerrainRoute =
        when {
            path.startsWith(ASSET_PATH_PREFIX) -> TerrainRoute.Asset
            path == TRACK_DATA_PATH -> TerrainRoute.TrackData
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
}
