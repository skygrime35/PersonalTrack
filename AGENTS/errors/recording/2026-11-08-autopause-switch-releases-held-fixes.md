---
symptom: "auto-pause switched off while paused stores 10-70 min of past stillness (resume rel up to 600), phantom segments at home; switched back on, auto-pause engages on the very first fix (anchor hours old) and can purge back to a segment start"
domain: recording
status: fixed
first_seen: 2026-11-08
last_seen: 2026-11-08
---
# Auto-pause setting switch releases held fixes and pauses on a stale anchor

## Symptom
Owner's 0.26.0 preprod field logs with the random settings mode (trips 14, 15, 16; aggregates only). Trip 14 (at home but
for a 100 m walk to a shop): 23 pauses, 22 of them engaged on the first fix after auto-pause was switched on, and every
one of the 23 resumes was the switch off, releasing 9 831 held fixes in all (up to `MAX_HELD_FIXES` = 600 at once): three
phantom segments of stillness at home, about 1.8 km and 32 min of the trip's 5.2 km and 92 min. Trip 15: 11 instant pauses,
4 888 fixes released by switch-off; one instant pause mid-walk (Thu 11-05 11:13:05, segment break, resumed 33 s later).
Trip 14 Sun 11-01 22:44:27: switched on during the walk back from the shop, it paused at once on the anchor of 15:30:31,
42 m out; the return leg stayed held, then was evicted from the held buffer before the switch off at 00:12:17.

## Location
`recording/FixPipeline.kt` (`autoPauseEnabled`, `onFix`, `departure`), `recording/AutoPauseDetector.kt` (`reset`).

## Why it matters
`onFix` skipped the detector while auto-pause was off (`autoPauseEnabled && autoPause.onFix(...)`) and read a switch off
while paused as a resume: `departure()` found no fix at the stop before the (stale) departure start and released the whole
held buffer. Switched back on, the frozen detector judged the first fix against an anchor minutes to hours old: past the
pause delay at once, paused, with that anchor as the purge's input (`StationaryPurgeAnchor`: at a segment's first point
the jitter-only rule purges back to it). `AutoPauseDetector.reset()` existed but was never called.

## Attempts
- 2026-11-08: owner decision (product, final): switched off while paused means "record from now". The setter of
  `FixPipeline.autoPauseEnabled` now resets the detector and clears the held buffer on every change; the next fix then
  resumes with nothing to release and opens the new segment, and detection restarts from it (fresh anchor, pause delay
  and purge anchor). Worked first time (`AutoPauseToggleTest`).

## Fix
`FixPipeline.autoPauseEnabled` setter: `autoPause.reset()` and `held.clear()` on each change. Field-log replay of the three
archives: trip 14 5.180 -> 3.391 km, 92.4 -> 60.2 min; switch-off releases 9 831 / 4 888 / 0 -> 0, instant pauses after a
switch-on 22 / 11 / 0 -> 0; every replay divergence from the 0.26.0 app sits within 167 s after a switch-on or at a
switch-off resume. The comparison now also checks the released counts (`release_mismatches`), which the fates alone
did not show. The criterion's phantom count on trip 14 reads 3 -> 6: every one is stillness stored while auto-pause was
off (0-45 m counted each), which the switch-on pauses used to merge into a neighbouring segment; recording it is what
auto-pause off means. Remaining limit: a walk back the detector reads as stillness (Doppler <= 0.4 m/s, positions about 0.25 m/s)
still pauses 2 minutes after the switch-on and is purged or held like any such creep (22:45:49-22:47:05 of the shop walk).

## Recurrences

## Links
ADR 0006 addendum (2026-11-08), `TODO.md` § 8, `DOCS/research/tracking-precision-2/bench.md` ("Field log"),
`AGENTS/errors/tooling/2026-11-08-fieldlog-replay-diverges-at-settings-switch.md`.
