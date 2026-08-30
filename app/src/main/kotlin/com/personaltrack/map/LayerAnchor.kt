package com.personaltrack.map

/**
 * Pure logic for choosing where in a loaded style's layer stack a track layer should be inserted.
 * Kept separate from [TrackRenderer] so the anchor choice is JVM-testable without a real MapLibre
 * engine: [TrackRenderer] just maps `style.layers` to [Kind] pairs and hands them here.
 */
object LayerAnchor {
    enum class Kind { SYMBOL, LINE, OTHER }

    sealed interface Anchor {
        data object OnTop : Anchor

        data class Below(val layerId: String) : Anchor
    }

    /** Id fragments that cover the road network across the OpenFreeMap liberty/dark styles this app ships. */
    private val ROAD_ID_HINTS = listOf("road", "highway", "bridge", "tunnel", "transportation")

    /**
     * Literal copy of `com.personaltrack.ui.map.WaypointMarkerRenderer.LAYER_ID` — [LayerAnchor]
     * lives in the `map` package and must not depend on `ui.map`. The waypoint pin layer is always
     * re-inserted at the very top of the style's stack right after any other layer is added (see
     * [com.personaltrack.map.TrackRenderer.afterTrackLayersChanged]), so it never actually stays at
     * whatever position it happened to occupy when a *later* layer is anchored — picking it as that
     * later layer's anchor would be pointless and racy (an `addLayerBelow` reference to a layer id
     * that MapLibre may remove-then-re-add moments later). Both [choose] and [chooseBase] filter it
     * out of their candidate list up front so it can never be selected.
     */
    private const val WAYPOINT_LAYER_ID = "global-map-waypoints-layer"

    /**
     * [aboveRoads] true (default, "tracks on top"): added at the very top of the style's layer
     * stack — above roads, buildings (fill/fill-extrusion) and labels alike. Anchoring below the
     * first symbol layer used to be the "above roads" behavior, but OpenFreeMap's liberty/dark
     * styles interleave early symbol layers (e.g. road shields) *before* building fill layers, so
     * that anchor actually placed tracks under buildings — not what "on top" should mean.
     *
     * [aboveRoads] false ("below roads"): below the first road-looking line layer, i.e. under the
     * road network — falling back to below the first label (symbol) layer, then to on-top, when no
     * such layer is found in the loaded style.
     */
    fun choose(
        layers: List<Pair<String, Kind>>,
        aboveRoads: Boolean,
    ): Anchor {
        if (aboveRoads) return Anchor.OnTop
        val filtered = layers.filterNot { (id, _) -> id == WAYPOINT_LAYER_ID }
        val firstRoadLine =
            filtered.firstOrNull { (id, kind) ->
                kind == Kind.LINE && ROAD_ID_HINTS.any { hint -> id.contains(hint, ignoreCase = true) }
            }
        if (firstRoadLine != null) return Anchor.Below(firstRoadLine.first)
        val firstSymbol = filtered.firstOrNull { (_, kind) -> kind == Kind.SYMBOL }
        return firstSymbol?.let { Anchor.Below(it.first) } ?: Anchor.OnTop
    }

    /**
     * Anchor for a base-map decoration layer (currently: the 3D hillshade) that must sit above
     * the background/landcover fills but below roads and labels — unlike [choose], which anchors
     * *tracks* and treats "above roads" as the top of the whole stack. Below the first line or
     * symbol layer found, in stack order; [Anchor.OnTop] if the style has neither.
     */
    fun chooseBase(layers: List<Pair<String, Kind>>): Anchor {
        val filtered = layers.filterNot { (id, _) -> id == WAYPOINT_LAYER_ID }
        val firstLineOrSymbol = filtered.firstOrNull { (_, kind) -> kind == Kind.LINE || kind == Kind.SYMBOL }
        return firstLineOrSymbol?.let { Anchor.Below(it.first) } ?: Anchor.OnTop
    }
}
