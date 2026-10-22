---
symptom: "indoor walk cut by the drawn line, stop parked 15-20 m off the fixes' cluster, Doppler about 0.1 m/s while the fixes walk"
domain: recording
status: fixed
first_seen: 2026-10-13
last_seen: 2026-10-21
---
# A walk under a still Doppler cut by the stop collapse

## Symptom
Owner's trips of 2026-10-13 (1 Hz) and 2026-10-21 (ultra), climbing gym: the drawn line stopped short of the indoor walk,
cut its corner, and held the stop 15-20 m from where the fixes clustered (the locker). Fifth item of the revised stop
criterion failed on both trips.

## Location
`stats/smoothing/RunInputs.kt` (`dopplerStill`, `longStill`, the speed-only zero-velocity update), `ProcessNoise`,
`SmoothedTotals.restingPairs`; fix in `stats/smoothing/PositionWalks.kt`.

## Why it matters
Indoors the fused provider walks its fixes at 0.6-1.1 m/s (smooth path, 3.0-4.1 m accuracy) while its Doppler reads
0.06-0.15 m/s, never exactly 0. Every still rule trusted the Doppler alone: a zero-velocity update held to 0.2 m/s at every
fix, then a long stillness collapsing everything from the walk to the end of the session to one mean. The positions were
down-weighted by the robust reweighting once the line had left them.

## Attempts
- 2026-10-21: separation on the five trips first (20 s windows of still readings): net speed, chord / path, largest step,
  exact-zero share, accuracy. Exact zeros separate the home sweeps (0 at every fix, 1.3-4.5 m/s), a per-step speed ceiling
  the 3 s home jumps.
- 2026-10-21: `PositionWalks` with 4 fixes per window: one window of the bench's harsh 7 s dense stop passed. 5 fixes kept.

## Fix
`PositionWalks` (`improvement-loop.md`, "A walk under a still Doppler"; ADR 0006 addendum of 2026-10-21, position walk):
its fixes are never Doppler-still or long-still, their readings are dropped, their pairs never rest.

## Recurrences
(none)

## Links
ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md`; `TODO.md` §8 (a long indoor stop collapses to the mean of its
drift); `AGENTS/GLOSSARY.md` (Position walk).
