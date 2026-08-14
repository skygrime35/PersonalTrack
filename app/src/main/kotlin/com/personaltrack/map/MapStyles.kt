package com.personaltrack.map

import com.personaltrack.data.settings.MapMode

/**
 * OpenFreeMap style endpoints (public, keyless, unlimited use — see the "Amendement vague 0" in
 * SPECS.md: MapLibre `OfflineManager` + OpenFreeMap replaces the originally planned PMTiles path),
 * plus the local satellite (0.5.0) and IGN (0.6.0) style assets — both owner's-choice decisions,
 * see AGENTS.md. The OpenFreeMap styles embed their own ODbL attribution (© OpenFreeMap ©
 * OpenMapTiles © OpenStreetMap contributors); the satellite style's Esri credit and the IGN
 * style's Géoplateforme credit are centralized in Settings > About instead, like every other map
 * credit in this app — see [TrackMap]'s class doc.
 */
object MapStyles {
    const val LIGHT_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    const val DARK_STYLE_URL = "https://tiles.openfreemap.org/styles/dark"

    /** Positron: OpenFreeMap's only light-weight/minimal style — no dark variant, used in both themes. */
    const val MINIMAL_STYLE_URL = "https://tiles.openfreemap.org/styles/positron"

    /** Local asset (`app/src/main/assets/satellite-style.json`): Esri World Imagery raster, online-only. */
    const val SATELLITE_STYLE_URL = "asset://satellite-style.json"

    /** Local asset (`app/src/main/assets/ign-style.json`): Géoplateforme Plan IGN v2 raster, online-only. */
    const val IGN_STYLE_URL = "asset://ign-style.json"

    fun forTheme(darkTheme: Boolean): String = if (darkTheme) DARK_STYLE_URL else LIGHT_STYLE_URL

    /**
     * Resolves the style URL for a [MapMode] + theme combination, used by [TrackMap] for every live
     * map surface. STANDARD keeps the plain [forTheme] plan; TERRAIN reuses the exact same style —
     * its relief comes from the [HillshadeRenderer] layer, not a different base style; SATELLITE
     * always loads [SATELLITE_STYLE_URL] and IGN always loads [IGN_STYLE_URL], both regardless of
     * theme (no dark variant makes sense for imagery or the IGN plan); MINIMAL always loads
     * [MINIMAL_STYLE_URL] regardless of theme (positron is already light, and OpenFreeMap ships no
     * dark counterpart for it).
     *
     * Offline custom-area download/preview ([com.personaltrack.ui.offline.OfflineMapsScreen]) is
     * deliberately NOT routed through this function: downloaded areas always use [forTheme]
     * (liberty/dark only) — satellite/IGN/minimal have no offline path, and mixing modes into
     * stored offline tiles would make the area's contents mode-dependent after the fact.
     */
    fun forModeAndTheme(
        mode: MapMode,
        darkTheme: Boolean,
    ): String =
        when (mode) {
            MapMode.STANDARD, MapMode.TERRAIN -> forTheme(darkTheme)
            MapMode.SATELLITE -> SATELLITE_STYLE_URL
            MapMode.IGN -> IGN_STYLE_URL
            MapMode.MINIMAL -> MINIMAL_STYLE_URL
        }
}
