package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.floor

/** ~500 m grid cell index. Two points in the same cell count as "already explored". */
data class GridCell(val latIdx: Int, val lonIdx: Int)

/** One month of [ExplorationEngine.explorationStats]. */
data class MonthlyExploration(
    val month: YearMonth,
    val cellsVisited: Int,
    val newCells: Int,
    /** newCells / cellsVisited for that month; 0.0 when nothing was visited. */
    val noveltyRatio: Double,
    /** Running total of unique cells discovered up to and including this month ("life map" growth). */
    val cumulativeCellCount: Int,
)

data class ExplorationStats(
    val uniqueCellCount: Int,
    val monthly: List<MonthlyExploration>,
)

/** Pure grid-based exploration engine — no DB, no Android. */
object ExplorationEngine {
    private const val CELL_SIZE_DEG = 0.0045

    /**
     * ~500 m grid cell for (lat, lon). Longitude cell width is corrected by cos(latitude) so
     * cells stay roughly square as latitude grows (they widen in degrees near the poles).
     */
    fun cellOf(
        lat: Double,
        lon: Double,
    ): GridCell {
        val latIdx = floor(lat / CELL_SIZE_DEG).toInt()
        // Longitude cell size must be identical for every point of a latitude band,
        // so it is derived from the band's center — never from the point's own latitude.
        val bandCenterLat = (latIdx + 0.5) * CELL_SIZE_DEG
        val lonCellSizeDeg = CELL_SIZE_DEG / cos(Math.toRadians(bandCenterLat))
        val lonIdx = floor(lon / lonCellSizeDeg).toInt()
        return GridCell(latIdx, lonIdx)
    }

    /** Reusable by the heatmap UI: the set of grid cells touched by [points]. */
    fun cellsOf(points: List<TrackPointEntity>): Set<GridCell> = points.mapTo(mutableSetOf()) { cellOf(it.lat, it.lon) }

    /**
     * Total unique cells ever visited, plus a continuous monthly series (new cells discovered
     * that month, novelty ratio, running cumulative total) between the first and last point.
     * Returns an empty result when [points] is empty.
     */
    fun explorationStats(
        points: List<TrackPointEntity>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): ExplorationStats {
        if (points.isEmpty()) return ExplorationStats(0, emptyList())

        val cellsByMonth: Map<YearMonth, Set<GridCell>> =
            points
                .groupBy { YearMonth.from(Instant.ofEpochMilli(it.ts).atZone(zone)) }
                .mapValues { (_, monthPoints) -> monthPoints.mapTo(mutableSetOf()) { cellOf(it.lat, it.lon) } }

        val firstMonth = cellsByMonth.keys.min()
        val lastMonth = cellsByMonth.keys.max()

        val seen = mutableSetOf<GridCell>()
        val monthly = mutableListOf<MonthlyExploration>()
        var cursor = firstMonth
        while (!cursor.isAfter(lastMonth)) {
            val cellsThisMonth = cellsByMonth[cursor].orEmpty()
            val newCells = cellsThisMonth.count { it !in seen }
            seen += cellsThisMonth
            val ratio = if (cellsThisMonth.isEmpty()) 0.0 else newCells.toDouble() / cellsThisMonth.size
            monthly +=
                MonthlyExploration(
                    month = cursor,
                    cellsVisited = cellsThisMonth.size,
                    newCells = newCells,
                    noveltyRatio = ratio,
                    cumulativeCellCount = seen.size,
                )
            cursor = cursor.plusMonths(1)
        }
        return ExplorationStats(seen.size, monthly)
    }
}
