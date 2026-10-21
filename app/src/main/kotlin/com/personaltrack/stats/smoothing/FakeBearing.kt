package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity

/**
 * The fused provider's placeholder bearing: exactly [PLACEHOLDER_DEGREES] (east) on a fix that has no speed, or on
 * the first fix of a segment, then carried unchanged by the next fixes, which do have a speed. On the owner's 2026-10-21
 * trip 16 of 224 bearings read exactly 90.0, 26 deg off the chord heading at the median against 1 deg for the others,
 * and drew 8-10 m hooks at walking arrivals and departures, where the smoother took them for a confident Doppler direction.
 *
 * A bearing is fake when it reads exactly 90.0 and so does every fix back to one that has no speed or opens a segment
 * after another (the list's first point is not judged a segment opener: a live caller hands a buffer whose start is not
 * the trip's, and the owner's trips open with a fix without speed anyway).
 * A 90.0 reached from a different bearing is kept: a real eastward heading (integer-rounded bearings read exactly 90 now
 * and then) passes through its neighbours' values. A placeholder chain on a real eastward heading loses its direction for
 * a few fixes and keeps its speed; the positions supply the direction (bench guard: an eastward drive whose first fixes
 * and a chain after a fix without speed read exactly 90.0). No chord test overrides it: at a walking arrival or departure,
 * where the placeholder appears, the fixes are too close for their accuracy to give a heading
 * ([BearingConsistency] needs chords three times their accuracies).
 *
 * Read-time only: the stored bearing stays as received (GPX export, analysis).
 */
internal object FakeBearing {
    const val PLACEHOLDER_DEGREES = 90f

    /** True when the bearing of [points] at [index] is the placeholder (see the class doc). */
    fun isFake(
        points: List<TrackPointEntity>,
        index: Int,
    ): Boolean {
        var i = index
        while (points[i].bearingDeg == PLACEHOLDER_DEGREES) {
            if (points[i].speedMps == null) return true
            if (i == 0) return false
            if (points[i - 1].segment != points[i].segment) return true
            i--
        }
        return false
    }
}
