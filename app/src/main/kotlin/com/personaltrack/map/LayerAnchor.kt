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
        val firstRoadLine =
            layers.firstOrNull { (id, kind) ->
                kind == Kind.LINE && ROAD_ID_HINTS.any { hint -> id.contains(hint, ignoreCase = true) }
            }
        if (firstRoadLine != null) return Anchor.Below(firstRoadLine.first)
        val firstSymbol = layers.firstOrNull { (_, kind) -> kind == Kind.SYMBOL }
        return firstSymbol?.let { Anchor.Below(it.first) } ?: Anchor.OnTop
    }

    /**
     * Anchor for a base-map decoration layer (currently: the 3D hillshade) that must sit above
     * the background/landcover fills but below roads and labels — unlike [choose], which anchors
     * *tracks* and treats "above roads" as the top of the whole stack. Below the first line or
     * symbol layer found, in stack order; [Anchor.OnTop] if the style has neither.
     */
    fun chooseBase(layers: List<Pair<String, Kind>>): Anchor {
        val firstLineOrSymbol = layers.firstOrNull { (_, kind) -> kind == Kind.LINE || kind == Kind.SYMBOL }
        return firstLineOrSymbol?.let { Anchor.Below(it.first) } ?: Anchor.OnTop
    }
}
