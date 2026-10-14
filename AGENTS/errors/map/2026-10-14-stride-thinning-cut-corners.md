---
symptom: "trip detail cuts roundabouts and ramps on a long trip (over 3000 points) although the smoothed line follows them; corners cut by up to 29 m, straight chords across a roundabout"
domain: map
status: fixed
first_seen: 2026-10-13
last_seen: 2026-10-14
---
# Stride thinning of the drawn line cut corners on long trips

## Symptom

The owner's preprod trip of 2026-10-13 (1 Hz, 28 155 points, 47 min of driving among long stops),
replayed through the develop display path: the trip detail drew straight chords across two
roundabouts and inside a ramp loop, up to 28.6 m from the full smoothed and curved line (p99 13.2 m
while driving, 16 m at 22 m/s on a ramp), while that full line followed the roads within a few
metres. Private renders: `w2_detail_thinning_corner.png`, `w3_detail_thinning_fast.png` of the owner
analysis (outside the repository).

## Location

- `app/src/main/kotlin/com/personaltrack/ui/history/TripDetailMapEffects.kt` (`thinnedForPreview`,
  `PREVIEW_POINT_THRESHOLD = 3000`, now `renderedForDetail`)
- `app/src/main/kotlin/com/personaltrack/map/TrackThinning.kt` (removed), `SegmentThinning.kt`
- `app/src/main/kotlin/com/personaltrack/map/SpeedTrackCalculator.kt`, `AltitudeTrackCalculator.kt`
  (same stride above 15 000 pairs)
- `app/src/main/kotlin/com/personaltrack/ui/map/TrackDownsampler.kt` (same stride above 200 000 points)

## Why it matters

Above 3000 presented points the trip detail kept every Nth point (N = 10 here) and only then added
the heading curves between the survivors. Ten seconds apart at urban speed, two survivors straddle a
whole roundabout: their headings differ by more than the curve's 75 deg guard, so the renderer drew a
chord through the middle. The smoothing was right; the rendering threw it away. Invisible to the
bench (no trace reaches 3000 points) and to every test, which all measured the full line. At 1 Hz,
every drive over 50 min crosses the threshold.

## Attempts

- 2026-10-13, owner-trip analysis: deviation of the detail line from the full line per instant
  located the worst spots on the stride (stride 10, 3046 drawn vertices), not on the smoother.
- 2026-10-14: a tolerance-bounded simplification after the curves (below). Considered and rejected:
  raising the 3000 threshold (moves the defect to longer trips), and Visvalingam (its bound is an area,
  not a distance; the owner's complaint is a distance off the road).

## Fix

`map/RenderedLine.kt`: curves first (`TrackCurves.densify`), then Douglas-Peucker within a tolerance
in metres (`map/LineSimplifier.kt`, iterative, chunked every 1024 vertices so the worst case stays
linear), both ends of every segment change kept, the tolerance raised 1.5x only while the vertex cap
is exceeded. Trip detail and split/crop preview: 0.5 m, cap 16 000; global map lines above 200 000
points: 2 m; SPEED/ALTITUDE above 15 000 pairs: runs of similar value merged with their line
simplified at 0.5 m (`map/ColoredRuns.kt`). Owner trip after: 1074 drawn vertices, max 0.50 m from the
full line (before: 3046, 28.6 m). Synthetic 8 h urban drive (27 781 points): 12 504 vertices, 0.50 m
(stride: 42.7 m). Bench metric added: `rendered_*` (`eval/RenderedLineMetrics.kt`, bench.md). Commit:
see `git log -- app/src/main/kotlin/com/personaltrack/map/RenderedLine.kt`.

## Recurrences

None yet.

## Links

- `AGENTS/ARCHITECTURE.md` (Rendered line), `AGENTS/GLOSSARY.md` (Rendered line)
- `DOCS/research/tracking-precision-2/bench.md` (rendered-line metrics)
- `app/src/test/kotlin/com/personaltrack/map/RenderedLineLongTripTest.kt`
