package com.personaltrack.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

class ExplorationEngineTest {
    // --- cellOf / cellsOf ---

    @Test
    fun `cellOf groups nearby points into the same cell`() {
        // Both comfortably inside the same cell of the band-based grid: lat band 10000
        // spans [45.0000, 45.0045[ and its lon cells are ~0.006364 deg wide (cell 786 = [5.00222, 5.00858[).
        val a = ExplorationEngine.cellOf(45.0020, 5.0040)
        val b = ExplorationEngine.cellOf(45.0030, 5.0050)
        assertEquals(a, b)
    }

    @Test
    fun `cellOf separates points a few cells apart`() {
        val a = ExplorationEngine.cellOf(45.0012, 5.0012)
        val b = ExplorationEngine.cellOf(45.0212, 5.0012) // ~2.2 km north, several cells away
        assertNotEquals(a, b)
    }

    @Test
    fun `cellOf boundary just below and above a cell edge fall on different sides`() {
        // 0.0045 is an exact cell edge on the lat axis
        val below = ExplorationEngine.cellOf(0.00449, 5.0)
        val above = ExplorationEngine.cellOf(0.00451, 5.0)
        assertNotEquals(below.latIdx, above.latIdx)
    }

    @Test
    fun `cellOf longitude cell narrows in degrees at high latitude`() {
        // Same longitude delta should still be considered "close" much further north,
        // because the longitude cell size grows (1 / cos(lat)) to compensate for meridian convergence.
        val equatorA = ExplorationEngine.cellOf(0.0, 5.0000)
        val equatorB = ExplorationEngine.cellOf(0.0, 5.0100)
        val farNorthA = ExplorationEngine.cellOf(70.0, 5.0000)
        val farNorthB = ExplorationEngine.cellOf(70.0, 5.0100)

        assertNotEquals("at the equator a 0.01 deg lon jump crosses cells", equatorA.lonIdx, equatorB.lonIdx)
        assertEquals("at 70N the same 0.01 deg lon jump stays in one wider cell", farNorthA.lonIdx, farNorthB.lonIdx)
    }

    @Test
    fun `cellsOf on no points returns empty set`() {
        assertTrue(ExplorationEngine.cellsOf(emptyList()).isEmpty())
    }

    @Test
    fun `cellsOf deduplicates points sharing a cell`() {
        val points =
            listOf(
                point(1, 2026, 1, 1, 10, 0, 45.0021, 5.0021),
                point(1, 2026, 1, 1, 10, 1, 45.0022, 5.0022),
            )
        assertEquals(1, ExplorationEngine.cellsOf(points).size)
    }

    // --- explorationStats ---

    @Test
    fun `explorationStats on no points returns zeroed empty result`() {
        val stats = ExplorationEngine.explorationStats(emptyList(), UTC)
        assertEquals(0, stats.uniqueCellCount)
        assertTrue(stats.monthly.isEmpty())
    }

    @Test
    fun `explorationStats tracks new cells, novelty ratio and cumulative growth month by month`() {
        val points =
            listOf(
                // January: two brand-new cells (each ~2.2 km apart -> guaranteed distinct grid cells)
                point(1, 2026, 1, 5, 10, 0, 45.0012, 5.0012),
                point(1, 2026, 1, 6, 10, 0, 45.0212, 5.0012),
                // February: revisit one January cell + one new cell -> ratio 1/2
                point(1, 2026, 2, 1, 10, 0, 45.0012, 5.0012),
                point(1, 2026, 2, 2, 10, 0, 45.0412, 5.0012),
            )
        val stats = ExplorationEngine.explorationStats(points, UTC)

        assertEquals(3, stats.uniqueCellCount)
        assertEquals(2, stats.monthly.size)

        val jan = stats.monthly[0]
        assertEquals(YearMonth.of(2026, 1), jan.month)
        assertEquals(2, jan.cellsVisited)
        assertEquals(2, jan.newCells)
        assertEquals(1.0, jan.noveltyRatio, 0.0)
        assertEquals(2, jan.cumulativeCellCount)

        val feb = stats.monthly[1]
        assertEquals(YearMonth.of(2026, 2), feb.month)
        assertEquals(2, feb.cellsVisited)
        assertEquals(1, feb.newCells)
        assertEquals(0.5, feb.noveltyRatio, 0.0)
        assertEquals(3, feb.cumulativeCellCount)
    }

    @Test
    fun `explorationStats fills months with no points as zero-novelty gaps`() {
        val points =
            listOf(
                point(1, 2026, 1, 1, 10, 0, 45.0, 5.0),
                point(1, 2026, 3, 1, 10, 0, 46.0, 6.0),
            )
        val stats = ExplorationEngine.explorationStats(points, UTC)

        assertEquals(3, stats.monthly.size) // Jan, Feb (empty), Mar
        val feb = stats.monthly[1]
        assertEquals(YearMonth.of(2026, 2), feb.month)
        assertEquals(0, feb.cellsVisited)
        assertEquals(0, feb.newCells)
        assertEquals(0.0, feb.noveltyRatio, 0.0)
        assertEquals(1, feb.cumulativeCellCount) // carried over from January
    }
}
