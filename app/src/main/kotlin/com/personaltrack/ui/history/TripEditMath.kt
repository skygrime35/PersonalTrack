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

    /** Fraction (0..1) for [index] into a list of [pointCount] items — inverse of [indexForFraction]. */
    fun fractionForIndex(
        pointCount: Int,
        index: Int,
    ): Float {
        if (pointCount <= 1) return 0f
        return index.toFloat() / (pointCount - 1)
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
}
