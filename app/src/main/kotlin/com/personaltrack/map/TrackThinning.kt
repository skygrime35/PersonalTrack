package com.personaltrack.map

/**
 * Stride-based point thinning shared by [SpeedTrackCalculator] and [TerrainGeoJson] once their
 * combined pair count exceeds their respective thresholds. Kept every Nth point within each
 * contiguous same-segment run, plus that run's first/last fix, so a thinned track never loses its
 * segment boundaries or endpoints.
 */
internal object TrackThinning {
    fun thin(
        points: List<TrackRenderer.TrackPoint>,
        stride: Int,
    ): List<TrackRenderer.TrackPoint> {
        val result = mutableListOf<TrackRenderer.TrackPoint>()
        var start = 0
        while (start < points.size) {
            var end = start + 1
            while (end < points.size && points[end].segment == points[start].segment) end++
            result += thinRun(points.subList(start, end), stride)
            start = end
        }
        return result
    }

    private fun thinRun(
        run: List<TrackRenderer.TrackPoint>,
        stride: Int,
    ): List<TrackRenderer.TrackPoint> {
        if (run.size <= 2) return run
        val kept = mutableListOf(run.first())
        for (i in 1 until run.size - 1) {
            if (i % stride == 0) kept += run[i]
        }
        kept += run.last()
        return kept
    }
}
