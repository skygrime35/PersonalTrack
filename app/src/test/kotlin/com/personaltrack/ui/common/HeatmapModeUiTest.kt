package com.personaltrack.ui.common

import androidx.compose.ui.graphics.vector.ImageVector
import com.personaltrack.data.settings.HeatmapMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

/**
 * Exercises the pure cycle/label/hint/icon helpers shared by every screen exposing a heatmap-mode
 * menu item (currently the global map) plus the view model backing it — see [nextHeatmapMode]'s
 * doc. Mirrors the shape of a hypothetical MapModeUiTest.
 */
class HeatmapModeUiTest {
    @Test
    fun `nextHeatmapMode cycles through all five modes exactly once before returning to the start`() {
        var mode = HeatmapMode.TRACES
        val visited = mutableListOf(mode)
        repeat(HeatmapMode.entries.size) {
            mode = nextHeatmapMode(mode)
            visited += mode
        }

        // Six entries: the starting mode plus one per step, the last one closing the loop back to it.
        assertEquals(HeatmapMode.TRACES, visited.last())
        assertEquals(HeatmapMode.entries.toList(), visited.dropLast(1))
    }

    @Test
    fun `every mode has its own distinct label resource`() {
        val resIds = HeatmapMode.entries.map { heatmapModeLabelRes(it) }

        assertEquals(resIds.size, resIds.toSet().size)
    }

    @Test
    fun `every mode has its own distinct hint resource`() {
        val resIds = HeatmapMode.entries.map { heatmapModeHintRes(it) }

        assertEquals(resIds.size, resIds.toSet().size)
    }

    @Test
    fun `every mode has its own distinct icon`() {
        val icons: List<ImageVector> = HeatmapMode.entries.map { heatmapModeIcon(it) }

        for (i in icons.indices) {
            for (j in icons.indices) {
                if (i != j) assertNotSame(icons[i], icons[j])
            }
        }
    }
}
