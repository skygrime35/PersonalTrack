---
symptom: "Live distance (notification, Record screen) creeps up during a long indoor stop and drops back at stop; live_vs_final_pct +2-3 % on the FLP indoor-stop scenarios"
domain: recording
status: fixed
first_seen: 2026-10-14
last_seen: 2026-10-14
---
# Live distance creeps up during a long indoor stop

## Symptom
With a fused provider indoors (auto-pause off), the live distance kept growing a few metres while the
phone lay still, and fell back when the trip was finalized. Bench `it5`: `live_vs_final_pct` +2.70 %
(55 min stop) and +2.26 % (5 h stop); replayed fix by fix against a one-shot total of the same points,
up to +5.3 % and +3.9 % during the stop. The stored distance was right.

## Location
`stats/smoothing/LiveSmoothedTotals.kt` (frozen prefix plus re-smoothed tail),
`stats/smoothing/SmoothedTotals.kt` (`restingPairs`), `stats/smoothing/RunInputs.kt` (`longStill`).

## Why it matters
Each live tail window collapses a long stillness to its own window's mean. The pair frozen at each
append joins the previous window's collapse point to the current one's, a few decimetres apart. The
Doppler resting rule judges dense pairs (2 s or less) only, so in the stop's slow-cadence stretch
(fixes 3-8.6 s apart) every sparse pair counted that shift. The full smoothing has a single collapse
point, so the stored total did not see it. The tail window was not the cause: it spans 120 s, which
always shows at least 60 s of any stillness its freezing point belongs to.

## Attempts
- 2026-10-14: read the 33 / 175 % figures of `it1f`: stale, from before the 15 s segment floor (each
  7 s drop started a new segment and run). At `it5` the gap was 2.70 / 2.26 %.
- 2026-10-14: long-still steps resting for sparse pairs only: stored change identical, live gap worse
  (0.12 / 0.32 %). Rejected.

## Fix
A step between two points of one long stillness (`SmoothedTrack.longStillStep`, written by
`RobustTrackSmoother` from `RunInputs.longStill`) is a resting pair whatever its interval, in the live
and the stored totals alike (`SmoothedTotals.restingPairs(points, track)`). Live gap 0.05 / 0.21 %,
peak during the stops at most +0.2 %. Test: `LiveTotalsIndoorStopTest`.

## Recurrences

## Links
`DOCS/research/tracking-precision-2/improvement-loop.md` (Indoor stillness, item 6), ADR 0006 addendum
of 2026-10-14, `TODO.md` §8.
