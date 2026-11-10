---
symptom: "driving at 12 s: network fixes without speed at exactly 100 m accuracy drawn 37-41 m from their raw position, 118-146 m off the line their GNSS neighbours draw; a 169 m needle"
domain: recording
status: fixed
first_seen: 2026-11-10
last_seen: 2026-11-10
---
# Network fixes bend the drawn line while driving at a sparse cadence

## Symptom
Owner's 0.27.1 preprod field log (trip 18, 12 s; aggregates only): 96 stored fixes without speed at 100.0 m accuracy;
amid GNSS fixes reading 5-9 m and 10-21 m/s, two of them pulled the drawn line far off its neighbours' chord and the
criterion found a 169 m out-and-back needle.

## Location
`stats/smoothing/RunInputs.kt` (`loadMeasurements`), new `stats/smoothing/CoarseFixes.kt`.

## Why it matters
Weighted by its own 100 m sigma such a fix still counts: 12 s between fixes lets a car's constant-velocity model wander
about 200 m, so the smoother followed it. A starting weight alone (`KinematicJumps`, `IsolatedFixes`) does not last: the
reweighting normalises residuals by the nominal sigma and restores a 1.5-2.3 sigma fix to full weight.

## Attempts
- 2026-11-10: read-time rule (the recorder ceiling unchanged): a fix without speed whose accuracy is at least 5x that of
  the nearest fix with a reading on each side, both moving, gets the minimal weight and its nominal variance divided by
  it, for every pass. Inactive without moving GNSS fixes on both sides (indoors, network-only stretches, stops).
  First replay of trip 18: no effect at all. At 12 s deliveries arrive 13-18 s apart and a gap over 15 s
  (`SmoothingModel.MAX_GAP_MILLIS`) cuts the smoother's run: the coarse fix was a run's last fix (drawn where it lies) and
  the neighbour search, bounded to the run, found no fix after it. The neighbours are now searched across run cuts within
  the segment, and a coarse fix in a run too short to smooth (1-2 fixes, drawn raw: 23:20:08, 227 m off its neighbours'
  line, between deliveries 13 and 16 s apart) is drawn on the line between its nearest non-coarse neighbours, at their
  interpolated velocity (`IsolatedFixes`).

## Fix
`CoarseFixes.apply`, called after `KinematicJumps` in `RunInputs.loadMeasurements`, and `CoarseFixes.isCoarse` in
`IsolatedFixes.isIsolated` (`CoarseFixesTest`).

## Recurrences

## Links
ADR 0006, addendum 2026-11-10; `recording/2026-10-12-needles-at-breaks.md`.
