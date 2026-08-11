package com.personaltrack.map

/**
 * OpenFreeMap style endpoints (public, keyless, unlimited use — see the "Amendement vague 0" in
 * SPECS.md: MapLibre `OfflineManager` + OpenFreeMap replaces the originally planned PMTiles path).
 * Both styles embed their own ODbL attribution (© OpenFreeMap © OpenMapTiles © OpenStreetMap
 * contributors); it is surfaced by MapLibre's built-in attribution control, enabled in [TrackMap].
 */
object MapStyles {
    const val LIGHT_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    const val DARK_STYLE_URL = "https://tiles.openfreemap.org/styles/dark"

    fun forTheme(darkTheme: Boolean): String = if (darkTheme) DARK_STYLE_URL else LIGHT_STYLE_URL
}
