---
symptom: "frequent multi-second holes in recorded traces, straight lines across real movement, phantom segment breaks"
domain: recording
status: fixed
first_seen: 2026-09-11
last_seen: 2026-09-11
---
# Trace-fidelity gates shredded the trace they were added to protect

## Symptom

Recorded traces carry frequent holes of several seconds — a straight chord where a curve was
driven, sometimes a real segment break (the renderer stops joining, and the distance and moving
time of the transition are dropped). Reported with ultra-precision ON (1 Hz + barometer),
`LocationSource = RAW_GPS`, smoothed display ON, phone on a dashboard mount, car at constant speed
on an ordinary road — no tunnel, no canyon, nothing that should cost a fix.

Nothing in the app reports an error: every hole is a gate quietly returning null. A replay of the
shipped pipeline over a simulated windscreen stream (ultra thresholds, accuracy 18 +/- 10 m, C/N0
24 +/- 6 dB-Hz, 1800 fixes over 30 minutes) reproduced it: 1199 points stored, 32 holes of 3 s or
more, longest 6 s.

## Location

- `app/src/main/kotlin/com/personaltrack/recording/TrackPointProcessor.kt` (gate chain, segment
  breaks, `lastConsidered`)
- `app/src/main/kotlin/com/personaltrack/recording/FixGates.kt` (GNSS and bearing predicates)
- `app/src/main/kotlin/com/personaltrack/recording/sensors/GnssQualityScorer.kt` (C/N0 mean)
- `app/src/main/kotlin/com/personaltrack/recording/RecordingService.kt` (ultra-precision wiring,
  notification)

Introduced by the tracking-precision programme (commit `3bec478`, ADR
`AGENTS/adr/0005-tracking-precision-pipeline.md`), fixed in the 0.18.1 batch.

## Why it matters

The trace is the product. A hole is not cosmetic: a segment break also drops the distance and the
moving time of the transition it spans, so the numbers the app reports are wrong by however much
real travel the hole covered — silently, with no way for the owner to tell a GPS problem from an
app problem.

Five independent causes, each individually defensible, compounding:

1. **A run of rejections fabricated a segment break.** Only the minimum-displacement gate advanced
   `lastConsidered`; every quality gate returned before it. N consecutive rejections therefore
   fabricated `gapSinceLastConsidered = (N+1) * cadence`, and past `3 * segmentInterval` that read
   as a tunnel. At the user's own cadence, three rejections in a row sufficed — at any interval.
2. **The GNSS gate charged one piece of evidence twice, then charged the wrong thing.**
   `GnssQualityScorer` fabricated `meanCn0DbHz = 0f` when no satellite was marked used, so a single
   out-of-phase `GnssStatus` snapshot (the callback is sampled independently of the fix stream)
   failed both halves of the gate at once: `satellitesUsed < 4` *and* `meanCn0 < 20`. Rejecting a
   fix on `satellitesUsed == 0` is self-contradictory to begin with — the platform had just
   delivered a fix, so a solution existed. And a 20 dB-Hz floor sits mid-distribution behind an
   athermic windscreen (20-28 dB-Hz), which is a whole category of ordinary driving, not the
   indoor/deep-canyon regime the gate was written for.
3. **Ultra-precision tightened the accuracy caps** to 30/25/15 m while raw GPS accuracy in a moving
   vehicle is routinely 25-35 m. On an identical stream, ultra rejected about four times more runs
   of 3 s or longer than standard: the mode sold as "the finest trace" produced the most holes.
4. **The bearing gate measured from the frozen anchor**, so it fed itself: every rejection kept the
   anchor in place, which widened the next fix's implied direction, which made the next rejection
   likelier (39 bearing rejections per 900 fixes at 4 m/s in a city crawl). Over a 7 s anchor gap
   the implied direction is not even the right question — the path has turns in it.
5. **Outlier recovery skipped the accuracy cap**, accepting on relocation confirmation alone a fix
   its neighbours would have been refused.

## Attempts

- **2026-09-11 — diagnosis by replay, not by reading.** Reading the gate chain suggested each gate
  was individually reasonable; only replaying the shipped pipeline over simulated fix streams
  (windscreen, city crawl, ultra vs standard on the same stream) ranked the causes and produced
  the numbers above. Worth repeating before retuning any of these thresholds.
- **2026-09-11 — rejected: relax the thresholds and stop there.** Would have hidden cause 1: the
  segment-break check measured gate activity rather than fix arrival, so *any* future gate, at any
  threshold, could fabricate a break again. Fixed at the source instead, with a second, honest
  break criterion added so a real blackout is still detected.
- **2026-09-11 — rejected: drop the GNSS gate entirely.** It does catch genuinely under-determined
  solutions. The defect was fabricating evidence (a `0f` mean) and reading an empty reading as a
  failure, not the gate's existence.

## Fix

Batch 0.18.1, branch `fix/track-gaps`:

- `lastConsidered` now advances for **every** fix past the absolute accuracy ceiling, whatever any
  later gate decides — segment breaks are measured on fixes *arriving*, as the KDoc always claimed.
  The ceiling is deliberately kept as the one exception (a 60 m fix is indistinguishable from no
  fix). Mitigation so a real blackout still breaks the segment: a second, interval-independent
  criterion on the time since the last **stored** point, `SEGMENT_BREAK_NO_ACCEPT_MILLIS = 60_000L`.
- `GnssQuality.meanCn0DbHz` is nullable and null when no satellite is used; `satellitesUsed == 0`
  is unknown, not a failure; `MIN_MEAN_CN0_DB_HZ` 20 -> 15. The absence-of-evidence rule is written
  down in `FixGates`'s class doc.
- The ultra accuracy set (`ULTRA_MAX/MOVING/STATIONARY`) and `PrecisionMode` are deleted:
  ultra-precision is a sampling mode (1 Hz + barometer, driven by `RecordingService`), never a
  filtering one.
- The bearing gate measures from the previously examined fix and stands down once that reference is
  older than `FixGates.BEARING_GATE_MAX_REFERENCE_AGE_MILLIS = 3_000L`.
- A recovered outlier runs the dynamic accuracy cap before the filter is re-seeded on it.
- Stage-1 diagnostics: `RecordingDiagnostics` / `RejectionCounters` / `DiagnosticsFormatter`,
  published in `RecordingSnapshot.diagnostics`.

## Recurrences

(none)

## How to recognise it next time

Expand the recording notification: its second line is the live tally,
`stored/seen · GNSS n · cap n · jump n · max n s`. On a healthy drive the ratio sits near 1 and
`max` near the polling interval. A `max` of several seconds names the hole; whichever of GNSS / cap
/ jump is climbing names the gate that made it. The per-reason counters behind those four groups
are in `RecordingSnapshot.diagnostics`.

## Links

- ADR `AGENTS/adr/0005-tracking-precision-pipeline.md` (the pipeline this regressed)
- `TODO.md` §8 (tracking precision, field validation)
