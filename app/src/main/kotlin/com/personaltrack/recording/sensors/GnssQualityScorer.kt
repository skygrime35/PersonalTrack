package com.personaltrack.recording.sensors

/**
 * Snapshot of GNSS fix quality derived from one `GnssStatus` update: how many satellites the
 * chipset actually used in the last fix, how many were visible at all, and the mean carrier-to-noise
 * density (C/N0, dB-Hz) across the USED satellites only — visible-but-unused satellites (weak
 * signal, wrong elevation, excluded by the chipset's own solution) would otherwise pull the average
 * down without reflecting what the fix was actually computed from (see `research-android-apis.md`
 * §3: typical open-sky C/N0 is 30-45 dB-Hz, below ~20 dB-Hz reads as weak/urban-canyon/NLOS).
 *
 * [meanCn0DbHz] is **null when no satellite is marked as used**, never `0f`: an empty used-set is a
 * status update that landed between two solutions, not a measurement of zero signal strength.
 * Fabricating a zero there made a single out-of-phase snapshot fail two supposedly independent
 * quality gates at once — satellite count and C/N0 — and cost the trace a point every time; see
 * [com.personaltrack.recording.FixGates]'s absence-of-evidence rule.
 */
data class GnssQuality(
    val satellitesUsed: Int,
    val satellitesVisible: Int,
    val meanCn0DbHz: Float?,
    val atElapsedRealtimeMillis: Long,
)

/** True once [nowElapsedMillis] is more than [GnssQualityScorer.STALE_AFTER_MILLIS] past the moment
 *  this snapshot was taken — a caller (e.g. a fix-quality gate) should stop trusting a stale reading
 *  rather than silently keep scoring against a GNSS status update that stopped arriving. */
fun GnssQuality.isStale(nowElapsedMillis: Long): Boolean = nowElapsedMillis - atElapsedRealtimeMillis > GnssQualityScorer.STALE_AFTER_MILLIS

/**
 * Pure conversion from raw per-satellite `GnssStatus` arrays to a [GnssQuality] snapshot. Kept free
 * of `android.*` so it is directly JUnit-testable; [GnssQualityMonitor] is the Android wrapper that
 * feeds it from `GnssStatus.Callback`.
 */
object GnssQualityScorer {
    /** Matches this class's own doc: after this long without a fresh `GnssStatus` update, a
     *  [GnssQuality] snapshot is no longer trustworthy (see [isStale]). */
    const val STALE_AFTER_MILLIS = 5_000L

    /**
     * [usedInFix] and [cn0DbHz] must be parallel arrays (one entry per satellite, same index space
     * as `GnssStatus`) of the same size. [satellitesVisible] is the total satellite count regardless
     * of use. [meanCn0DbHz][GnssQuality.meanCn0DbHz] averages [cn0DbHz] over only the indices where
     * [usedInFix] is true; null when no satellite is used in the fix (see [GnssQuality]).
     */
    fun score(
        usedInFix: BooleanArray,
        cn0DbHz: FloatArray,
        satellitesVisible: Int,
        atElapsedRealtimeMillis: Long,
    ): GnssQuality {
        require(usedInFix.size == cn0DbHz.size) { "usedInFix and cn0DbHz must be parallel arrays" }
        var usedCount = 0
        var cn0Sum = 0f
        for (i in usedInFix.indices) {
            if (usedInFix[i]) {
                usedCount++
                cn0Sum += cn0DbHz[i]
            }
        }
        val meanCn0 = if (usedCount > 0) cn0Sum / usedCount else null
        return GnssQuality(
            satellitesUsed = usedCount,
            satellitesVisible = satellitesVisible,
            meanCn0DbHz = meanCn0,
            atElapsedRealtimeMillis = atElapsedRealtimeMillis,
        )
    }
}
