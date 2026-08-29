package com.personaltrack.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure parsing/formatting behind [WaypointRelocateDialog]'s latitude/longitude text fields. */
class CoordinateInputTest {
    @Test
    fun `a dot-decimal value parses as-is`() {
        assertEquals(48.8566, CoordinateInput.parse("48.8566")!!, 1e-9)
    }

    @Test
    fun `a comma-decimal value parses the same as its dot equivalent`() {
        assertEquals(48.8566, CoordinateInput.parse("48,8566")!!, 1e-9)
    }

    @Test
    fun `surrounding whitespace is ignored`() {
        assertEquals(2.3522, CoordinateInput.parse("  2.3522  ")!!, 1e-9)
    }

    @Test
    fun `a negative value parses correctly`() {
        assertEquals(-33.8688, CoordinateInput.parse("-33.8688")!!, 1e-9)
    }

    @Test
    fun `non-numeric text fails to parse`() {
        assertNull(CoordinateInput.parse("not a number"))
    }

    @Test
    fun `an empty string fails to parse`() {
        assertNull(CoordinateInput.parse(""))
    }

    @Test
    fun `format renders six decimals with a dot separator regardless of the value's sign`() {
        assertEquals("48.856600", CoordinateInput.format(48.8566))
        assertEquals("-33.868800", CoordinateInput.format(-33.8688))
    }
}
