# Pipeline 0.21 vs 0.20.0: end-to-end evaluation

Dated snapshot (2026-09-23), produced by `PipelineEvaluationTest`
(`app/src/test/kotlin/com/personaltrack/recording/`). Re-run it to regenerate the table: it is
printed in the JUnit XML report. Decision record: ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md`.

## Method

- **Truth and fixes.** `SyntheticTracks.kt` (`stats/smoothing` tests): truth simulated at 10 Hz on
  routes of straights and arcs (sharp 4 m walking corners, 8 m bike corners, a 30 m car roundabout
  taken over 270 degrees), bounded acceleration and braking, stops. Fixes every 1 s (ultra-precision)
  or 7 s (the default interval): per-axis error of 3-5 m (40 % time-correlated over 30 s, 60 %
  white), a reported accuracy of 1.5 sigma, 2 % multipath excursions of 30-80 m reported at only
  1.5-3x the accuracy, and a Doppler velocity with its speed accuracy. The "accuracy 12-42 m" car
  raises the error to 8-28 m, the audit's poor-accuracy episodes.
- **0.20.0 pipeline** (= production 0.18.0's recorder): test-only copies of 0.20.0's
  `TrackPointProcessor` and `AutoPauseDetector` (`recording/baseline/`), driven the way 0.20.0's
  `handleFix` drove them (ceiling before the dot, auto-pause, stationary escape hatch, per-fix
  anchor resync, 0.20.0's purge rule), ultra caps and a 1 s segment interval at 1 s. Distance and
  moving time are its raw fix-to-fix sums; the drawn trace is its display smoother (a test copy of
  the deleted `stats/TrackSmoother`).
- **0.21 pipeline**: the production `FixPipeline` for every decision, the purge applied on the pause
  edge, `TripFinalizer` at stop, the production `TrackPresenter` for the drawn trace (the "Smoothed
  tracks" default).
- **Columns.** Each cell is `0.20.0 / 0.21`. Drawn RMS and p95: each drawn vertex against the truth
  at its own timestamp. Max chord: the longest drawn line inside a segment. Distance and moving time:
  the stored figures against the truth. Live vs stored: the live distance just before stop against
  the stored one. Dot max: the largest error of the live position dot over every delivered fix.

## Results

| scenario | stored | segments | drawn RMS (m) | drawn p95 (m) | max chord (m) | distance err (%) | moving time err (%) | live vs stored (%) | dot max err (m) |
|---|---|---|---|---|---|---|---|---|---|
| walk 1.3 m/s @1s | 273 / 1201 | 49 / 1 | 6.0 / 2.9 | 10.4 / 5.0 | 24.8 / 1.9 | 81.4 / 0.6 | -25.4 / 0.0 | 0.00 / -0.01 | 79.9 / 79.9 |
| slow walk 0.8 m/s @1s | 91 / 1201 | 74 / 1 | 19.2 / 3.1 | 59.8 / 5.4 | 68.1 / 1.3 | -1.1 / 1.3 | -97.4 / -3.6 | 0.00 / 0.11 | 78.3 / 78.3 |
| stop-and-go 4x60 s @1s | 191 / 1101 | 47 / 1 | 9.1 / 2.6 | 9.8 / 5.0 | 68.7 / 1.7 | 78.6 / 2.2 | -35.4 / 0.7 | 0.00 / 0.05 | 73.3 / 73.3 |
| walk + 4 min stop @1s | 263 / 1162 | 45 / 2 | 9.3 / 3.1 | 13.0 / 5.9 | 40.7 / 1.7 | 98.7 / 0.9 | -20.1 / -0.0 | 0.00 / 0.00 | 77.7 / 77.7 |
| bike 5 m/s @1s | 280 / 601 | 1 / 1 | 5.2 / 2.6 | 9.4 / 4.4 | 22.9 / 5.8 | 41.0 / 0.0 | -0.2 / 0.0 | 0.00 / -0.00 | 76.0 / 76.0 |
| car 15 m/s @1s | 296 / 591 | 2 / 2 | 4.2 / 3.2 | 7.5 / 6.3 | 33.8 / 15.9 | 1.0 / -0.0 | -2.0 / -0.2 | 0.00 / 0.00 | 75.0 / 75.0 |
| car, accuracy 12-42 m @1s | 125 / 601 | 15 / 1 | 15.1 / 10.8 | 27.5 / 15.3 | 63.0 / 15.9 | -57.8 / -0.1 | -61.2 / 0.0 | 0.00 / -0.06 | 801.1 / 103.7 |
| walk 1.3 m/s @7s | 80 / 172 | 2 / 1 | 12.9 / 4.0 | 13.4 / 7.3 | 70.0 / 11.8 | 27.6 / 0.5 | -2.9 / 0.0 | 0.00 / -0.01 | 76.2 / 76.2 |
| slow walk 0.8 m/s @7s | 47 / 172 | 28 / 1 | 13.8 / 3.7 | 32.8 / 7.2 | 89.2 / 8.4 | -30.4 / 2.0 | -73.1 / -1.2 | 0.00 / -0.00 | 70.2 / 70.2 |
| stop-and-go 4x60 s @7s | 56 / 158 | 8 / 1 | 13.4 / 3.2 | 45.7 / 5.5 | 67.2 / 11.6 | 14.1 / 2.2 | -18.6 / 5.8 | 0.00 / 0.02 | 75.9 / 75.9 |
| walk + 4 min stop @7s | 79 / 186 | 5 / 2 | 11.5 / 4.0 | 14.7 / 7.5 | 62.7 / 11.7 | 15.4 / 1.1 | -4.1 / 2.6 | 0.00 / -0.00 | 77.4 / 77.4 |
| bike 5 m/s @7s | 71 / 86 | 1 / 1 | 6.6 / 3.7 | 11.0 / 6.0 | 72.9 / 38.4 | 4.8 / -0.7 | 0.0 / 0.0 | 0.00 / 0.00 | 68.6 / 68.6 |
| car 15 m/s @7s | 84 / 84 | 1 / 1 | 9.3 / 5.1 | 12.0 / 8.3 | 246.8 / 284.4 | 0.1 / -0.4 | 0.0 / 0.0 | 0.00 / -0.00 | 63.4 / 63.4 |
| car, accuracy 12-42 m @7s | 48 / 84 | 3 / 1 | 17.0 / 13.7 | 28.8 / 26.6 | 324.5 / 223.9 | -33.5 / -0.7 | -31.8 / 0.0 | 0.00 / 0.00 | 305.5 / 77.9 |

The two "walk + 4 min stop" rows were refreshed on 2026-10-12, when the departure held back during an
auto-pause started being stored on resume (ADR 0006, addendum): one more stored point, the walk away
from the stop now counted (distance +0.1 / +0.5 points, moving time +0.1 / +0.6 points). The other
rows are unchanged. The continuity of the drawn trace is measured in `recording/TraceContinuityTest`.

## Reading

- **Drawn trace.** 0.21 is closer to the truth in all 14 scenarios: RMS 2.6-5.1 m against 4.2-19.2 m
  in ordinary conditions, 10.8 / 13.7 m against 15.1 / 17.0 m in the poor-accuracy car. The test
  asserts win-or-tie (0.1 m) on RMS and p95 in every scenario.
- **Distance.** Within 2.2 % of the truth everywhere (asserted: 3 %), where 0.20.0 ranges from -58 %
  (holes in poor accuracy) to +99 % (fix-to-fix noise at 1 Hz). The one row where 0.20.0 is closer is
  the car at 7 s: +0.1 % against -0.4 %, both under half a percent; the test counts a gap under 0.5
  point as a tie and says so.
- **Moving time.** Within 6 % everywhere (0.20.0: down to -97 %). The residual +5.8 % in stop-and-go
  at 7 s is quantisation: a 7 s pair straddling the start or end of each stop counts whole.
- **Segments.** One per scenario, plus one per auto-pause and one for the car's 10 s signal gap at
  1 s (asserted). 0.20.0 shredded the slow walk into 74 segments at 1 s and 28 at 7 s (the stationary
  escape hatch), and the poor-accuracy car into 15 (the ultra caps).
- **Chords.** Short at 1 s (at most 15.9 m, the car's own step). At 7 s the chord is the cadence: 105 m
  per fix at 15 m/s; the 284 m one is the car crossing its 9 s signal gap at exactly the 21 s break
  threshold, identical in both pipelines' segment rule.
- **Live vs stored.** At most 0.11 % (asserted: 2 %).
- **Live dot.** The raw fix in both, so the same worst case (a multipath excursion) except in poor
  accuracy, where 0.20.0 froze the dot on the last fix under its 30 m ceiling: 801 m of error at 1 s,
  305 m at 7 s, against 104 and 78 m.

## Distance and moving-time design

- Both are read off the robust smoothed geometry (`stats/smoothing/SmoothedTotals`): every
  consecutive pair through the plausibility gate; a pair across a segment change counts its straight
  line only when the hole lasted at most 60 s (a tunnel, a delivery hiccup; never an auto-pause,
  which lasts at least two minutes). Moving time: a pair's dt up to 60 s, counted when the smoothed
  geometry moved at 0.3 m/s or more over it; a point without Doppler speed falls back to the plain
  gap rule.
- **Live.** `TrackPointProcessor` maintains the same totals incrementally (`LiveSmoothedTotals`): a
  pair whose later point is 60 s older than the newest is frozen into a running total, the tail is
  re-smoothed on every stored fix by `RobustTrackSmoother.smoothTail`. Cost measured on the build
  host's JVM: 179 us per stored fix at 1 Hz (a window of about 120 points), whatever the trip length;
  a re-seed after an auto-pause purge smooths the whole trip once (about 10 ms for 3600 points),
  off the main thread. Expect 5-10x on a phone: 1-2 ms per fix at 1 Hz.
- **Why not the UI's live feed.** `LiveTrackFeed` only runs while a screen observes it; the
  notification and the recorded figures must not depend on that.

## Storage

One `track_points` row is about 150 bytes (8 REAL columns of 8 bytes, the timestamp and ids as
varints, `"fused"`, the record header, the two index entries on `tripId` and `ts`, page slack): an
estimate from SQLite's record format, not measured on the device. Every delivered fix is now
stored while not auto-paused:

| Interval | Points per hour | Per hour | 1 h a day for a year |
|---|---|---|---|
| 12 s | 300 | 45 KB | 16 MB |
| 7 s (default) | 514 | 77 KB | 28 MB |
| 3 s | 1 200 | 180 KB | 66 MB |
| 1 s (ultra) | 3 600 | 540 KB | 197 MB |

Against 0.18.0: about the same while moving at 3-12 s (its 6 m gate rarely fired at those cadences),
plus the stops shorter than the auto-pause delay; at 1 s, up to 5x more on foot (0.18.0 kept a point
every 6 m, about every 5 s) and 2x in a car (its escape hatch skipped every other fix).

**Global map.** Rendering stays bounded: `TrackDownsampler` still thins to 200 000 points (25 000
for the halo view) after smoothing. The smoothing itself is O(history) on each historical reload,
and the robust smoother costs about 2.7x the 0.20 one per point (36 ms against 13.5 ms for 20 000
points on the build host); the HUD reuses the same smoothing instead of a second pass. A history of
100 000 points is about 0.2 s on the build host, 1-2 s on a phone, per reload.

## Caveats

- The synthetic noise is 60 % white. Fused-provider output is smoother (more time-correlated), so the
  raw fix-to-fix inflation of 0.20.0's distance (+81 % on the 1 Hz walk) is certainly exaggerated
  here; the ranking of the pipelines is not, and the audit's own noise model gave the same ranking.
- The provider's delivery is perfectly regular here. Real 1 Hz delivery has hiccups; a gap longer
  than 3 s at 1 s still breaks the segment (0.18.0's rule), and now keeps its distance when it lasts
  at most 60 s.
- Nothing here measures battery. The request, intervals, priority and sensors are 0.18.0's; the new
  costs are CPU (1-2 ms per fix at 1 Hz) and more Room inserts at 1 s.
