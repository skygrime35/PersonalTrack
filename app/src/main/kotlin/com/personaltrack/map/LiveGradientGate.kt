package com.personaltrack.map

/**
 * Recomputes a live gradient overlay (ALTITUDE or SPEED heatmap mode) while a trip is actively
 * recording, and tracks whether its color ramp moved between draws.
 *
 * The expensive part of a live refresh is not the pure segment math in [compute] — it's the
 * renderer's `setGeoJson` call on up to [SpeedTrackCalculator.PAIR_THRESHOLD] mini-features running
 * on the main thread, which can visibly stall a UI redrawn every GPS fix. The rate limiting itself
 * lives in [timing] ([LiveRenderGate]); this class only owns the per-mode recompute and the
 * bounds-ramp comparison, so both gradient modes and the plain TRACES/CLASSIC/HALO upload share one
 * throttle implementation with one set of guarantees (see [LiveRenderGate]'s doc: a postponed draw
 * is replayed at the end of the window, never dropped).
 *
 * Generic over the segment type [S] and the bounds-ramp key [K] so it can drive either heatmap mode
 * without depending on either's concrete segment/bounds types.
 */
class LiveGradientGate<S, K : Any>(
    minRefreshIntervalMs: Long = 5_000L,
    private val compute: (List<TrackRenderer.TrackPoint>) -> Pair<List<S>, K?>,
) {
    /** [rampChanged] is true when [boundsKey] differs (by `==`) from the key of the previous [render]. */
    data class Render<S, K>(val segments: List<S>, val boundsKey: K?, val rampChanged: Boolean)

    /**
     * The rate limit itself. The caller asks it whether a draw is due (and waits out
     * [LiveRenderGate.Decision.RenderAfter]'s remaining window when it isn't) before calling
     * [render]. Fewer than two points can't produce a single gradient segment, so such a draw never
     * arms the window; only growth by less than a window of recording waits for it (see [LiveRenderGate]).
     */
    val timing =
        LiveRenderGate<List<TrackRenderer.TrackPoint>>(
            minRefreshIntervalMs,
            drawsNothing = { it.size < 2 },
            reachMs = { it.lastOrNull()?.ts },
        )

    private var lastKey: K? = null

    /**
     * Recomputes the segments for [points] and commits the draw to [timing]. Call it only once
     * [timing] has cleared the draw, and only immediately before actually handing the segments to
     * the renderer — there must be no suspension point in between, since this already records the
     * draw as done.
     */
    fun render(
        points: List<TrackRenderer.TrackPoint>,
        nowMs: Long,
    ): Render<S, K> {
        val (segments, key) = compute(points)
        val rampChanged = key != lastKey
        lastKey = key
        timing.commit(points, nowMs)
        return Render(segments, key, rampChanged)
    }
}
