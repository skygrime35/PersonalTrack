---
symptom: "smoothed trace folds a roundabout into a self-overlapping spike and cuts corners while the raw view draws the loop; device or emulator sends bearing 0 (or frozen, random) with a non-zero speed"
domain: recording
status: fixed
first_seen: 2026-10-12
last_seen: 2026-10-12
---
# A wrong bearing stream steers the smoothed track

## Symptom
Android emulator, 0.22.0, smoke drive `smoke/car_route.csv` at 7 s (10 m/s, right-angle corners,
a 40 m roundabout of about 4 fixes per loop): trip detail with "Smoothed tracks" on draws the
roundabout as a spike folded onto itself and the corners unrounded; with it off the loop is there.
`adb emu geo fix` cannot set a course: every fix with a speed arrives with bearing 0.

## Location
`stats/smoothing/RunInputs.kt` (Doppler vector built from speed and bearing),
`stats/smoothing/ConstantVelocityRts.kt` (`dopplerUpdate`), `stats/smoothing/ProcessNoise.kt`
(manoeuvre noise from Doppler changes).

## Why it matters
The Doppler vector is the most confident direction measurement the smoother has (cross-track sigma
about 1 m/s at 10 m/s). A bearing that is not one pulls the whole first pass along the wrong
direction, and the robust reweighting, whose residuals are taken against that first pass, does not
recover. Any device with a zeroed, frozen or default bearing would get the same wrecked trace.
Reproduced on the JVM (`eval/BadBearingTraceTest`): cross-track p95 6.6 m (sound) -> 15-32 m, corner
depth mean 10.7 -> 36 m, roundabout loop area 87 % -> 0-21 % at 7 s.

## Attempts
- 2026-10-12: per-fix demotion (a bearing more than 45 deg outside the bracket of two raw-position
  chord headings, with a rejected neighbour, becomes speed-only): fixes the synthetic cases, but on a
  real Samsung A52 (biased, frozen positions) it drops bearings that were right; TUNING walking
  heading jitter +17.6 %. Rejected.
- 2026-10-12: same test, stream verdict (all bearings of the window demoted when a quarter of the
  tested ones are rejected), chords checked against the Doppler distance: real data unchanged, the
  synthetic cases fixed. First version tested every fix: +46 % smoothing time at 1 s; one test per
  5 s brings it back within noise. Kept.

## Fix
`stats/smoothing/BearingConsistency.kt`, wired in `RobustTrackSmoother.smoothWindow` (count pass over
every run, then smoothing) and `RunInputs.completeLoad`; constants in `SmoothingModel`. Emulator
re-check: `/home/ubuntu/tools/personaltrack-emu/runs/fix-bearing/car-detail-smoothed.png` draws the
loop like the raw view.

## Recurrences

## Links
ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md` (addendum "a broken bearing stream");
`DOCS/research/tracking-precision-2/improvement-loop.md` (bearing robustness); `TODO.md` §8 (raw
view still curves with the stored bearing; live tail verdict per window).
