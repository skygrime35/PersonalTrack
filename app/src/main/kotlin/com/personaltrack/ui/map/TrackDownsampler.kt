package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.ceil

/**
 * Renders-only subsampling for the global map (must-have #8, perf note): beyond
 * [DOWNSAMPLE_THRESHOLD] points, keep 1 in N per continuous segment, always keeping each segment's
 * first and last fix so shapes and gaps stay intact. Never touches the database — this only thins
 * what gets handed to [com.personaltrack.map.TrackRenderer].
 */
object TrackDownsampler {
    const val DOWNSAMPLE_THRESHOLD = 200_000

    fun downsample(
        points: List<TrackPointEntity>,
        threshold: Int = DOWNSAMPLE_THRESHOLD,
    ): List<TrackPointEntity> {
        if (points.size <= threshold) return points
        val factor = ceil(points.size.toDouble() / threshold).toInt().coerceAtLeast(2)
        return points
            .groupBy { it.tripId }
            .values
            .flatMap { tripPoints -> downsampleSegments(tripPoints, factor) }
    }

    /** Splits a trip's points into contiguous same-`segment` runs and downsamples each independently. */
    private fun downsampleSegments(
        tripPoints: List<TrackPointEntity>,
        factor: Int,
    ): List<TrackPointEntity> {
        val result = mutableListOf<TrackPointEntity>()
        var start = 0
        while (start < tripPoints.size) {
            var end = start + 1
            while (end < tripPoints.size && tripPoints[end].segment == tripPoints[start].segment) end++
            result += downsampleRun(tripPoints.subList(start, end), factor)
            start = end
        }
        return result
    }

    /** Keeps every Nth point plus the run's first and last fix. */
    private fun downsampleRun(
        run: List<TrackPointEntity>,
        factor: Int,
    ): List<TrackPointEntity> {
        if (run.size <= 2) return run
        val kept = mutableListOf(run.first())
        for (i in 1 until run.size - 1) {
            if (i % factor == 0) kept += run[i]
        }
        kept += run.last()
        return kept
    }
}
