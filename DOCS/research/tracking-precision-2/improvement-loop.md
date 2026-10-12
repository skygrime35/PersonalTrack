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
