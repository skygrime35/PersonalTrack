package com.personaltrack.ui.history

import kotlin.math.roundToInt

/**
 * Pure index math shared by the split slider and the crop handles: translates a normalized
 * slider position into a point index, and keeps crop handles from crossing each other. Kept
 * separate from Compose/MapLibre code so it runs under a plain JVM unit test.
 */
object TripEditMath {
    /** Maps [fraction] in [0,1] to an index into a list of [pointCount] items. */
    fun indexForFraction(
        pointCount: Int,
        fraction: Float,
    ): Int {
        if (pointCount <= 0) return 0
        val clamped = fraction.coerceIn(0f, 1f)
        return (clamped * (pointCount - 1)).roundToInt().coerceIn(0, pointCount - 1)
    }

    /** Clamps a split cut index so at least one point stays on each side. */
    fun clampSplitIndex(
        index: Int,
        pointCount: Int,
    ): Int {
        if (pointCount <= 1) return 0
        return index.coerceIn(1, pointCount - 1)
    }

    /** Keeps the crop start handle strictly before the end handle, [minGap] points apart at least. */
    fun clampCropStart(
        startIndex: Int,
        endIndex: Int,
        minGap: Int = 1,
    ): Int = startIndex.coerceIn(0, (endIndex - minGap).coerceAtLeast(0))

    /** Keeps the crop end handle strictly after the start handle, [minGap] points apart at least. */
    fun clampCropEnd(
        endIndex: Int,
        startIndex: Int,
        pointCount: Int,
        minGap: Int = 1,
    ): Int = endIndex.coerceIn((startIndex + minGap).coerceAtMost(pointCount - 1), pointCount - 1)

    /**
     * Splits [items] into (kept, removed) around a crop window `[startIndex, endIndex]` (both
     * inclusive): `kept` is the window itself, `removed` is everything outside it. Shared by
     * TripDetailScreen's full crop-preview render and its throttled live-drag update — the same
     * kept/removed math used to be duplicated in each.
     */
    fun <T> keptAndRemoved(
        items: List<T>,
        startIndex: Int,
        endIndex: Int,
    ): Pair<List<T>, List<T>> {
        if (items.isEmpty()) return emptyList<T>() to emptyList()
        val cappedEnd = (endIndex + 1).coerceAtMost(items.size)
        val kept = items.subList(startIndex, cappedEnd)
        val removed = items.take(startIndex) + items.drop(cappedEnd)
        return kept to removed
    }
}
