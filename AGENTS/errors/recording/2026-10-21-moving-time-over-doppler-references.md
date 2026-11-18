---
symptom: "trip moving time minutes above the Doppler references; pairs touching fixes without speed counted whole; short vehicle stops counted as moving"
domain: recording
status: fixed
first_seen: 2026-10-21
last_seen: 2026-10-21
---
# Moving time above the Doppler references on a mixed-cadence day trip

## Symptom
Owner's preprod trip of 2026-10-21 (10.6 h, 3 s / 7 s / ultra 1 Hz with sub-second fused extras): stored moving time 77.11
min against Doppler references of 67.36 (both ends of a pair at 0.5 m/s or more) to 71.79 min (either end). The
2026-10-13 ultra trip read 44.60 min against 40.66-41.94.

## Location
`stats/smoothing/SmoothedTotals.kt` (`pairMovingMillis`, `restingPairs`), `RunInputs.kt` (`dopplerStill`),
`ShortStops.kt`, `LiveSmoothedTotals.kt`.

## Why it matters
Three mechanisms, found by attributing every pair's moving time against the references (analysis scripts outside the repo):
1. A pair touching a fix without speed fell back to the "no Doppler" gap rule and counted its whole time (3.56 min, 0.48 in
   the reference), and the fix cut the Doppler stillness and the resting run around it, so an indoor stop broken by network
   fixes drew a scribble that counted as motion (the 3-minute episode: 3.05 min, 132 m).
2. A vehicle's short stops (5-15 s at lights, exact zeros on frozen fixes) and every stop at 3 s or 7 s never reach the
   dense 15 s resting run; the smoothed line coasts through them at 0.3-0.7 m/s.
3. Not a defect: Doppler dips the positions cross at travel speed (the provider holds its position under exact zeros, then
   catches up in one step) are real motion the "either" reference misses (1.0 min on the day trip).

## Attempts
- 2026-10-21: candidate B (one end with a speed suffices): day 77.11 -> 76.01; no bench effect. Superseded by judging every
  pair once the trip carries a Doppler speed (75.66).
- 2026-10-21: run length or Doppler alone at 3 s / 7 s (the 2026-10-15 attempts) broke real walks; uncertain zeros (exact 0
  under a speed accuracy of 1 m/s or more) as still pairs of the resting run cut a scenario's walk out (distance -0.2 ->
  -2.4 %) and real walks read such zeros too: rejected.
- 2026-10-21: the positions as the discriminator (`ShortStops`) for distance and moving time: HOLDOUT 1.0023, rejected; for
  moving time only: accepted.

## Fix
Fixes without speed passed over by the stillness and the resting run, pairs judged on the geometry when the trip carries
Doppler, confirmed short stops count no moving time (`improvement-loop.md`, "Moving time, dense drift and a pull-away", item
1). Day trip 72.73 min (a reference counting the crossed dips reads 72.80), 10-13 42.78 min.

## Recurrences
(none)

## Links
ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md` (addendum 2026-10-21, day trip); `TODO.md` §8 (resting pairs);
`AGENTS/errors/recording/2026-10-14-live-distance-creeps-during-indoor-stop.md`.
