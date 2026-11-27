---
symptom: "indoor walk cut by the drawn line, stop parked 15-20 m off the fixes' cluster, Doppler about 0.1 m/s while the fixes walk"
domain: recording
status: fixed
first_seen: 2026-10-13
last_seen: 2026-11-01
---
# A walk under a still Doppler cut by the stop collapse

## Symptom
Owner's trips of 2026-10-13 (1 Hz) and 2026-10-21 (ultra), indoor venue: the drawn line stopped short of the indoor walk,
cut its corner, and held the stop 15-20 m from where the fixes clustered (the stop point). Fifth item of the revised stop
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
  exact-zero share, accuracy. Exact zeros separate the indoor-stay sweeps (0 at every fix, 1.3-4.5 m/s), a per-step speed ceiling
  the 3 s indoor-stay jumps.
- 2026-10-21: `PositionWalks` with 4 fixes per window: one window of the bench's harsh 7 s dense stop passed. 5 fixes kept.
- 2026-11-01 (final wave, auto-pause on): the drawn walk was right, but the recorder stored none of the walk to the stop point.
  The still Doppler vetoed every drift path of `AutoPauseDetector`, so its anchor stayed where the walk began; it paused
  2 minutes later, in the middle of the walk, purged what was stored after the anchor and held the rest. Fix:
  `RecentFixes.walksNow` (the `PositionWalks` test over the last 20 s) re-anchors before a pause. At 7 s and 12 s the walk
  is 3-5 fixes that zigzag (chord / path 0.33-0.6): no window qualifies, and a sparse window of 3-4 fixes would let the
  harsh 7 s dense stop pass (attempt of 2026-10-21); left as a limit.

## Fix
`PositionWalks` (`improvement-loop.md`, "A walk under a still Doppler"; ADR 0006 addendum of 2026-10-21, position walk):
its fixes are never Doppler-still or long-still, their readings are dropped, their pairs never rest.

## Recurrences
- 2026-11-01: with auto-pause on (owner matrix, 10-13 at 3 s, 7 s, 12 s and ultra): 0 of 12 / 5 / 3 / 49 delivered fixes of
  the walk to the stop point stored. Fixed at 3 s and ultra (12 / 49 stored), attempt above.

## Links
ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md`; `TODO.md` §8 (a long indoor stop collapses to the mean of its
drift); `AGENTS/GLOSSARY.md` (Position walk).
