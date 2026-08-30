package com.personaltrack.ui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [CoordinateEditor.ownsMapTouch], the rule that decides whether a touch landing on
 * [WaypointRelocateDialog]'s map closes the coordinate editor or places the pin.
 *
 * The regression it exists for: the dialog used to take that decision on `editingCoords` alone — "the
 * text changed since the last apply" — which every apply clears, including the one the Latitude
 * field's own focus loss fires as the user moves to Longitude. A tap on the map with the keyboard
 * still up therefore read as "no edit in progress" and moved the pin to the tapped point instead of
 * ending the edit. Focus is the state that actually says "the editor is open".
 */
class CoordinateEditorTest {
    @Test
    fun `a focused field owns the touch even with nothing typed yet`() {
        assertTrue(CoordinateEditor.ownsMapTouch(fieldFocused = true, textEdited = false))
    }

    @Test
    fun `a focused field owns the touch while the text is being edited`() {
        assertTrue(CoordinateEditor.ownsMapTouch(fieldFocused = true, textEdited = true))
    }

    @Test
    fun `an edit left pending after focus moved away still owns the touch`() {
        // How an invalid entry ends up here: applyTypedCoordinates() flags the error and returns
        // without clearing the flag, so the pending edit outlives the focus that produced it.
        assertTrue(CoordinateEditor.ownsMapTouch(fieldFocused = false, textEdited = true))
    }

    @Test
    fun `with the editor closed the touch belongs to the map`() {
        assertFalse(CoordinateEditor.ownsMapTouch(fieldFocused = false, textEdited = false))
    }
}
