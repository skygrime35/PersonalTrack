---
symptom: "Trip started indoors draws a scribble at its start: a first segment of a few dozen fixes around the stay point, distance and moving time counted, although auto-pause engaged"
domain: recording
status: fixed
first_seen: 2026-10-19
last_seen: 2026-10-21
---
# Indoor start jitter kept by the auto-pause purge

## Symptom
Owner's preprod trip of 2026-10-21 (0.25.5, fused provider, a fix every 3 s, auto-pause on): the recording started
indoors; the first segment kept 23 fixes over 73 s, a 25 m scribble around the building, 27.5 m of distance and 40.7 s of
moving time, then a dashed join to the departure hours later. The 2026-10-19 trip had the same start on a smaller scale
(3 fixes, 9.8 m). Auto-pause did engage two minutes in and purged, but only the fixes after the scribble.

## Location
`recording/StationaryPurgeAnchor.kt` (`computeSafeAfterTs`), called by `FixPipeline.safePurgeAfterTs` on the pause edge
(`RecordingService.cleanUpStationaryJitter`).

## Why it matters
The purge never deletes before the last point the smoothed geometry reaches moving (0.3 m/s): a protection for real
movement stored before a stop. Indoors the fused provider reads exactly 0 m/s with a 0.1-rounded speed accuracy of about
2.4 m/s, so the smoother's zero-velocity update is weak, while the positions jump 15-20 m: the smoothed line follows the
jumps, reads them as motion, and the purge keeps everything up to the last jump.

## Attempts
- 2026-10-21, analysis candidate C2: purge back to the anchor whenever every point since it stayed within twice the
  drift radius and no reading was confidently over 1 m/s. Fixed the start but ate 2-3 m of real approach at real
  arrivals on the field trips (the anchor there is a point the walker arrived at). Not adopted.
- 2026-10-21, C3 = C2 only when the anchor is the current segment's first point: accepted (below).
- 2026-10-21, counting exact-zero pairs under a speed accuracy of 1 m/s or more as resting pairs at any cadence (the
  same signature in stops generally): bench blind, 9 m on one field trip; rejected (`TODO.md` §8).

## Fix
`StationaryPurgeAnchor.isJitterOnly`: when the anchor is the segment's first point, every later point lies within
`AMBIGUOUS_BAND_MULTIPLIER x max(15 m, 1.5 x accuracy)` of it and no reading is over `DOPPLER_RESUME_MPS` and over its
own speed accuracy, the purge boundary is the anchor. Bench scenario "indoor start" (`StartBearingScenarios`): drawn
while still 29.3 -> 4.0 m; decision 0.9987, HOLDOUT 1.0000. Field trips 10-21 and 10-19: the start keeps its first fix.

## Recurrences

## Links
ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md` (addendum 2026-10-21);
`DOCS/research/tracking-precision-2/improvement-loop.md` ("An indoor start and a placeholder bearing", step 1a);
`TODO.md` §8 (resting pairs); related: `2026-10-15-false-autopause-resume-indoors.md`.
