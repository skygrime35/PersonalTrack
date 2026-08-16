package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity

/**
 * Independent backstop for `RecordingService.cleanUpStationaryJitter`'s retroactive DELETE, protecting
 * real, already-persisted movement from a purge anchor that [AutoPauseDetector] itself failed to keep
 * in sync with. [AutoPauseDetector.forceAnchor] closes the most common gap (a fix that starts a brand
 * new segment), but this function is what actually stands between a bug in that reasoning — or in
 * [AutoPauseDetector]'s own drift/Doppler heuristics for a fix that does NOT start a new segment (see
 * [AutoPauseDetector.forceAnchor]'s doc) — and deleting a whole segment of genuine, physically-plausible
 * movement that [TrackPointProcessor] already accepted and stored.
 *
 * The rule is intentionally conservative rather than clever: [TrackPointProcessor] is the sole
 * authority on what is real, stored movement, and this function has no independent way to tell, from
 * persisted points alone, exactly where within the CURRENT segment real movement ends and trailing
 * jitter begins — that boundary is precisely what [detectorAnchorTs] is supposed to supply. So: if
 * [detectorAnchorTs] falls at or after the current segment's first point, trust it completely (the
 * common, correctly-tracked case — jitter still gets purged promptly). If it falls BEFORE the current
 * segment even starts — whether because [AutoPauseDetector]'s anchor genuinely never caught up with a
 * new segment, or because more of the trip was recorded after this purge was triggered but before it
 * actually ran — the entire current segment is left untouched rather than guessing which of its points
 * are "real". A few stray jitter points surviving is a far cheaper mistake than deleting real distance.
 */
object StationaryPurgeAnchor {
    /**
     * [points] must already be ordered by ts (every `TripDao` query already returns them that way) and
     * must be read fresh, immediately before the DELETE it guards — not any earlier snapshot — so the
     * "current segment" it reasons about reflects whatever [TrackPointProcessor] has committed by then.
     */
    fun computeSafeAfterTs(
        points: List<TrackPointEntity>,
        detectorAnchorTs: Long,
    ): Long {
        val currentSegment = points.lastOrNull()?.segment ?: return detectorAnchorTs
        val currentSegmentPoints = points.filter { it.segment == currentSegment }
        val firstTsOfCurrentSegment = currentSegmentPoints.first().ts
        if (detectorAnchorTs < firstTsOfCurrentSegment) return currentSegmentPoints.last().ts
        return detectorAnchorTs
    }
}
