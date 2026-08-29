package com.personaltrack.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure undo/redo trail behind [WaypointRelocateDialog]'s pin placements. */
class PositionHistoryTest {
    @Test
    fun `a fresh history starts on its initial point with nothing to undo or redo`() {
        val history = PositionHistory(GeoPoint(1.0, 2.0))

        assertEquals(GeoPoint(1.0, 2.0), history.current)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
    }

    @Test
    fun `push records a new current position and enables undo`() {
        val history = PositionHistory(GeoPoint(0.0, 0.0))

        history.push(GeoPoint(1.0, 1.0))

        assertEquals(GeoPoint(1.0, 1.0), history.current)
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)
    }

    @Test
    fun `undo steps back to the previous point and enables redo`() {
        val history = PositionHistory(GeoPoint(0.0, 0.0))
        history.push(GeoPoint(1.0, 1.0))

        val undone = history.undo()

        assertEquals(GeoPoint(0.0, 0.0), undone)
        assertEquals(GeoPoint(0.0, 0.0), history.current)
        assertFalse(history.canUndo)
        assertTrue(history.canRedo)
    }

    @Test
    fun `redo steps forward to the point that was undone`() {
        val history = PositionHistory(GeoPoint(0.0, 0.0))
        history.push(GeoPoint(1.0, 1.0))
        history.undo()

        val redone = history.redo()

        assertEquals(GeoPoint(1.0, 1.0), redone)
        assertEquals(GeoPoint(1.0, 1.0), history.current)
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)
    }

    @Test
    fun `undo beyond the initial point returns null and leaves current unchanged`() {
        val history = PositionHistory(GeoPoint(0.0, 0.0))

        val result = history.undo()

        assertNull(result)
        assertEquals(GeoPoint(0.0, 0.0), history.current)
        assertFalse(history.canUndo)
    }

    @Test
    fun `redo past the newest point returns null and leaves current unchanged`() {
        val history = PositionHistory(GeoPoint(0.0, 0.0))
        history.push(GeoPoint(1.0, 1.0))

        val result = history.redo()

        assertNull(result)
        assertEquals(GeoPoint(1.0, 1.0), history.current)
        assertFalse(history.canRedo)
    }

    @Test
    fun `a push after undo discards the abandoned redo branch`() {
        val history = PositionHistory(GeoPoint(0.0, 0.0))
        history.push(GeoPoint(1.0, 1.0))
        history.push(GeoPoint(2.0, 2.0))
        history.undo() // back to (1,1), (2,2) is now a pending redo

        history.push(GeoPoint(3.0, 3.0))

        assertEquals(GeoPoint(3.0, 3.0), history.current)
        assertFalse(history.canRedo)
        // The abandoned (2,2) branch is gone: undoing from (3,3) lands back on (1,1), not (2,2).
        assertEquals(GeoPoint(1.0, 1.0), history.undo())
    }

    @Test
    fun `multiple undos and redos walk the full trail back and forth`() {
        val history = PositionHistory(GeoPoint(0.0, 0.0))
        history.push(GeoPoint(1.0, 1.0))
        history.push(GeoPoint(2.0, 2.0))
        history.push(GeoPoint(3.0, 3.0))

        assertEquals(GeoPoint(2.0, 2.0), history.undo())
        assertEquals(GeoPoint(1.0, 1.0), history.undo())
        assertEquals(GeoPoint(0.0, 0.0), history.undo())
        assertNull(history.undo())

        assertEquals(GeoPoint(1.0, 1.0), history.redo())
        assertEquals(GeoPoint(2.0, 2.0), history.redo())
        assertEquals(GeoPoint(3.0, 3.0), history.redo())
        assertNull(history.redo())
    }
}
