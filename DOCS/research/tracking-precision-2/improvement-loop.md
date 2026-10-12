# Drawn-trace improvement loop (0.21.1 -> next)

Dated log (2026-10-12) of an autonomous improvement loop on the drawn GPS trace, scored on the bench
(`bench.md`) with the composite score defined there before the first iteration. Owner priorities, in
order: (1) no gap in a trip never stopped, (2) corners rounded or cut, (3) residual zigzags, (4)
offset from the road (an offset off-route is normal when hiking: no road snapping). Battery must not
grow: no change to the location request (rate, priority) or the sensors.

Protocol: one hypothesis per iteration, the smallest change, unit tests, a TUNING + SYNTHETIC run;
accepted only when the decision score improves and every hard constraint holds, then confirmed on
HOLDOUT (no composite increase, otherwise reverted as overfitting). Runs live in
`/home/ubuntu/data/gnss-bench/runs/`; discarded runs are deleted, so only the accepted ones' images
remain.

## Baseline (0.21.1, commit 9001af3)

Runs `20261012T072811Z-base-0.21.1` (TUNING + SYNTHETIC, images) and
`20261012T072957Z-base-0.21.1-holdout`. Composite 1.000 by definition in every set.

| set | activity | interval | cross p95 (m) | raw p95 (m) | corner mean / p95 (m) | zigzag (%) | heading jitter (deg) | distance err mean (%) | moving gaps (spurious) |
|---|---|---|---|---|---|---|---|---|---|
| TUNING | car | 1 s | 3.06 | 3.12 | 2.54 / 4.06 | 0.27 | 0.70 | 0.10 | 1 (0) |
| TUNING | car | 7 s | 3.08 | 3.14 | 6.24 / 12.45 | 0.78 | 2.02 | 0.13 | 0 (0) |
| TUNING | walk | 1 s | 7.46 | 7.58 | 5.18 / 9.81 | 1.29 | 7.69 | 0.82 | 1 (0) |
| TUNING | walk | 7 s | 7.02 | 7.04 | 5.56 / 8.38 | 0.94 | 9.12 | 0.32 | 1 (0) |
| HOLDOUT | car | 1 s | 2.11 | 2.41 | 2.62 / 4.69 | 0.15 | 0.61 | 0.07 | 0 (0) |
| HOLDOUT | car | 7 s | 2.31 | 2.38 | 7.24 / 11.84 | 0.70 | 2.00 | 0.16 | 0 (0) |
| HOLDOUT | walk | 1 s | 13.20 | 11.36 | 3.78 / 5.76 | 0.85 | 7.95 | 0.67 | 0 (0) |
| HOLDOUT | walk | 7 s | 12.76 | 11.22 | 4.22 / 6.19 | 0.47 | 10.15 | 0.51 | 0 (0) |
| SYNTHETIC | walk | 1 s | 3.75 | 8.73 | 3.64 / 5.20 | 2.32 | 7.07 | 1.28 | 0 (0) |
| SYNTHETIC | walk | 7 s | 5.61 | 9.49 | 4.95 / 8.02 | 2.83 | 6.79 | 1.46 | 0 (0) |
| SYNTHETIC | bike | 1 s | 3.29 | 8.70 | 2.80 / 3.30 | 0.96 | 2.20 | 0.04 | 0 (0) |
| SYNTHETIC | bike | 7 s | 5.10 | 8.40 | 7.45 / 7.02 | 1.36 | 4.41 | 0.69 | 0 (0) |
| SYNTHETIC | car | 1 s | 9.28 | 29.85 | 6.26 / 1.71 | 0.56 | 1.06 | 0.05 | 1 (0) |
| SYNTHETIC | car | 7 s | 11.69 | 31.15 | 6.96 / 5.98 | 1.13 | 3.21 | 0.53 | 0 (0) |

0.21.1 already removed the spurious breaks of 0.21.0 (3 + 2 at 7 s): the departure from an auto-pause
is now stored. The remaining moving gaps are real delivery holes. Reading the 7 s car images (e.g.
`2020-06-11-US-MTV-1_Pixel4XL@7s.png`): every corner and ramp is a straight chord between fixes 100-
200 m apart, cut by 9-16 m; the "zigzag" windows near corners are the same chords. (SYNTHETIC car
corner p95 below its mean is the percentile of two samples: the bench takes the lower one.)

## Iterations

### Iteration 1: curves between sparse points (accepted)

- **Hypothesis.** At 7 s the corner error is the chord between two fixes 100-200 m apart, not the
  smoothed positions: both ends carry the direction of travel, so a cubic Hermite arc leaving one
  point along its heading and reaching the next along its own follows the road.
- **Change.** `SmoothedTrack` keeps the smoothed velocity; `applyTo` writes the smoothed heading into
  the presented point's `bearingDeg` (null under 1 m/s). `TrackRenderer.TrackPoint` carries
  `bearingDeg`, and `continuousLineOf` passes the line through `map/TrackCurves`: per pair inside a
  segment, a Hermite arc with tangent length `chord / cos^2(turn / 4)` (exact for a circular arc),
  one vertex per 10 deg of heading change against the chord (at most 7 inserted). Guards (plain chord
  otherwise): a heading at both ends, at least one end at 2.5 m/s or more (walking headings are too
  noisy: a first candidate without it raised the walking zigzag index by 17 % at 7 s), chord of 2 m
  or more, headings on opposite sides of the chord (no S between two fixes), no heading more than
  75 deg off the chord. Display only: presented lists stay index-aligned (crop, split, live tail).
- **Bench change, same commit.** The cross-track and timed offsets now sample the presented points
  only, as before curves existed; the shape metrics (corners, zigzag, heading jitter) read the whole
  line. Sampling the inserted vertices weighed bends over straights (16 % more vertices at 7 s in the
  car, all in bends) and raised the car 7 s cross p95 from 3.08 to 3.69-3.89 m although the line is
  closer to the truth there: at the very instants of the inserted vertices, the curve is 1.67 / 5.91 m
  (p50 / p95) from the truth and the chord it replaces 6.59 / 14.92 m; the curve is closer at 86 % of
  them (810 vertices, TUNING car 7 s). The composite score is unchanged.
- **Result** (runs `20261012T074503Z-it1e`, `20261012T074607Z-it1e-holdout`): decision 0.9637
  (TUNING 0.9569, SYNTHETIC 0.9797), HOLDOUT 0.9661; no hard constraint violated.

| cell | corner mean (m) | corner p95 (m) | zigzag (%) | heading jitter (deg) | cell score |
|---|---|---|---|---|---|
| TUNING car 7 s | 6.24 -> 3.88 | 12.45 -> 6.68 | 0.78 -> 0.82 | 2.02 -> 1.20 | 0.833 |
| TUNING car 1 s | 2.54 -> 2.53 | 4.06 -> 4.16 | 0.27 -> 0.27 | 0.70 -> 0.64 | 0.995 |
| HOLDOUT car 7 s | 7.24 -> 4.84 | 11.84 -> 9.93 | 0.70 -> 0.73 | 2.00 -> 1.13 | 0.878 |
| SYNTHETIC bike 7 s | 7.45 -> 6.66 | 7.02 -> 5.19 | 1.36 -> 1.40 | 4.41 -> 2.65 | 0.896 |
| SYNTHETIC car 7 s | 6.96 -> 10.07 | 5.98 -> 5.84 | 1.13 -> 1.16 | 3.21 -> 2.35 | 1.027 |

  Walking cells are unchanged (by the speed guard). The SYNTHETIC car 7 s corner mean rises on two
  corners where the generator's 30 s correlated error offsets the smoothed points 8 m outward: the
  chord used to cut back toward the truth by accident; the curve follows the (offset) points. Image of
  a real case before and after: `2020-06-11-US-MTV-1_Pixel4XL@7s.png` in the baseline and final runs.
  The raw view (smoothing off) curves too, with the provider's own Doppler bearing at each fix, under
  the same guards.
