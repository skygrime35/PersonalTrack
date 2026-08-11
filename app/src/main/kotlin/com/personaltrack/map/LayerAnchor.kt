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
     * [aboveRoads] true (default): below the first label (symbol) layer, i.e. on top of roads.
     * [aboveRoads] false: below the first road-looking line layer, i.e. under the road network —
     * falling back to the `true` behavior when no such layer is found in the loaded style.
     */
    fun choose(
        layers: List<Pair<String, Kind>>,
        aboveRoads: Boolean,
    ): Anchor {
        if (!aboveRoads) {
            val firstRoadLine =
                layers.firstOrNull { (id, kind) ->
                    kind == Kind.LINE && ROAD_ID_HINTS.any { hint -> id.contains(hint, ignoreCase = true) }
                }
            if (firstRoadLine != null) return Anchor.Below(firstRoadLine.first)
        }
        val firstSymbol = layers.firstOrNull { (_, kind) -> kind == Kind.SYMBOL }
        return firstSymbol?.let { Anchor.Below(it.first) } ?: Anchor.OnTop
    }
}
