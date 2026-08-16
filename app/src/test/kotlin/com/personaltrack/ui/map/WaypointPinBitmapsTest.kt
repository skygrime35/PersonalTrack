package com.personaltrack.ui.map

import com.personaltrack.data.db.WaypointShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** [WaypointPinBitmaps.render] is Android-only (Canvas/Bitmap) and exercised on-device only; only [WaypointPinBitmaps.styleKey] is pure/JVM-testable. */
class WaypointPinBitmapsTest {
    @Test
    fun `default unstyled waypoint keys as CIRCLE with the default color marker`() {
        assertEquals("shape:CIRCLE:default", WaypointPinBitmaps.styleKey(colorHex = null, shape = WaypointShape.CIRCLE, emoji = null))
    }

    @Test
    fun `blank emoji is treated as absent, falling back to shape key`() {
        assertEquals("shape:CIRCLE:default", WaypointPinBitmaps.styleKey(colorHex = null, shape = WaypointShape.CIRCLE, emoji = ""))
        assertEquals("shape:CIRCLE:default", WaypointPinBitmaps.styleKey(colorHex = null, shape = WaypointShape.CIRCLE, emoji = "   "))
    }

    @Test
    fun `hex color is uppercased and trimmed so equivalent hex strings share one key`() {
        val lower = WaypointPinBitmaps.styleKey(colorHex = "#ff5722", shape = WaypointShape.STAR, emoji = null)
        val upper = WaypointPinBitmaps.styleKey(colorHex = "#FF5722", shape = WaypointShape.STAR, emoji = null)
        val padded = WaypointPinBitmaps.styleKey(colorHex = "  #ff5722  ", shape = WaypointShape.STAR, emoji = null)
        assertEquals("shape:STAR:#FF5722", lower)
        assertEquals(lower, upper)
        assertEquals(lower, padded)
    }

    @Test
    fun `emoji is trimmed`() {
        val untrimmed = WaypointPinBitmaps.styleKey(colorHex = null, shape = WaypointShape.CIRCLE, emoji = "  🏔  ")
        val trimmed = WaypointPinBitmaps.styleKey(colorHex = null, shape = WaypointShape.CIRCLE, emoji = "🏔")
        assertEquals("emoji:🏔", trimmed)
        assertEquals(trimmed, untrimmed)
    }

    @Test
    fun `emoji overrides shape and color entirely, matching the entity's own display contract`() {
        val withShapeAndColor = WaypointPinBitmaps.styleKey(colorHex = "#FF0000", shape = WaypointShape.SQUARE, emoji = "🏔")
        val emojiOnly = WaypointPinBitmaps.styleKey(colorHex = null, shape = WaypointShape.CIRCLE, emoji = "🏔")
        assertEquals("emoji:🏔", withShapeAndColor)
        assertEquals(emojiOnly, withShapeAndColor)
    }

    @Test
    fun `distinct shape-color combinations produce distinct keys`() {
        val keys =
            listOf(
                WaypointPinBitmaps.styleKey(null, WaypointShape.CIRCLE, null),
                WaypointPinBitmaps.styleKey("#FF5722", WaypointShape.CIRCLE, null),
                WaypointPinBitmaps.styleKey("#FF5722", WaypointShape.SQUARE, null),
                WaypointPinBitmaps.styleKey("#FF5722", WaypointShape.TRIANGLE, null),
                WaypointPinBitmaps.styleKey("#FF5722", WaypointShape.DIAMOND, null),
                WaypointPinBitmaps.styleKey("#FF5722", WaypointShape.STAR, null),
                WaypointPinBitmaps.styleKey("#00FF00", WaypointShape.STAR, null),
                WaypointPinBitmaps.styleKey(null, WaypointShape.CIRCLE, "🏔"),
                WaypointPinBitmaps.styleKey(null, WaypointShape.CIRCLE, "🎯"),
            )
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `different emoji glyphs are distinct keys`() {
        assertNotEquals(
            WaypointPinBitmaps.styleKey(null, WaypointShape.CIRCLE, "🏔"),
            WaypointPinBitmaps.styleKey(null, WaypointShape.CIRCLE, "🎯"),
        )
    }
}
