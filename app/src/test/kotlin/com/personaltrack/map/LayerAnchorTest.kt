package com.personaltrack.map

import com.personaltrack.map.LayerAnchor.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class LayerAnchorTest {
    @Test
    fun `above roads (tracks on top) always adds on top regardless of layers`() {
        val layers =
            listOf(
                "background" to Kind.OTHER,
                "water" to Kind.OTHER,
                "highway-motorway" to Kind.LINE,
                "place-label" to Kind.SYMBOL,
                "poi-label" to Kind.SYMBOL,
            )

        val anchor = LayerAnchor.choose(layers, aboveRoads = true)

        assertEquals(LayerAnchor.Anchor.OnTop, anchor)
    }

    @Test
    fun `above roads with no symbol layer still adds on top`() {
        val layers = listOf("background" to Kind.OTHER, "water" to Kind.OTHER)

        val anchor = LayerAnchor.choose(layers, aboveRoads = true)

        assertEquals(LayerAnchor.Anchor.OnTop, anchor)
    }

    @Test
    fun `above roads adds on top even above building fill layers that precede early symbols`() {
        // Regression: OpenFreeMap liberty/dark styles interleave early symbol layers (road
        // shields) before building fill layers; anchoring below the first symbol used to place
        // tracks under buildings. "Tracks on top" must ignore layer order entirely.
        val layers =
            listOf(
                "background" to Kind.OTHER,
                "road-shield" to Kind.SYMBOL,
                "building-fill" to Kind.OTHER,
                "place-label" to Kind.SYMBOL,
            )

        val anchor = LayerAnchor.choose(layers, aboveRoads = true)

        assertEquals(LayerAnchor.Anchor.OnTop, anchor)
    }

    @Test
    fun `below roads anchors below first road-looking line layer`() {
        val layers =
            listOf(
                "background" to Kind.OTHER,
                "water" to Kind.OTHER,
                "highway-motorway" to Kind.LINE,
                "highway-secondary" to Kind.LINE,
                "place-label" to Kind.SYMBOL,
            )

        val anchor = LayerAnchor.choose(layers, aboveRoads = false)

        assertEquals(LayerAnchor.Anchor.Below("highway-motorway"), anchor)
    }

    @Test
    fun `below roads matches road id hints case-insensitively and by substring`() {
        val layers =
            listOf(
                "background" to Kind.OTHER,
                "Bridge-Major-Rail" to Kind.LINE,
                "place-label" to Kind.SYMBOL,
            )

        val anchor = LayerAnchor.choose(layers, aboveRoads = false)

        assertEquals(LayerAnchor.Anchor.Below("Bridge-Major-Rail"), anchor)
    }

    @Test
    fun `below roads ignores non-line layers even if their id looks road-related`() {
        val layers =
            listOf(
                "road-label" to Kind.SYMBOL,
                "highway-motorway" to Kind.LINE,
            )

        val anchor = LayerAnchor.choose(layers, aboveRoads = false)

        assertEquals(LayerAnchor.Anchor.Below("highway-motorway"), anchor)
    }

    @Test
    fun `below roads falls back to above-roads behavior when no road line layer matches`() {
        val layers =
            listOf(
                "background" to Kind.OTHER,
                "building" to Kind.LINE,
                "place-label" to Kind.SYMBOL,
            )

        val anchor = LayerAnchor.choose(layers, aboveRoads = false)

        assertEquals(LayerAnchor.Anchor.Below("place-label"), anchor)
    }

    @Test
    fun `below roads falls back to on top when nothing matches at all`() {
        val layers = listOf("background" to Kind.OTHER, "building" to Kind.LINE)

        val anchor = LayerAnchor.choose(layers, aboveRoads = false)

        assertEquals(LayerAnchor.Anchor.OnTop, anchor)
    }

    @Test
    fun `chooseBase anchors below the first line layer`() {
        val layers =
            listOf(
                "background" to Kind.OTHER,
                "landcover" to Kind.OTHER,
                "highway-motorway" to Kind.LINE,
                "place-label" to Kind.SYMBOL,
            )

        val anchor = LayerAnchor.chooseBase(layers)

        assertEquals(LayerAnchor.Anchor.Below("highway-motorway"), anchor)
    }

    @Test
    fun `chooseBase anchors below a symbol layer that precedes any line layer`() {
        val layers =
            listOf(
                "background" to Kind.OTHER,
                "road-shield" to Kind.SYMBOL,
                "highway-motorway" to Kind.LINE,
            )

        val anchor = LayerAnchor.chooseBase(layers)

        assertEquals(LayerAnchor.Anchor.Below("road-shield"), anchor)
    }

    @Test
    fun `chooseBase falls back to on top when only other layers are present`() {
        val layers = listOf("background" to Kind.OTHER, "landcover" to Kind.OTHER)

        val anchor = LayerAnchor.chooseBase(layers)

        assertEquals(LayerAnchor.Anchor.OnTop, anchor)
    }

    @Test
    fun `chooseBase falls back to on top on an empty layer list`() {
        val anchor = LayerAnchor.chooseBase(emptyList())

        assertEquals(LayerAnchor.Anchor.OnTop, anchor)
    }

    @Test
    fun `choose never anchors below the waypoint pin layer even when it is the first symbol layer`() {
        // The waypoint layer is always re-inserted at the very top right after any other layer is
        // added (TrackRenderer.afterTrackLayersChanged), so anchoring a new layer below it would be
        // pointless and racy — it must be invisible to the anchor search entirely.
        val layers =
            listOf(
                "background" to Kind.OTHER,
                "global-map-waypoints-layer" to Kind.SYMBOL,
                "place-label" to Kind.SYMBOL,
            )

        val anchor = LayerAnchor.choose(layers, aboveRoads = false)

        assertEquals(LayerAnchor.Anchor.Below("place-label"), anchor)
    }

    @Test
    fun `chooseBase never anchors below the waypoint pin layer even when it is the first symbol or line layer`() {
        val layers =
            listOf(
                "background" to Kind.OTHER,
                "global-map-waypoints-layer" to Kind.SYMBOL,
                "highway-motorway" to Kind.LINE,
            )

        val anchor = LayerAnchor.chooseBase(layers)

        assertEquals(LayerAnchor.Anchor.Below("highway-motorway"), anchor)
    }
}
