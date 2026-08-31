package com.personaltrack.map

/**
 * Generic per-segment stride thinning: splits [points] into contiguous runs sharing the same
 * [segmentOf] value, then keeps every Nth point within each run plus that run's first and last
 * fix, so a thinned track never loses its segment boundaries or endpoints. Parameterized by
 * [segmentOf] rather than a fixed point type so it can back both [TrackThinning] (keyed on
 * [TrackRenderer.TrackPoint.segment]) and [com.personaltrack.ui.map.TrackDownsampler] (keyed on
 * [com.personaltrack.data.db.TrackPointEntity.segment]) — this app's only two point types that
 * carry a `segment` field — from a single implementation.
 */
internal object SegmentThinning {
    fun <T> thin(
        points: List<T>,
        stride: Int,
        segmentOf: (T) -> Int,
    ): List<T> {
        val result = mutableListOf<T>()
        var start = 0
        while (start < points.size) {
            var end = start + 1
            while (end < points.size && segmentOf(points[end]) == segmentOf(points[start])) end++
            result += thinRun(points.subList(start, end), stride)
            start = end
        }
        return result
    }

    /** Keeps every Nth point plus the run's first and last fix. */
    private fun <T> thinRun(
        run: List<T>,
        stride: Int,
    ): List<T> {
        if (run.size <= 2) return run
        val kept = mutableListOf(run.first())
        for (i in 1 until run.size - 1) {
            if (i % stride == 0) kept += run[i]
        }
        kept += run.last()
        return kept
    }
}
