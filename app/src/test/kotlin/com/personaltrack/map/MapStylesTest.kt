package com.personaltrack.map

import com.personaltrack.data.settings.MapMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure resolution logic (no MapLibre/Android types involved), see [MapStyles.forModeAndTheme]'s doc. */
class MapStylesTest {
    @Test
    fun `STANDARD resolves to the plain liberty-dark style per theme`() {
        assertEquals(MapStyles.LIGHT_STYLE_URL, MapStyles.forModeAndTheme(MapMode.STANDARD, darkTheme = false))
        assertEquals(MapStyles.DARK_STYLE_URL, MapStyles.forModeAndTheme(MapMode.STANDARD, darkTheme = true))
    }

    @Test
    fun `TERRAIN resolves to the exact same style as STANDARD per theme — relief comes from the hillshade layer`() {
        assertEquals(MapStyles.LIGHT_STYLE_URL, MapStyles.forModeAndTheme(MapMode.TERRAIN, darkTheme = false))
        assertEquals(MapStyles.DARK_STYLE_URL, MapStyles.forModeAndTheme(MapMode.TERRAIN, darkTheme = true))
    }

    @Test
    fun `SATELLITE always resolves to the local asset style, regardless of theme`() {
        assertEquals(MapStyles.SATELLITE_STYLE_URL, MapStyles.forModeAndTheme(MapMode.SATELLITE, darkTheme = false))
        assertEquals(MapStyles.SATELLITE_STYLE_URL, MapStyles.forModeAndTheme(MapMode.SATELLITE, darkTheme = true))
    }

    @Test
    fun `IGN always resolves to the local asset style, regardless of theme`() {
        assertEquals(MapStyles.IGN_STYLE_URL, MapStyles.forModeAndTheme(MapMode.IGN, darkTheme = false))
        assertEquals(MapStyles.IGN_STYLE_URL, MapStyles.forModeAndTheme(MapMode.IGN, darkTheme = true))
    }

    @Test
    fun `MINIMAL always resolves to positron, regardless of theme — no dark variant exists`() {
        assertEquals(MapStyles.MINIMAL_STYLE_URL, MapStyles.forModeAndTheme(MapMode.MINIMAL, darkTheme = false))
        assertEquals(MapStyles.MINIMAL_STYLE_URL, MapStyles.forModeAndTheme(MapMode.MINIMAL, darkTheme = true))
    }

    @Test
    fun `forTheme delegate is unchanged`() {
        assertEquals(MapStyles.LIGHT_STYLE_URL, MapStyles.forTheme(darkTheme = false))
        assertEquals(MapStyles.DARK_STYLE_URL, MapStyles.forTheme(darkTheme = true))
    }
}
