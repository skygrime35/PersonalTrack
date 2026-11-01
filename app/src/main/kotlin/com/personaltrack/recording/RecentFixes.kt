package com.personaltrack.recording

import com.personaltrack.core.Geo

/**
 * The fixes [AutoPauseDetector] received over the last [WINDOW_MILLIS], to tell whether the positions confirm a movement
 * the Doppler reads ([confirmsMovement]). Pure, bounded by time: about 70 entries at 1 Hz, more at 2-3 Hz.
 */
internal class RecentFixes {
    private class Entry(val ts: Long, val lat: Double, val lon: Double, val accuracyMeters: Double?)

    private val entries = ArrayDeque<Entry>()

    fun add(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracyMeters: Float?,
    ) {
        entries.addLast(Entry(ts, lat, lon, accuracyMeters?.toDouble()?.takeIf { it.isFinite() }))
        while (entries.size > 1 && ts - entries.first().ts > WINDOW_MILLIS) entries.removeFirst()
    }

    fun clear() = entries.clear()

    /**
     * True when the fixes since [sinceTs] (at least two of them, the oldest kept when [sinceTs] is older) moved from the
     * first to the last by at least [floorMeters] and [ACCURACY_MULTIPLIER] times their median reported accuracy: a
     * displacement the fixes' own noise cannot draw. Without a reported accuracy, the floor alone. With
     * [maxMedianAccuracyMeters], fixes whose median accuracy exceeds it confirm nothing.
     */
    fun confirmsMovement(
        sinceTs: Long,
        floorMeters: Double,
        maxMedianAccuracyMeters: Double = Double.POSITIVE_INFINITY,
    ): Boolean {
        if (entries.size < 2) return false
        val first = entries.indexOfFirst { it.ts >= sinceTs }
        if (first < 0 || first == entries.size - 1) return false
        val window = entries.subList(first, entries.size)
        val start = window.first()
        val end = window.last()
        val accuracies = window.mapNotNull { it.accuracyMeters }.sorted()
        val median =
            when {
                accuracies.isEmpty() -> 0.0
                accuracies.size % 2 == 1 -> accuracies[accuracies.size / 2]
                else -> (accuracies[accuracies.size / 2 - 1] + accuracies[accuracies.size / 2]) / 2.0
            }
        if (median > maxMedianAccuracyMeters) return false
        val displacement = Geo.haversineMeters(start.lat, start.lon, end.lat, end.lon)
        return displacement >= maxOf(floorMeters, ACCURACY_MULTIPLIER * median)
    }

    companion object {
        /** Kept history: the paused confirmation ([AutoPauseDetector.RESUME_CONFIRM_MILLIS]) plus margin. */
        const val WINDOW_MILLIS = 60_000L

        /** A displacement past twice the median accuracy of its fixes is movement, not noise. */
        const val ACCURACY_MULTIPLIER = 2.0
    }
}
