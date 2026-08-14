package com.personaltrack.map

/**
 * Time-gates recomputation of a live gradient overlay (e.g. ALTITUDE or SPEED heatmap mode) while
 * a trip is actively recording. The expensive part of a live refresh is not the pure segment math
 * in [compute] — it's the renderer's `setGeoJson` call on up to [SpeedTrackCalculator.PAIR_THRESHOLD]
 * mini-features running on the main thread, which can visibly stall a UI redrawn every GPS fix.
 * Capping refreshes to once per [minRefreshIntervalMs] keeps that cost off the critical path
 * without freezing the overlay for the whole recording.
 *
 * Generic over the segment type [S] and the bounds-ramp key [K] so it can drive either heatmap
 * mode without depending on either's concrete segment/bounds types.
 */
class LiveGradientGate<S, K : Any>(
    private val minRefreshIntervalMs: Long = 5_000L,
    private val compute: (List<TrackRenderer.TrackPoint>) -> Pair<List<S>, K?>,
) {
    /** [rampChanged] is true when [boundsKey] differs (by `==`) from the key of the previous render. */
    data class Render<S, K>(val segments: List<S>, val boundsKey: K?, val rampChanged: Boolean)

    private var lastRenderTs: Long? = null
    private var lastKey: K? = null

    /**
     * Returns a fresh [Render] when enough time has passed since the last one (or [force] is
     * true), or null when the refresh is skipped because [minRefreshIntervalMs] hasn't elapsed
     * yet. [force] always renders and re-arms the gate's timer, regardless of elapsed time.
     */
    fun onPoints(
        points: List<TrackRenderer.TrackPoint>,
        nowMs: Long,
        force: Boolean = false,
    ): Render<S, K>? {
        val last = lastRenderTs
        if (!force && last != null && nowMs - last < minRefreshIntervalMs) return null

        val (segments, key) = compute(points)
        val rampChanged = key != lastKey
        lastRenderTs = nowMs
        lastKey = key
        return Render(segments, key, rampChanged)
    }
}
