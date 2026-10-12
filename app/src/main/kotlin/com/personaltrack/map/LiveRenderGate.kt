package com.personaltrack.map

/**
 * Decides *when* a live, incrementally growing map overlay may be re-uploaded to MapLibre while a
 * trip is recording — the timing half of what [LiveGradientGate] used to do on its own.
 *
 * The expensive part of a live refresh is the `setGeoJson` call that re-serializes the whole trip on
 * the main thread, so uploads are capped to one per [minIntervalMs]. What this class adds over a
 * plain "have N ms elapsed?" check is that the throttle can never *lose* a frame:
 *
 * - the decision is a function of the content's identity, not of the clock alone: identical content
 *   is [Decision.UpToDate] (re-uploading it would push byte-identical geometry), and any content
 *   that differs is always eventually drawn;
 * - content that changes inside the window returns [Decision.RenderAfter] carrying the window's
 *   *remaining* time, so a caller that restarts on every new fix — a Compose `LaunchedEffect` keyed
 *   on the point list does exactly that — converges on the end of the current window instead of
 *   restarting a full one on each restart;
 * - the window is armed only by a draw the caller confirms through [commit], and only when that draw
 *   actually put geometry on screen ([drawsNothing]). This is the invariant the Record screen's
 *   "the live track doesn't show up" bug came down to: on a fresh subscription `tripPoints` starts
 *   at `emptyList()` and its first sampled emission is a full second away, while the map style is
 *   typically ready sooner — so the first draw is always the empty one. Arming the window on that
 *   empty draw made the first *real* point set wait out a whole window before it could be uploaded,
 *   and every fix arriving meanwhile restarted the wait. Coming back from another tab hid the bug
 *   because the cached `StateFlow` value is already non-empty on the very first composition there.
 *
 * Pure: no MapLibre, no Compose, and no clock of its own — [nowMs] is always supplied by the caller,
 * which makes every rule above directly JVM-testable.
 */
class LiveRenderGate<C : Any>(
    private val minIntervalMs: Long,
    /**
     * True when uploading [C] would put nothing on screen (an empty point list, or a polyline of
     * fewer than two points — see `continuousLineOf` in TrackGeometry.kt). Such a draw costs nothing and
     * shows nothing, so it must not arm the throttle window. Defaults to "everything draws".
     */
    private val drawsNothing: (C) -> Boolean = { false },
) {
    sealed interface Decision {
        /** Draw now: the window is open, or the caller forced it. */
        data object RenderNow : Decision

        /** This exact content is already on screen; drawing it again would be a no-op. */
        data object UpToDate : Decision

        /** Content changed while the window was still closed: draw it once [delayMs] more has passed. */
        data class RenderAfter(val delayMs: Long) : Decision
    }

    /**
     * Compared by reference, not by `==`: callers hold one immutable list instance per emission
     * (Compose's `remember(points) { ... }` keeps it stable for as long as the emission is), so
     * identity is both exact and O(1) on a trip holding thousands of fixes. A false "changed" would
     * only ever cost one redundant upload; it can never skip one.
     */
    private var renderedContent: C? = null
    private var windowStartedAtMs: Long? = null

    fun decide(
        content: C,
        nowMs: Long,
        force: Boolean = false,
    ): Decision {
        if (force) return Decision.RenderNow
        if (renderedContent === content) return Decision.UpToDate
        val startedAt = windowStartedAtMs ?: return Decision.RenderNow
        val elapsed = nowMs - startedAt
        // A backwards clock jump (elapsed < 0) draws instead of stalling for however long the jump was.
        if (elapsed < 0L || elapsed >= minIntervalMs) return Decision.RenderNow
        return Decision.RenderAfter(minIntervalMs - elapsed)
    }

    /**
     * Records that [content] has actually been drawn. Call it *after* the draw, never before: a
     * caller cancelled between the two (this gate's callers restart on every GPS fix) must leave the
     * gate believing nothing was drawn, so the next run redraws rather than skipping.
     */
    fun commit(
        content: C,
        nowMs: Long,
    ) {
        renderedContent = content
        if (!drawsNothing(content)) windowStartedAtMs = nowMs
    }
}
