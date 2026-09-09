package com.personaltrack.recording

import com.personaltrack.core.Geo

/**
 * Pure, stateful filter deciding what LIVE position to show on the map while recording. Purely
 * cosmetic: it never influences what gets stored (that stays [TrackPointProcessor]'s job) or the
 * auto-pause/segmentation state machine ([AutoPauseDetector]) — only which coordinates
 * [RecordingSnapshot.lastLat]/[RecordingSnapshot.lastLon] carry.
 *
 * [AutoPauseDetector.isPaused] is *not* reused as the stationary signal here on purpose: it only
 * flips after [AutoPauseDetector.DEFAULT_PAUSE_AFTER_MILLIS] (2 minutes) of drift, since it exists to
 * decide trip segmentation and moving time, not to describe "is the device visibly jittering right
 * now". Using it here would leave the on-screen dot dancing for up to 2 minutes at the start of every
 * stop — exactly the reported bug. Instead this class runs its own anchor, evaluated on every fix
 * with no waiting period.
 *
 * A fix is classified as jitter (displayed position stays frozen on the anchor) when BOTH:
 *  - its displacement from the anchor is under `max([STATIONARY_DISPLACEMENT_METERS], accuracy)` —
 *    the accuracy term widens tolerance under a poor fix, so mediocre accuracy does not read as
 *    movement;
 *  - its GPS-reported (Doppler) speed, when available, is under [STATIONARY_SPEED_MPS].
 * Either condition failing re-anchors immediately on that very fix — resuming movement is never
 * delayed more than the current call, i.e. it reacts on the first fix that shows it, not the next one.
 *
 * The `lat`/`lon` fed to [update] are whatever the caller decided to display — since the tracking-
 * precision work that is [TrackPointProcessor.filteredPosition] when the Kalman filter holds a usable
 * estimate, and the raw fix otherwise (see [RecordingService]'s `resolveDisplayPosition`). Nothing
 * here depends on which: this gate only compares a position to its own anchor. `accuracyMeters` and
 * `speedMps` stay the raw fix's, deliberately — they are the *evidence* that the device is moving, and
 * a filter's own smoothed speed would make this gate partly judge its own input.
 */
class DisplayPositionGate {
    private var anchor: DisplayPosition? = null

    /** Returns the position to display for this fix: the frozen anchor while jittering in place, or
     *  the fix itself (which becomes the new anchor) once real movement is detected. */
    fun update(
        lat: Double,
        lon: Double,
        accuracyMeters: Float?,
        speedMps: Float?,
    ): DisplayPosition {
        val currentAnchor = anchor ?: return reanchor(lat, lon)

        val displacementMeters = Geo.haversineMeters(currentAnchor.lat, currentAnchor.lon, lat, lon)
        val displacementThreshold = maxOf(STATIONARY_DISPLACEMENT_METERS, accuracyMeters?.toDouble() ?: 0.0)
        val isJitter = displacementMeters < displacementThreshold && (speedMps?.toDouble() ?: 0.0) < STATIONARY_SPEED_MPS

        return if (isJitter) currentAnchor else reanchor(lat, lon)
    }

    private fun reanchor(
        lat: Double,
        lon: Double,
    ): DisplayPosition {
        val position = DisplayPosition(lat, lon)
        anchor = position
        return position
    }

    data class DisplayPosition(val lat: Double, val lon: Double)

    companion object {
        const val STATIONARY_DISPLACEMENT_METERS = 12.0
        const val STATIONARY_SPEED_MPS = 0.5
    }
}
