package com.personaltrack.map

/**
 * Pure constants/derivations for the map's 3D mode: entry pitch, hillshade coloring and the DEM
 * source used to render it. No Android/MapLibre imports — [HillshadeRenderer] is the only thing
 * that turns this into real Source/Layer objects, same split as [SpeedColorScale] vs
 * [SpeedTrackRenderer].
 */
object Map3dSpec {
    /** Pitch (degrees) the camera eases to when 3D mode is turned on. */
    const val DEFAULT_PITCH = 55.0

    /** MapLibre's own engine ceiling for `tilt`, unchanged here — documented so [DEFAULT_PITCH] reads as a deliberate margin, not a guess. */
    const val MAX_PITCH = 60.0

    /** One hillshade color triple, matched to the current app theme so relief stays legible against either map style. */
    data class HillshadeColors(val shadowHex: String, val highlightHex: String, val accentHex: String)

    /**
     * Light: warm shadow/accent against a white highlight, matching the liberty style's pale
     * basemap. Dark: shadow drops to pure black (invisible against the dark style's own dark
     * fills) while highlight/accent lift to a mid slate so relief still reads.
     */
    fun colors(darkTheme: Boolean): HillshadeColors =
        if (darkTheme) {
            HillshadeColors(shadowHex = "#000000", highlightHex = "#4a5568", accentHex = "#000000")
        } else {
            HillshadeColors(shadowHex = "#5a5147", highlightHex = "#ffffff", accentHex = "#5a5147")
        }

    /** Lower in dark mode: the dark style is already low-contrast, so a full-strength hillshade turns muddy/illegible. */
    fun exaggeration(darkTheme: Boolean): Float = if (darkTheme) 0.35f else 0.5f

    // --- Terrarium DEM source (Mapzen/Tilezen) ---

    /**
     * Public, no-auth elevation tile set. Attribution requirement and terms:
     * https://github.com/tilezen/joerd/blob/master/docs/attribution.md
     *
     * Not covered by this app's offline area download (that only caches OpenFreeMap vector
     * tiles) — offline degrades gracefully to a flat map, never a broken one.
     */
    const val TERRARIUM_TILE_URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"
    const val TILE_SIZE = 256
    const val MAX_ZOOM = 15f
    const val ENCODING = "terrarium"
    const val ATTRIBUTION = "Terrain tiles by Mapzen/Tilezen — DEM: SRTM/NASA/USGS, GMTED, ETOPO1 and others"

    // --- True-3D screen (ui/terrain3d): GL JS `setTerrain`, not the hillshade above ---

    /**
     * Vertical exaggeration applied to the DEM in the true-3D screen. Above 1 so relief reads
     * clearly on a tilted camera, but kept modest so valleys don't get distorted into a caricature
     * of themselves.
     */
    const val TERRAIN_EXAGGERATION = 1.3f

    /** Attribution for the vendored MapLibre GL JS engine itself, alongside [ATTRIBUTION]'s DEM credit. */
    const val MAPLIBRE_ATTRIBUTION = "MapLibre"
}
