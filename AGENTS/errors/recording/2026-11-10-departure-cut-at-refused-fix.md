---
symptom: "paused departure released late (rel 1) at 12 s: the drive's first 600 m missing, a fix refused at the ceiling (acc > 100 m) between two held fixes 38 s apart"
domain: recording
status: fixed
first_seen: 2026-11-10
last_seen: 2026-11-10
---
# Paused departure cut at a fix refused at the accuracy ceiling

## Symptom
Owner's 0.27.1 preprod field log (trip 18, 12 s, auto-pause on; aggregates only): a car departure resumed with `rel 1`,
its stored start about 800 m into the drive. Between the still fix at the stop and the first fast held fix lay one
delivered fix at 136 m accuracy, refused at the ceiling; the two held fixes around it were 38 s apart.

## Location
`recording/FixPipeline.kt` (`onFix`, `departure`), `recording/TrackPointProcessor.kt` (`process`).

## Why it matters
`departure()` never releases across a hole (a gap over `segmentGapMillis`, 36 s at 12 s) and measured holes on the held
list only. A refused fix returned before `hold()`, so one cell-grade fix made a 38 s "hole" although the provider never
stopped delivering; `DepartureStart` stage 1 (chord over half the Doppler integral) would have accepted the still fix.

## Attempts
- 2026-11-10: holes measured on the delivered stream: the fixes refused at the ceiling while paused are kept as
  timestamps (`heldRefusedTs`) and count as deliveries in `departure()`. The release then reached the still fix but the
  processor broke a segment at the same 38 s gap (stored-to-stored rule); released fixes now pass
  `deliveredThroughout`, which bridges a gap of up to 60 s (`MAX_MOVING_GAP_MILLIS`). Worked (`FixPipelineTest`).

## Fix
`FixPipeline.holeBetween`, `heldRefusedTs`; `TrackPointProcessor.process(deliveredThroughout)`. Not changed: a moving
recorder's segment rule (a run of refused fixes still breaks the segment as before).

## Recurrences

## Links
ADR 0006, addendum 2026-11-10; `recording/2026-11-01` departure work (`DepartureStart`).
