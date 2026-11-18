---
symptom: "smoothed trace draws a long out-and-back needle (hundreds of metres to 2 km) at a signal break, or a stop as a cloud of jumps; raw single fixes between two delivery holes copied into the continuous line"
domain: recording
status: fixed
first_seen: 2026-10-12
last_seen: 2026-10-12
---
# Needles and stop clouds at breaks in the smoothed trace

## Symptom
The owner's real backup (0.18 to 0.22 recordings, about 280 000 points), replayed privately
through the 0.22.1 display path: 29 drawn out-and-back needles (legs over max(50 m, 3x accuracy)),
7 over 100 m, the longest a single fix alone between two short delivery holes, drawn as a spike of
more than 1.5 km. Stops of pre-0.21 trips (fixes 18-200 s apart, Doppler near 0) drew as clouds of
straight jumps: 118.7 km of drawn path at standstill over the history. 1 s recordings whose delivery
paused 4-10 s were shredded into one- and two-fix segments drawn raw.

## Location
`stats/smoothing/RobustTrackSmoother.kt` (`startsNewRun`, the raw copy of runs under 3 points),
`map/TrackGeometry.kt` (`continuousLineOf`, which joins every break since 0.21.1).

## Why it matters
A regression of 0.21.1's continuous line: before it, a one-fix segment was drawn as a dot. The
smoother cut runs at every segment change and every gap over 15 s and copied any run under three
points raw, so no robust weight ever judged a fix alone between two holes; joined into one line, it
became a needle, and the distance counted it (+149 % on the synthetic reproduction). The same rule
made every fix of a thinned stop a run of its own, and every 1 s fix between two short delivery holes.

## Attempts
- 2026-10-12: Doppler-position consistency at run ends alone (a fix leaping over 50 m faster than
  15 m/s while the Doppler reads still starts at the smallest weight): on the real three-fix run it
  demoted the sound fix, needle 69 -> 117 m. Rejected until runs were merged (below), then kept.
- 2026-10-12: stationary bridge modelled as a 15 s step: stops drew three times longer than with 5 s
  (bench sparse stops 6.9 -> 21 m, backup 16 -> 30 km). 5 s kept.
- 2026-10-12: stationary bridge with the default Doppler speed sigma of old trips (1 m/s, no stored
  accuracy): the stop still followed its 20-40 m scatter in stiff swoops. A 0.2 m/s sigma at the bridge
  ends collapses it.

## Fix
Four bench-accepted changes, all read-time (`DOCS/research/tracking-precision-2/improvement-loop.md`,
"Break patterns"): `IsolatedFixes` draws an isolated far fix on its neighbours' line; runs ignore a
segment change within 15 s; a stationary bridge keeps a still stop in one run; `RunInputs` demotes a
run-end jump the Doppler contradicts. Backup replay: needles 29 -> 17 (over 100 m: 7 -> 0, longest
702 -> 98 m), drawn length at standstill 118.7 -> 55.4 km, raw-copied fixes 5.3 -> 0.9 %.

## Recurrences

## Links
ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md` (addendum "needles and stop clouds at
breaks"); `AGENTS/errors/recording/2026-10-12-empty-space-between-trace-parts.md` (the continuous line
this regressed from); `TODO.md` §8 (what is left: dense stop wander, 50-100 m needles at standstill).
