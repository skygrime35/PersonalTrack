---
symptom: "short real walks near a stay point (20 m out and back) drawn and credited 0 m, collapsed into a still stop under exact-zero readings"
domain: recording
status: worked-around
first_seen: 2026-11-15
last_seen: 2026-11-15
---
# Short walks under exact zeros swallowed by a still stop

## Symptom
Field trip 22 (0.28.0 field log, ultra 1 Hz, auto-pause off), 2026-11-15: several real walks of
about 20 m out to a parked car and back were drawn as nothing and credited 0 m and 0 min. The fused provider read exactly
0 m/s under a 1.2-2.7 m/s speed accuracy (or 0.4-0.96 m/s within it) while 2-3.5 m fixes stepped 1.5-2 m a second.

## Location
`stats/smoothing/StillStops.kt` (asserted stop), `stats/smoothing/PositionWalks.kt` (exact zeros excluded), fix in
`stats/smoothing/CoherentWalks.kt`.

## Why it matters
Owner principle (2026-11-15): a smooth, logical trajectory is a real movement, the app must follow it. The whole window was
one asserted stop (uncertain zeros over 60 s, ends close), and `PositionWalks` refuses windows of exact zeros.

## Attempts
- 2026-11-15: position coherence alone (the `PositionWalks` position tests with exact zeros allowed, 10 s or 20 s windows;
  a median-accuracy cap of 3-3.5 m; step-heading autocorrelation over 0.8). On the field logs of trips 14-22 every variant
  marks the owner's stationary nights: the provider walks its fixes indoors 15-50 m along straight 1-2 m steps at 1-2.4 m/s
  under the same exact zeros (2.5-2.9 m/s accuracy, 3.5-4 m fixes), 15 m per hour inside the owner's still windows without
  a cap, 3-6 m per hour with one, several hundred metres per hour over unlabelled nights. Bearing agreement alone (readings
  whose bearing follows the displacement) is no better: about 1 100-2 100 such readings per night trip during a long indoor stay. Vertical
  accuracy separates the 11-15 walk (1-2 m) from some nights (50 m) but not others (2-3 m). Rejected.
- 2026-11-15: seed and chain without a speed-accuracy bound: bench and field-log replays clean, but the periods matrix
  (every delivered fix, auto-pause off) drew a 62-81 m walk on a stationary night of trip 14: 1.4-1.5 m/s readings
  along the fixes' own path under a 2.9-3.3 m/s accuracy, a perfect seed. Longer seed windows (15 s, 20 s) lose the real
  walk's seeds. Bound added (fix below).

## Fix
`CoherentWalks`: a seed needs the Doppler's own direction (half the readings at 0.3 m/s or more under a 2.5 m/s speed
accuracy or better, with a real bearing within 45 deg of the chord) on a 10 s window passing the position tests; 20 s windows passing them under uncertain readings then
chain forward within 60 s. Marked like a position walk. A walk wholly under exact zeros still rests (open, `TODO.md` §8).

## Recurrences

## Links
ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md` (addendum 2026-11-15); `TODO.md` §8; record
`2026-10-21-indoor-walk-cut-under-still-doppler.md`; `AGENTS/GLOSSARY.md` (Coherent walk).
