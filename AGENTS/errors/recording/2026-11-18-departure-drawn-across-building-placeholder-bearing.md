---
symptom: "a car's departure at 3 s drawn diagonally across a building, up to 47 m off its fixes; the first two moving readings at 5.5-6 m/s point east (90.3, 95.3 deg) while the car drove north"
domain: recording
status: fixed
first_seen: 2026-11-17
last_seen: 2026-11-18
---
# A departure drawn across a building after the provider's near-90 placeholder bearings

## Symptom
Owner's trip 25 (0.29.1 field log, 3 s, auto-pause on, ultra off; aggregates only): leaving a car park, the car drove
about 80 m north along its west side, then east along the street (owner's own drawing). The drawn line went east first,
then north 28 m east of the fixes, across the shop building (offset 47 m at the third moving fix, 42 m at the fourth).
Distance and moving time were unaffected.

## Location
`stats/smoothing/FakeBearing.kt` (read by `RunInputs.loadVelocity`, `RobustTrackSmoother.copyRaw`, `CoherentWalks`).

## Why it matters
The first moving fix read 6 m/s (0.25 m/s accuracy) at 90.3 deg, the next 5.5 m/s at 95.3 deg; the field log gives them
bearing accuracies of 180 and 73.5 deg (no direction). The fix after them, 22.5 m accurate, was pulled east too (the
provider integrates its own velocity), so the Doppler constraint, the tightest measurement of direction, drew 30 m of
eastward travel; the robust reweighting then gave up the two correct fixes on the west side (weights 0.34, 0.22). The
existing placeholder rule (`FakeBearing`) only knew exactly 90.0 carried back to a fix without speed: this chain opened
after a fix with a speed but no bearing, at 90.26 deg.

## Attempts
- 2026-11-18: dropping only the 90.3 opener (placeholder within 0.5 deg, opener after a fix without bearing): offset
  47 -> 34 m, still across the building (the 95.3 reading kept pulling east).
- Not taken: a chord test at departures (the bearing against the next fixes' displacement): the next fix was biased the
  same way, the chord that contradicts the readings needs fixes 20-30 s later, and weighting by the bearing accuracy
  needs a field Room does not store (`TODO.md` §8).
- `StartJumps` / `CoarseFixes`: not the cause (the 58 m step was real, the fixes before it were wrong; every fix had a
  speed).

## Fix
Field logs of trips 14-25: chain openers (first bearing after a fix without speed or bearing, or a segment's first fix)
within 0.5 deg of 90 carry a 180 deg bearing accuracy (633 openers, 10th percentile 180), and the chain's next bearings
staying within 10 deg of 90 too (median 180, 10th percentile 96 on the second). `FakeBearing` now marks such an opener
and its continuation within 10 deg of 90, for 30 s at most, as speed-only readings (`FakeBearingTest`,
`PlaceholderDepartureTest`: a synthetic L-shaped exit 15.1 -> 2.3 m off, a real diagonal, eastward and walking-turn
departure within 0.2-1.3 m).

## Recurrences

## Links
ADR 0006, addendum 2026-11-18; `recording/2026-11-11-departure-start-dragged-to-road.md` (the same car park's exit at
1 Hz, drawn as a straight join); `TODO.md` §8 (bearing accuracy not stored).
