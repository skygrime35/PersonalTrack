---
symptom: "ultra-precision walk with 2-3 fixes a second drawn 10-18 m beside its own 3-4 m fixes"
domain: recording
status: open
first_seen: 2026-10-21
last_seen: 2026-10-21
---
# A 2-3 Hz walk drawn beside its own fixes

## Symptom
Owner's preprod trip of 2026-10-21, ultra-precision: on a walk where the fused provider delivered 2-3 fixes a second, the
smoothed line ran up to 18.2 m from fixes reporting 3-4 m for about 30 s.

## Location
`stats/smoothing/RunInputs.kt` (`correlationInflation`, `velocityInflation`), `ConstantVelocityRts.dopplerUpdate`,
`RobustReweighting`.

## Why it matters
The walk's Doppler bearings read 15-30 deg off the path for 40 s. Sub-second fixes had their position variance inflated for
their correlation (x7.5 at 0.4 s) but not their Doppler, so the line followed the biased bearing; once it had left the
fixes by a few sigma, the robust reweighting down-weighted them (0.2-0.3) and the drift held.

## Attempts
- 2026-10-21: Doppler variances x the positions' factor everywhere (candidate A): bench walk fixed, real 1 Hz walks' heading
  jitter +18.8 % (hard constraint). Cross-track only: +22.4 %.
- 2026-10-21: x max(1, c / 3) (A1): restores the 1 Hz balance only; trip 16.9 m.
- 2026-10-21: x max(1, c - 2 x 3 / c), 1 at 1 Hz, near c below a second: accepted; trip 12.9 m, bench 12.9 -> 5.1 m.

## Fix
Partial (`improvement-loop.md`, "Moving time, dense drift and a pull-away", item 2): `RunInputs.velocityInflation`. The
remaining 12.9 m is the bias at the 1 Hz balance: open in `TODO.md` §8 (a biased Doppler bearing on a walk).

## Recurrences
(none)

## Links
ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md` (addendum 2026-10-21, day trip, item 3); `TODO.md` §8.
