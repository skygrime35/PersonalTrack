package com.personaltrack.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises [TripSelectionState] in isolation from Compose: the single-tap vs multi-select
 * transition ([initial]/[enterMulti]) and the multi-select-only toggle ([toggle]) that
 * [ChooseTripsDialog] (see GlobalMapScreen) drives its rows from.
 */
class TripSelectionStateTest {
    @Test
    fun `initial starts in single-tap mode when nothing or exactly one trip is already selected`() {
        assertFalse(TripSelectionState.initial(emptySet()).multiSelect)
        assertFalse(TripSelectionState.initial(setOf(1L)).multiSelect)
    }

    @Test
    fun `initial starts in multi-select mode when more than one trip is already selected`() {
        val state = TripSelectionState.initial(setOf(1L, 2L, 3L))
        assertTrue(state.multiSelect)
        assertEquals(setOf(1L, 2L, 3L), state.selectedIds)
    }

    @Test
    fun `enterMulti switches mode and checks the long-pressed trip alongside any pre-existing selection`() {
        val state = TripSelectionState.initial(setOf(1L)).enterMulti(2L)
        assertTrue(state.multiSelect)
        assertEquals(setOf(1L, 2L), state.selectedIds)
    }

    @Test
    fun `enterMulti on an empty single-tap state selects only the long-pressed trip`() {
        val state = TripSelectionState.initial(emptySet()).enterMulti(5L)
        assertTrue(state.multiSelect)
        assertEquals(setOf(5L), state.selectedIds)
    }

    @Test
    fun `enterMulti is idempotent once already in multi-select mode`() {
        val state = TripSelectionState(multiSelect = true, selectedIds = setOf(1L)).enterMulti(1L)
        assertTrue(state.multiSelect)
        assertEquals(setOf(1L), state.selectedIds)
    }

    @Test
    fun `toggle checks an unchecked trip`() {
        val state = TripSelectionState(multiSelect = true, selectedIds = setOf(1L))
        assertEquals(setOf(1L, 2L), state.toggle(2L).selectedIds)
    }

    @Test
    fun `toggle unchecks a checked trip`() {
        val state = TripSelectionState(multiSelect = true, selectedIds = setOf(1L, 2L))
        assertEquals(setOf(2L), state.toggle(1L).selectedIds)
    }

    @Test(expected = IllegalStateException::class)
    fun `toggle before entering multi-select mode throws`() {
        TripSelectionState.initial(emptySet()).toggle(1L)
    }
}
