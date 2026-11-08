---
symptom: "field-log replay disagrees with the app at settings switches: held>stored, stored>duplicate, stored>held, interval_mismatches > 0"
domain: tooling
status: fixed
first_seen: 2026-11-08
last_seen: 2026-11-08
---
# Field-log replay diverges from the app at random-mode settings switches

## Symptom
`run_owner_trip.sh` on a 0.26.0 preprod trip archive with the random settings mode on: `fieldlog.agree` 83 547 of
83 562, `disagree {held>stored: 5, stored>duplicate: 5, stored>held: 5}`, `interval_mismatches` 22, 4 stored points on
each side only. Every differing fix sat at a settings switch.

## Location
`app/src/test/kotlin/com/personaltrack/eval/FieldLogTrip.kt` (`schedule`, `settingsPerFix`),
`FieldLogComparison.kt`, `OwnerTripReplay.kt` (recorder path); on the phone `RecordingService.observeSettings`.

## Why it matters
The replay must reproduce the app exactly, or a divergence cannot be told from a bug. `RecordingService` applies the
interval, auto-pause and ultra-precision from three separate collectors, and `FieldLogSession` logs the `settings`
record from a fourth: one or two fixes delivered after the record still ran under the old settings (their logged `int`
says so). The replay switched at the first fix delivered after the record, keyed on fix time; a switch also makes the
provider re-deliver a fix with the same time, which a time-keyed schedule cannot split.

## Attempts
- 2026-11-08: schedule entries from the first fix delivered after each record (the 0.26.0 tooling): 15 differing fixes.

## Fix
`FieldLogTrip.settingsPerFix`: one settings entry per delivered fix, switching at the first fix after the record whose
logged interval is the new effective one (or the first fix after it when the effective interval does not change);
the recorder replay reads it by index. The three 0.26.0 logs (190 685 fixes) then agree on every decision; the only
stored-set difference left is a trip's last 9 fixes, lost from the log by a process kill before its 30 s flush.

## Recurrences

## Links
`DOCS/research/tracking-precision-2/bench.md` ("Field log"), ADR 0007, `FieldLogTripTest`.
