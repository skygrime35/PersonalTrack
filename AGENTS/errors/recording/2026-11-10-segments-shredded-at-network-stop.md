---
symptom: "auto-pause off, at a stop on network fixes (no speed, 80-100 m accuracy): a new segment every few minutes, 13 dashed joins in 40 min at the destination, short holes around fixes refused at the ceiling"
domain: recording
status: fixed
first_seen: 2026-11-10
last_seen: 2026-11-10
---
# Segments shredded at a stop on network fixes

## Symptom
Owner's 0.27.1 preprod field log (trip 18; aggregates only): 29 segments, 15 of them opened at a stop with auto-pause
off, 13 at the destination within 40 minutes and 2-3 during a long indoor stay, each at a hole of 16-54 s around 1-4 fixes refused at the
ceiling, between network fixes without a speed reading lying within their accuracy of each other.

## Location
`recording/TrackPointProcessor.kt` (`isStillHole`, `readsStill`).

## Why it matters
The still-hole bridge (2026-11-01) required a Doppler standstill on both sides; a network fix reports no speed, so
`readsStill(null)` was false and every such hole broke the segment.

## Attempts
- 2026-11-10: a side without a speed reading counts as still; the join within the larger accuracy and the 60 s limit
  stay the test. A side reading movement (the drive's breaks read 5.6-21 m/s) still breaks. Worked
  (`TrackPointProcessorTest`).

## Fix
`TrackPointProcessor.readsStill`: `speedMps == null` reads still.

## Recurrences

## Links
ADR 0006, addendum 2026-11-10; `recording/2026-11-09-still-phone-counts-at-sparse-cadence.md`.
