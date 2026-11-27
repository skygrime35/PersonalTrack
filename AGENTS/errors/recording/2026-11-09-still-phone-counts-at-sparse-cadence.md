---
symptom: "auto-pause off: a phone lying still counts 160-230 m and 3-4 min of moving time per hour at 3-12 s, the line scribbles 10-60 m loops; at night the position jumps 130-210 m and the line follows"
domain: recording
status: fixed
first_seen: 2026-11-08
last_seen: 2026-11-09
---
# A still phone counts distance and draws loops at sparse cadence

## Symptom
Owner's 0.26.0 field logs (trips 14-16, auto-pause off periods): during a long indoor stay 180 / 163 / 226 m and 3.2 / 2.9 / 3.7 min of
moving time per hour at 3 / 7 / 12 s (85 m, 1.3 min at 1 Hz); a 30 m loop drawn while the phone lay on a table (trip 15); night jumps of 130-210 m for 15-136 s under exact-zero readings (trip 14).

## Location
`stats/smoothing/StillStops.kt`, `RunInputs.kt` (`stillStop`, `markStops`), `RobustTrackSmoother.kt` (run bridging, tail
context), `LiveSmoothedTotals.kt` (history kept for the context).

## Why it matters
The long stillness needs every reading under 0.5 m/s and drift under 30 m a minute, resting pairs need 1 Hz. During a long indoor stay the
fused provider reads exact zeros under a 1.8-6 m/s speed accuracy while its fixes sweep 30-200 m, and network fixes
without speed every 20 s cut the smoothing run, so each piece was smoothed apart and the joins counted.

## Attempts
- Quiet windows alone (positions within max(15 m, 2x accuracy) for 2 min): stationary 180 -> 113 m/h only.
- Plus every exact zero as an asserted stop: TUNING walk distance error +13 / +37 % (the bench walks' GNSS stops):
  rejected; restricted to uncertain zeros (speed accuracy 1 m/s or more).
- Collapse to the raw median after smoothing, with edge pairs resting: ate the walk out of a stop (walk-flp 3 s 1.065):
  rejected; replaced by marking stops as long stillness before smoothing, bridging their gaps.
- A GNSS fix at 1 m pinned a 12 s stop 52 m off: position variance floored at the stop's median.
- Bridging two stops the fixes loop between (5 minutes at most, readings within 1.5x their speed accuracy): probe only,
  13-25 % of the stationary residual, not kept (a loop is known at its return, after the live tail froze its pairs).
- Live totals counted 3 times more than stored during a long indoor stay: the tail window now follows a bridged stop back and keeps 120 s
  of context.

## Fix
`StillStops` (quiet windows plus asserted stops of uncertain zeros), folded into the long stillness. Bench decision
0.9997, TUNING / HOLDOUT 1.0000, hard constraints OK; stationary m/h 180 / 163 / 226 / 85 -> 28 / 28 / 33 / 29.

## Recurrences

## Links
ADR 0006 addendum (2026-11-09), `TODO.md` § 8, `AGENTS/GLOSSARY.md` (Still stop).
