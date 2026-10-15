package com.personaltrack.ui.history

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The trip detail's Split and Crop toggles: the active mode's toggle is disabled so that only its
 * Confirm/Cancel row offers Cancel, the other toggle stays usable to switch modes, and nothing is
 * enabled on a trip with fewer than two points.
 */
class EditModeButtonTest {
    @Test
    fun `with no mode open both toggles are enabled`() {
        assertTrue(editModeButtonEnabled(canEdit = true, editMode = EditMode.NONE, target = EditMode.SPLIT))
        assertTrue(editModeButtonEnabled(canEdit = true, editMode = EditMode.NONE, target = EditMode.CROP))
    }

    @Test
    fun `the active mode toggle is disabled while the other stays enabled to switch`() {
        assertFalse(editModeButtonEnabled(canEdit = true, editMode = EditMode.SPLIT, target = EditMode.SPLIT))
        assertTrue(editModeButtonEnabled(canEdit = true, editMode = EditMode.SPLIT, target = EditMode.CROP))
        assertFalse(editModeButtonEnabled(canEdit = true, editMode = EditMode.CROP, target = EditMode.CROP))
        assertTrue(editModeButtonEnabled(canEdit = true, editMode = EditMode.CROP, target = EditMode.SPLIT))
    }

    @Test
    fun `no toggle is enabled when the trip cannot be edited`() {
        for (mode in EditMode.entries) {
            assertFalse(editModeButtonEnabled(canEdit = false, editMode = mode, target = EditMode.SPLIT))
            assertFalse(editModeButtonEnabled(canEdit = false, editMode = mode, target = EditMode.CROP))
        }
    }
}
