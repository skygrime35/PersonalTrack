package com.personaltrack.map

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Map3dSpecTest {
    private val hexPattern = Regex("^#[0-9a-fA-F]{6}$")

    @Test
    fun `light and dark colors differ`() {
        assertNotEquals(Map3dSpec.colors(darkTheme = false), Map3dSpec.colors(darkTheme = true))
    }

    @Test
    fun `every color is a valid hex string`() {
        listOf(Map3dSpec.colors(darkTheme = false), Map3dSpec.colors(darkTheme = true)).forEach { colors ->
            assertTrue(colors.shadowHex, hexPattern.matches(colors.shadowHex))
            assertTrue(colors.highlightHex, hexPattern.matches(colors.highlightHex))
            assertTrue(colors.accentHex, hexPattern.matches(colors.accentHex))
        }
    }

    @Test
    fun `exaggeration is within a sane visible range for both themes`() {
        assertTrue(Map3dSpec.exaggeration(darkTheme = false) > 0f)
        assertTrue(Map3dSpec.exaggeration(darkTheme = false) <= 1f)
        assertTrue(Map3dSpec.exaggeration(darkTheme = true) > 0f)
        assertTrue(Map3dSpec.exaggeration(darkTheme = true) <= 1f)
    }

    @Test
    fun `default pitch is within the engine's pitch range`() {
        assertTrue(Map3dSpec.DEFAULT_PITCH >= 0.0)
        assertTrue(Map3dSpec.DEFAULT_PITCH <= Map3dSpec.MAX_PITCH)
    }

    @Test
    fun `terrarium tile url is a valid xyz template`() {
        assertTrue(Map3dSpec.TERRARIUM_TILE_URL.contains("{z}"))
        assertTrue(Map3dSpec.TERRARIUM_TILE_URL.contains("{x}"))
        assertTrue(Map3dSpec.TERRARIUM_TILE_URL.contains("{y}"))
    }

    @Test
    fun `attribution is not blank`() {
        assertTrue(Map3dSpec.ATTRIBUTION.isNotBlank())
    }
}
