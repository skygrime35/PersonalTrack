---
symptom: "Auto-pause resumes indoors while the phone lies still: short segments of indoor scribble around a stop, distance and moving time counted while stationary (3 s interval, fused provider)"
domain: recording
status: fixed
first_seen: 2026-10-15
last_seen: 2026-11-01
---
# False auto-pause resumes indoors

## Symptom
Owner's preprod trip of 2026-10-15 (0.25.1, a fix every 3 s, auto-pause on, fused provider; private
analysis, aggregates only): eight segments where three trips and stops were expected. Three of them
(127 fixes, 116 m of smoothed scribble) started during a long indoor stay while the phone lay still, two more were short
blips (in an indoor venue, and during a long indoor stay before the recording stopped). Each resumed the pause on a provider glitch:
2-3 fixes reading 2-4 m/s (with a pessimistic speed accuracy of 2.7-4.1 m/s) while the positions jumped
15-45 m, then exact zeros as the positions drifted back; or a drift past the radius on fixes whose own
Doppler read 0. After a resume, everything until the next pause (2 min later) was stored, and since 0.25
the held fixes too.

## Location
`recording/AutoPauseDetector.kt` (resume rules), `recording/FixPipeline.kt` (`departure`).

## Why it matters
The resume rules were the re-anchor rules: two fixes over 1 m/s, or one fix past twice the drift radius.
At 3 s two fixes are 6 s, within a glitch's length; the Doppler median of 5 readings (15 s at 3 s) is
outvoted by a 3-fix burst, so it no longer vetoes the drift. A false resume costs a scribble, a segment
break on the map, distance (+1.2 % on the trip) and moving time (+5 %).

## Attempts
- 2026-10-15: a paused resume confirmed over 8 s (a Doppler streak of 3 fixes over 1 m/s, or a drift
  streak past the radius with 2 fixes past twice it, broken by any fix reading a still Doppler), the
  departure released from the last held fix within the radius, or from the last still one when none is.
  The glitches no longer resume, but the bench's real walks regressed past the hard constraints (TUNING
  walk 1 s corner mean +6.0 %, heading jitter +6.2 %): during the 8 s confirmation a walker leaving round a
  bend came back within the radius, and the release started there, cutting the start of the departure.
- 2026-10-15: the departure anchored at the first fix of the confirming streak: walks restored. The
  release from the last still fix when none is within the radius cut real departures whose Doppler read
  under 0.5 m/s as the walker set off (OnePlus Nord 2 and Xiaomi 11 at Hervanta: a break added, cross p95
  10.3 -> 11.7 m at 7 s): dropped. Two more variants (release from the last still fix within the radius;
  a Doppler streak of moving readings) changed many more real cases both ways: dropped.

- 2026-10-20: a paused reading with speed <= its speed accuracy excluded from the Doppler streak (breaking
  it) and vetoing the drift streak everywhere: the bursts no longer resume, but a slow pull-away lost the
  metres before its first certain reading, and a walker whose readings stayed uncertain could not resume
  until they recovered (never, if they did not). Refined (below).

- 2026-11-01 (final wave): the 30 s gate cost real departures their start (a car curving out of its space within the
  stop's radius, the walk to the car before a wait). Releasing every moving fix within the radius broke the held-out 1 Hz
  walks (heading jitter +16-20 %, frozen or jittering positions under a moving Doppler). Kept: `DepartureStart`, positions
  must confirm (chord >= half the Doppler integral, > 2x accuracy), and an earlier move before a wait shorter than the
  pause delay is released only with a confirmed departure after it. A short move alone (under 30 s) still never resumes:
  the 1 Hz night bursts read 5-12 m accuracy, 10-38 m chords in 6-14 s, only their speed accuracy (0.38-0.95 against
  0.21-0.30 for real short walks, one phone) separating them.

## Fix
`AutoPauseDetector`: while paused, a resume needs a streak lasting `RESUME_CONFIRM_MILLIS` (8 s): at least
3 consecutive fixes over 1 m/s, or consecutive fixes past the radius that no still Doppler vetoes (its
own reading under 0.5 m/s, or the median) with at least 2 past twice the radius. Before a pause the
reactive rules stay (they only postpone a pause; stricter, they would pause stop-and-go traffic).
`FixPipeline.departure` starts at the last held fix within the radius at or before the first fix of the
confirming streak (`departureStartMillis`). Bench: the new FLP glitch stop (3 s, auto-pause on) 3 -> 2
segments, 62.9 -> 2.2 m drawn while still, distance +7.1 -> +1.7 %; hard constraints held. Field trip
replay: 8 -> 3 segments, every false resume gone, both real departures kept (joins 11.6 and 12.6 m from
the stop). Tests: `AutoPauseDetectorTest`, `FixPipelineTest`.

2026-10-20 (recurrence): while paused, an *uncertain* reading (speed <= its reported speed accuracy) is
neutral for the Doppler streak, vetoes the drift streak within twice the radius, and past it counts toward a
drift streak that must then last `UNCERTAIN_RESUME_CONFIRM_MILLIS` (16 s); a Doppler departure starts at the
first fix of its run of readings over 1 m/s. `FixPipeline` passes `speedAccuracyMps`. Bench: new burst stop 5
-> 2 segments, 131 -> 3.7 m drawn while still; guards (slow car pull-away, walker under a large accuracy) keep
their resume and departure; real cells identical. Field trip 2026-10-19 replay: 8 -> 4 segments, the four
indoor resumes gone. Tests: `AutoPauseDetectorTest`, `PausedResumeScenarioTest`.

2026-11-01 (second recurrence): the paused confirmation lasts 30 s (exact-zero walking dips up to 12 s neutral); a Doppler
resume also needs the fixes moved past max(15 m, twice their median accuracy) since its run began, at a median accuracy of
20 m or better (`RecentFixes`); before a pause a Doppler re-anchor needs the same displacement over 20 s; the 16 s uncertain
drift confirmation is folded into the 30 s one. `FixPipeline` holds 600 fixes, never releases across a hole, never counts a
fix without speed as at the stop. Bench: 3 s night 7 -> 2 segments (+134.5 -> +0.6 %), 1 Hz night pauses, garbage bursts 5 ->
2 segments. Owner 9-day trip: both nights 44 segments -> none. Tests: `AutoPauseDetectorTest`, `FixPipelineTest`,
`NightScenarioTest`, `PausedResumeScenarioTest`.

## Recurrences
- 2026-10-19 (owner's preprod trip, 0.25.2, 3 s, auto-pause on): four false resumes during a long indoor stay past the 8 s
  confirmation, on bursts of 4-5 fixes at 1.0-2.4 m/s lasting 9-15 s whose reported speed accuracy (2.7-7.6
  m/s) was at or above the speed; 8 stored segments where 4 were expected. Attempts and fix below (dated
  2026-10-20).
- 2026-10-22 -> 2026-10-30 (owner's 9-day preprod trip, 0.25.10, 3 s then ultra 1 Hz, auto-pause on): stationary through
  two nights, 44 resumes, 44 segments, 10.5 km and 130 min of moving time. Bursts of 1-4 m/s for 9-30 s with a confident
  speed accuracy (0.2-1.0 m/s), the fused positions moving with them 30-90 m at a 15-50 m accuracy; at 1 Hz, 1-5 s bursts
  every minute or two re-anchored an unpaused detector so it never paused (27-minute segments). Tried first: the
  speed-and-bearing integral against the position displacement over 20 s: no separation (the provider integrates its own
  velocity; 44 of 44 night resumes agree within 0.5). Fix dated 2026-11-01 above.

## Links
ADR 0006 addendum of 2026-10-15, `DOCS/research/tracking-precision-2/improvement-loop.md` ("3 s cadence
with auto-pause", item 1), `DOCS/research/tracking-precision-2/bench.md` (scenario addition of 2026-10-15). Recurrence: ADR 0006 addendum
of 2026-10-20, `improvement-loop.md` ("Paused resumes and the speed accuracy"), `bench.md` (scenario addition of
2026-10-20).
