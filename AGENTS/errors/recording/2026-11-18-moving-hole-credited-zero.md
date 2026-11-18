---
symptom: "a drive of several kilometres credited 0 km: the GPS position froze for minutes (same point, exact-zero speed, good claimed accuracy) and the gaps around it lasted over 60 s, so the dashed joins counted nothing"
domain: recording
status: fixed
first_seen: 2026-11-16
last_seen: 2026-11-18
---
# A drive across a frozen GNSS position credited nothing

## Symptom
Owner's trip 24 (0.29.1 field log, 12 s, auto-pause off, 16 November; aggregates only): a car drive of about 7 minutes
was drawn as dashed joins and credited 0 km and almost no moving time. Between the stored fixes the provider delivered
fixes past the 100 m ceiling (110-1150 m accuracies, refused) and, after one real fix reading 20.5 m/s, four minutes of
fixes at that same position under exact-zero readings with claimed accuracies of 1.2-11.6 m.

## Location
`stats/smoothing/SmoothedTotals.kt` (`pairDistanceMeters`: a segment change over 60 s counted 0), the stored and live
totals (`LiveSmoothedTotals`), `core/TrackSegments.kt`, `recording/TrackPointProcessor.kt`.

## Why it matters
The 60 s limit (ADR 0006, 2026-10-12) existed so an auto-pause, a resume or a merge added no distance; it also dropped
every hole crossed while moving. The frozen fixes looked like a stop to every rule (exact zeros, good accuracy, the same
position): the trap is that a still fix right after a fast reading is physically impossible, not that it looks still.
The stored points did not record why a segment broke, so a resume or a restart was indistinguishable from a hole.

## Attempts
- 2026-11-18: chord credit on the implied speed alone: credits a resume after travelling elsewhere; rejected for an
  explicit interruption marker (segment step of two) plus motion evidence on one side.
- 2026-11-18: motion evidence required on both sides: trip 24's holes start from frozen or parked fixes and end parked,
  nothing credited; one side suffices, a frozen run counting as evidence.
- 2026-11-18: a minimum chord speed of 0.8 m/s: the synthetic winding walk crosses its 3 minute silence at 0.77 m/s of
  chord at 7 s and lost it; 0.5 m/s kept (an auto-pause join is 0.1-0.25 m/s).
- Exact position repeats alone as the frozen signature: a parked phone repeats its position exactly too (trip 24 at 1 Hz,
  minutes of identical fixes while parked); the stopping distance from the opener's reading separates them.

## Fix
`stats/smoothing/HoleChords` (owner decision 2026-11-18, ADR 0006 addendum): a hole over 60 s crossed while moving counts
its chord and its span; a frozen run's pairs rest and a hole leaving it is measured from its opener. Resumes, service
restarts and merges step the segment by two (`INTERRUPTION_SEGMENT_STEP`) and are never credited. `HoleChordsTest`,
`TraceContinuityTest` (3 minute silence walk -14.2 -> -4.9 % at 7 s).

## Recurrences

## Links
ADR 0006, addendum 2026-11-18; `TODO.md` §8 (closed item "A hole over 60 s drops its straight-line distance").
