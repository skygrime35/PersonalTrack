# GNSS evaluation bench

A repeatable bench that replays **real smartphone traces with a reference-receiver ground truth**,
plus the synthetic scenarios of `PipelineEvaluationTest`, through the **production recording
pipeline**, and scores the drawn trace against the truth with numbers and maps. Built for an
improvement loop on the owner's three complaints: corners rounded or cut, residual zigzags, offset
from the road. Data and run outputs live outside the repository (`/home/ubuntu/data/`).

## Run it

```bash
python3 scripts/eval/fetch_datasets.py      # once, ~90 MB on disk, CC BY 4.0 sources (below)
python3 scripts/eval/convert_datasets.py    # once, common CSVs + manifest.json
scripts/eval/run_bench.sh <label>           # build + replay + maps: ~1 min replay, ~1.5 min maps (warm build)
```

Output: `/home/ubuntu/data/gnss-bench/runs/<UTC stamp>-<label>/` with `results.json` (every case,
its metrics, its three worst corners and zigzag windows, all aggregates), `summary.md` (the same as
tables), `tracks/<trace>@<interval>s.csv` (every delivered fix, stored flag, drawn position,
segment; the line's curve vertices as `stored` 2 rows without a raw position) and `images/<trace>@<interval>s.png`. Knobs (environment variables of `run_bench.sh`):
`BENCH_SETS` (TUNING, HOLDOUT, SYNTHETIC), `BENCH_INTERVALS` (default `1,3,7`), `BENCH_ONLY` (trace id
substring), `BENCH_RENDER` (`real`, `all`, `none`), `GRADLE_LOCK`. A tuning loop should iterate on
`BENCH_SETS=TUNING,SYNTHETIC` and look at HOLDOUT only to confirm a change. A full run takes about
35 MB (7 MB with `BENCH_RENDER=none`) and nothing prunes old runs: the host keeps 3 GB free, so a
loop deletes the runs it no longer needs.

The Gradle entry point is `app/src/test/kotlin/com/personaltrack/eval/BenchRunnerTest`; it skips
itself unless `-Pbench.runDir` is set (`app/build.gradle.kts` forwards `-Pbench.*` to the test JVM),
so `testDebugUnitTest` neither reads the datasets nor touches the network.

## What is replayed

- **Pipeline**: `recording/PipelineReplay.replayCurrent`, the production `FixPipeline` per fix (live
  dot, 100 m ceiling, auto-pause and its purge through `StationaryPurgeAnchor`, `TrackPointProcessor`
  with its segment rule), `TripFinalizer` at stop, then the production `TrackPresenter`
  (`RobustTrackSmoother`, the "Smoothed tracks" default) for the drawn trace. Same code as
  `RecordingService.handleFix`; only Room is a list.
- **Intervals**: every real trace at 1 s (ultra-precision), 3 s (since 2026-10-15, the owner's setting)
  and 7 s (the default). The logs are 1 Hz; 7 s keeps a fix once 6.5 s have elapsed since the last kept
  one (3 s once 2.5 s have), what `setMinUpdateIntervalMillis` delivers. The synthetic scenarios keep
  their own interval.
- **Provider caveat**: the app records the fused provider. google-2020 logs carry `Fix,FLP` (used,
  except one drive with GPS only); the two pedestrian datasets only log the GPS provider, which the
  fused provider usually passes through outdoors but may smooth or gate differently.

## Datasets

All CC BY 4.0. Details, layout and skipped candidates: `/home/ubuntu/data/gnss-datasets/README.md`.

| dataset | traces | activity, environment | phones | truth |
|---|---|---|---|---|
| google-2020: Google "Android Raw GNSS Measurement Datasets for Precise Positioning" (ION GNSS+ 2020; Kaggle `google/android-smartphones-high-accuracy-datasets`, read from a public GitHub mirror pinned to commit a14f70dc) | 21 (15 drives) | car, Bay Area freeways and arterials (all tag "highway": over half the moving time above 20 m/s) | Pixel 4, Pixel 4 XL, Mi 8 | NovAtel SPAN GNSS/INS 10 Hz |
| tau-hervanta-2023: Tampere University, Zenodo 8340005 | 12 (4 sessions) | walk: campus urban canyon, suburb, lake/forest | Pixel 7, OnePlus Nord 2, Samsung A52, Xiaomi 11T | geodetic backpack receiver, RTKLIB; fixed epochs only (~40 % coverage) |
| uge-nantes-2024: Tampere / Universite Gustave Eiffel, Zenodo 12566912 | 8 (4 walks) | walk, open sky | Pixel 7, Samsung A52 | NovAtel head-mounted, GrafNav PPK 5 Hz, fixed epochs |

The GSDC 2021-2023 competition logs were checked and rejected: their `Fix` records were stripped.

**Split** (`manifest.json`, by `convert_datasets.py`): per *session* (several phones ride the same car
or walk: a per-trace split would leak a session into both sets), about 30 % of the sessions of each
(activity, environment) stratum go to HOLDOUT, chosen by a stable hash; strata with a single session
are pooled per activity first. Result: TUNING 27 traces (15 car, 12 walk), HOLDOUT 14 (6 car, 8 walk).

| set | activity, environment | traces | sessions | km |
|---|---|---|---|---|
| TUNING | car, highway | 15 | 11 | 692 |
| TUNING | walk, open sky / urban / forest | 6 / 2 / 4 | 3 / 1 / 1 | 5.0 / 1.3 / 6.8 |
| HOLDOUT | car, highway | 6 | 4 | 246 |
| HOLDOUT | walk, open sky / urban / suburban | 2 / 2 / 4 | 1 / 1 / 1 | 1.7 / 1.3 / 12.3 |

## Metrics

Per case (trace x interval), in a local plane; "drawn" = the `TrackPresenter` output (one point per
stored fix), "line" = what the map hands MapLibre, the drawn points plus the vertices `map/TrackCurves`
inserts in bends (`curve_vertices` counts them); judged only where the truth covers it (no hole over
2.5 s). Offsets (`cross_*`, `timed_*`) sample the drawn points; the shape metrics (corners, zigzag,
heading jitter) read the line. Sampling the inserted vertices too would weigh bends over straights
(they exist only in bends): see `improvement-loop.md`, iteration 1.

| metric | definition | owner complaint |
|---|---|---|
| `cross_rms_m`, `cross_p50_m`, `cross_p95_m`, `cross_max_m` | distance from each drawn vertex to the truth polyline (within +-60 s, so a loop does not match its other pass) | offset from the road |
| `raw_cross_p95_m` | the same for every delivered fix: the smoother should beat it | reference |
| `timed_rms_m`, `timed_p50_m`, `timed_p95_m`, `timed_max_m` | distance to the truth at the vertex's own timestamp (adds along-track lag) | - |
| `corners`, `corner_mean_m`, `corner_p95_m`, `corner_max_m` | truth resampled every metre of moving arc; a corner is a mark where the heading over the 15 m before and after turns by 45 deg or more (sharpest mark of each turn, truth covered throughout); its value is the largest distance from the truth, within 25 m of the apex, to the drawn lines: the depth of a cut or rounded corner | corners |
| `zigzag_index_pct`, `zigzag_pos_pct`, `zigzag_mean_pct`, `zigzag_p95_pct` | every 50 m of truth (step 25 m), drawn length over the same time span / 50 m - 1 (positive: wiggles, negative: chords shortening a bend); the index is the mean absolute value since the 2026-10-12 metric revision (below), `zigzag_pos_pct` the former index (mean of the positive part), reported only | zigzags |
| `heading_jitter_rms_deg` | drawn line resampled every 5 m; RMS of (drawn turn - truth turn over the same three instants), truth moving at 1 m/s or more | zigzags |
| `distance_err_pct`, `moving_time_err_pct` | stored totals against the truth's moving arc and moving time over the fixes' span; only when the truth covers 90 % of the fixes (NaN otherwise: Hervanta) | - |
| `live_vs_final_pct` | live distance just before stop vs stored | - |
| `segments`, `breaks`, `moving_gaps`, `spurious_breaks`, `max_gap_truth_m` | breaks between drawn segments; a moving gap is a break across which the truth moved over 30 m; spurious when fixes kept arriving (no delivered gap past 3 intervals), i.e. an auto-pause or cut while moving | gaps |
| `needles`, `needle_max_m`, `still_drawn_m` | reported only, not in the composite (since 2026-10-12, `eval/DrawnArtifacts.kt`): drawn out-and-back excursions of up to 3 points with both legs over max(50 m, 3x accuracy), the longest one's shorter leg, and the drawn length while the truth stood still | gaps (needles), stops |
| `runtime_ms`, `runtime_us_per_fix` | wall time of replay + presentation on the build host JVM | - |

Aggregates pool the samples of every case in a group (set x interval, then x activity, then x
environment): RMS and percentiles over all vertices, corners and windows, sums of gaps, mean and
max of the absolute distance errors.

## Composite score (improvement loop)

Defined on 2026-10-12, before the first iteration of the improvement loop
(`improvement-loop.md`), and never changed afterwards: a loop that redefines its score as it goes
measures nothing. `scripts/eval/score_bench.py <run> <baseline run>...` computes it from the
`results.json` aggregates; `run_bench.sh` prints it when `BENCH_BASELINE` names the baseline run
directories (comma-separated).

- **Cells**: the (set, activity, interval) aggregates: TUNING car/walk x 1 s/7 s, SYNTHETIC
  walk/bike/car x 1 s/7 s, HOLDOUT car/walk x 1 s/7 s.
- **Components**, each the ratio `(value + floor) / (baseline + floor)` (1 = baseline, lower is
  better; the floor keeps a near-zero baseline from turning noise into a huge ratio), with the weight
  that follows the owner's order of complaints (corners, zigzags, offset):

  | metric | weight | floor |
  |---|---|---|
  | `corner_mean_m` | 0.15 | 0.25 m |
  | `corner_p95_m` | 0.15 | 0.25 m |
  | `zigzag_index_pct` | 0.20 | 0.10 % |
  | `heading_jitter_rms_deg` | 0.15 | 0.25 deg |
  | `cross_p95_m` | 0.20 | 0.25 m |
  | `distance_err_mean_abs_pct` | 0.15 | 0.25 % |

  A cell's score is the weighted mean of its known components (a cell with no distance error, none
  today, would renormalise the others); a set's score is the mean of its cells.
- **Decision score** = 0.7 x TUNING + 0.3 x SYNTHETIC: the real traces lead, the synthetic scenarios
  (whose noise model is harsher than real fused fixes) guard the cases the real sets lack (bike,
  stops, multipath, poor accuracy).
- **Hard constraints** (a candidate violating one is rejected whatever its score): no cell of any set
  with more `moving_gaps` or `spurious_breaks` than the baseline (owner priority 1: no gap in a trip
  never stopped); no component of any TUNING cell more than 5 % worse than the baseline (same
  floors); every existing unit test green.
- **HOLDOUT** is scored the same way against its own baseline run and only confirms: an accepted
  candidate must not raise the HOLDOUT composite above the previous accepted state's, otherwise it is
  reverted as overfitting.
- Baseline: 0.21.1 + the bench (commit 9001af3), runs `20261012T072811Z-base-0.21.1` (TUNING,
  SYNTHETIC, images) and `20261012T072957Z-base-0.21.1-holdout` (HOLDOUT, numbers only).
- **Scenario addition (2026-10-12, bearing robustness, score formula unchanged).** SYNTHETIC gains
  `BadBearingScenarios`: the emulator's urban drive (10 m/s, right-angle corners, a full turn of a
  40 m roundabout, a 20 s stop, a 12 s outage) at 1 s and 7 s, with a sound bearing and with a bearing
  stuck at 0, frozen at its first value, or random (positions and speed identical across the four).
  They pool into the SYNTHETIC car cells. A candidate and its baseline must be scored on the same
  scenario set: the baseline for this addition is 0.22.0 replayed with these scenarios, run
  `20261012T100336Z-base-0.22.0-badbearing` (all three sets, images).
- **Scenario addition (2026-10-12, break patterns, score formula unchanged).** SYNTHETIC gains
  `BreakPatternScenarios`, synthetic reproductions of what a replay of the owner's real backup showed
  around breaks (no real coordinate): a far fix alone between two outages (walk at 1 s, urban car at
  7 s), a run-end jump at a stop (current recorder at 1 s; and a pre-0.21 burst at 1 s whose 3-fix
  segment holds two jumped fixes), a sparse 0.18-style stop (walk and car at 7 s, fixes 18-200 s apart
  during a 20-30 min stop), and 1 s recordings with repeated 4-10 s dropouts (walk, car). The
  0.18-style traces are *prerecorded* (`Scenario.prerecorded`): presented as stored
  (`recording/PipelineReplay.presentStored`, totals as a trip operation would recompute them) instead of
  replayed through the current recorder, without bearing or speed accuracy, as old trips are. They pool
  into the SYNTHETIC walk and car cells. Baseline for this addition: 0.22.1 replayed with these
  scenarios, runs `20261012T123648Z-base-0.22.1-breaks` (TUNING, SYNTHETIC, images) and
  `20261012T124051Z-base-0.22.1-breaks-holdout`.
- **Scenario addition (2026-10-12, stop patterns, score formula unchanged).** SYNTHETIC gains
  `StopPatternScenarios`, the two standstill defects a replay of the owner's backup still showed after
  the break-pattern fixes (no real coordinate): a dense indoor stop (20 min, a fix every 7 s wandering
  20-60 m around the true spot, AR(1) with a 120 s correlation time, at an optimistic 3-8 m accuracy
  and a still Doppler), once prerecorded as an old trip and once through the current recorder; and a
  prerecorded sparse stop where three fixes, each alone between holes of about a minute, landed 69-94 m
  off, under the 100 m isolated-fix threshold. They pool into the SYNTHETIC walk 7 s cell. Baseline:
  the state after the zigzag revision and the first three accepted steps of the TODO §8 pass (commit
  6ec4353) replayed with these scenarios, run `20261012T231325Z-base-stops` (SYNTHETIC, images); TUNING and HOLDOUT
  keep the 0.23.0 runs (the scenarios are synthetic only). Before: dense stops drawn 814 m (old trip) /
  282 m while still, the lone far fixes 3 needles (longest 94 m).

- **Scenario addition (2026-10-14, FLP-like noise profile, score formula unchanged).** Every synthetic
  scenario so far drew its fixes from a harsh model (white plus 30 s correlated noise, multipath
  outliers, a Doppler with 0.3 m/s sigma at rest). A private analysis of a real 6.9 h trip through the
  fused provider at 1 Hz (ultra-precision, aggregates only) found a different provider: at a standstill
  the Doppler reads a constant 0.07 +- 0.04 m/s bias (max 0.235, never 0.3) with a course only from
  0.1 m/s; indoor fixes wander slowly (4-9 m per axis, correlation time 100-1000 s, 1 s steps of
  5-7 cm) at a constant reported 3.0 m; the walking Doppler dips to exactly 0 for 1-11 s; 12 % of the
  pairs at rest are sub-second near-duplicates; the cadence fell to 3-8.6 s for 4 minutes indoors.
  `stats/smoothing/FlpLikeTracks.kt` (`FlpProfile`, `FlpFixes`) models that provider (calibration
  checked by `FlpLikeTracksTest`; the speed accuracy, absent from the trip's GPX, is assumed 0.5 m/s),
  and `FlpLikeScenarios` adds four 1 Hz scenarios to SYNTHETIC: indoor stops of 55 min and 5 h with a
  walk in and out (auto-pause off, as on that trip: `Scenario.autoPause`, replayed through
  `replayCurrent(autoPause = ...)`), a walk with three turnarounds and a slow 0.8 m/s leg, and an urban
  drive with a U-turn and a 40 s red light. They score as cells of their own (activity `walk-flp`,
  `car-flp`), so the harsh cells stay comparable with every earlier run; the SYNTHETIC composite is the
  mean of 8 cells from this addition on. Baseline: 0.24.0 (commit 86c4939) replayed with these
  scenarios, runs `20261014T084716Z-base-0.24.0-flp` (TUNING, SYNTHETIC; FLP images) and
  `20261014T084915Z-base-0.24.0-flp-holdout`. Before: the 55 min / 5 h stops draw 210 / 1094 m while
  still (the real trip: 1152 m over its two stops) and measure +38 / +208 % of distance.

- **Interval and scenario addition (2026-10-15, 3 s cadence with auto-pause, score formula unchanged).**
  The owner's second preprod trip (0.25.1, 9.5 h, a fix every 3 s, auto-pause on; private analysis,
  aggregates only) recorded three false auto-pause resumes indoors and a moving time 5.6 % high: a cadence
  and a setting the bench never replayed. `BENCH_INTERVALS` defaults to `1,3,7` (every real trace at 3 s
  too: TUNING and HOLDOUT gain car and walk 3 s cells), and `FlpLikeScenarios.scenarios3s()` adds four
  FLP-like scenarios at 3 s with auto-pause on: the turnaround walk, the U-turn drive, an urban drive with
  three red lights, and a 15 min indoor stop where, once paused, the provider reads a 2-fix Doppler glitch
  (2.5 then 3.5 m/s at 3.5-3.8 m accuracy, positions jumping 15 then 30 m) followed by exact zeros while
  the positions drift back (the real trip's pattern; `FlpFixes` now applies a scenario's `FixEdit`s).
  They pool into new `walk-flp` and `car-flp` 3 s cells. **Comparability**: the composite formula is
  unchanged and the decision score now averages every cell, 3 s ones included; `score_bench.py` also
  prints the composite over the 1 s and 7 s cells alone (`composite DECISION (1 s and 7 s cells)`), the
  exact cell and scenario set of every earlier run (no 1 s or 7 s scenario was added or changed), so a
  run before and after this addition is compared on that line. Baseline: 0.25.1 + the test fix (commit
  63dd3fd) replayed with this set, run `20261015T201117Z-base-0.25.1-3s` (all three sets, images); its
  1 s and 7 s cells score 1.0000 against the previous accepted state (`20261014T210640Z-it6-live-still`).
  Before: the glitch stop draws 3 segments and 62.9 m while still (distance +7.1 %); the 3 s cells read a
  moving-time error of +1.9 / +3.0 % on the FLP drives and -5.0 % on the FLP walk.

- **Scenario addition (2026-10-20, paused resumes and the speed accuracy, score formula unchanged).** The
  owner's third preprod trip (0.25.2, a fix every 3 s, auto-pause on; private analysis, aggregates only)
  resumed four times indoors on bursts of 4-5 fixes at 1.0-2.4 m/s lasting 9-15 s, past the 8 s
  confirmation, each with a speed accuracy of 2.7-7.6 m/s (at or above the speed). `FixEdit` gains a
  `speedAccuracy`, and `PausedResumeScenarios` (through `FlpLikeScenarios.scenarios3s()`) adds three FLP-like
  3 s scenarios with auto-pause on: a 15 min indoor stop with four such bursts (3-5 fixes at 1.2-2.5 m/s,
  rounded speed accuracy 3.5-6.9 m/s, positions jumping 15-35 m north then south, then exact zeros coming
  back), and two guards: a car parked 4 min pulling away at 1.2 then 2 m/s under a rounded speed accuracy of
  0.9-1.6 m/s, and a walker leaving a building at 1.2 m/s whose first 90 s read a rounded 1.5-1.9 m/s. They
  pool into the `walk-flp` and `car-flp` 3 s cells; the 1 s and 7 s cells are unchanged (composite over them
  1.0000 against `20261020T161733Z-base-0.25.2`, develop 85aa38d). Baseline: 85aa38d with these scenarios,
  run `20261020T163016Z-base-0.25.2-uncertain` (all three sets, images). Before: the burst stop draws 5
  segments and 131 m while still (distance +13.1 %); the walker's departure join reads a moving gap and a spurious
  break (35 m of truth across it: its first stored fix, the last within the stop's radius, carries the position error
  the walker brings out of the building).

- **Scenario addition (2026-10-20, a departure after a poor first fix, score formula unchanged).** The same trip
  drew its departures on foot 7-13 m off the fixes for about 30 s after a poor first fix (16.5 m against 6-8 m
  next), the phone's walking Doppler reading about 8.5 % low while claiming 0.2-0.3 m/s. `FlpProfile` gains
  `movingSpeedScale`, and `PausedResumeScenarios` a fourth 3 s scenario with auto-pause on: 4 min standing, then
  a walk at 1.4 m/s read 8.5 % low at a 0.25 m/s speed accuracy, the departure's first two fixes 12 and 6 m to
  the right at 16.5 and 8.9 m accuracy with bearings 59 deg off. It pools into the `walk-flp` 3 s cell.
  Baseline: the state after the 2026-10-20 resume fix with it, run `20261020T192939Z-base-it1c-poorfirst` (all
  three sets, images; 1 s and 7 s cells 1.0000 against `it1c-uncertain`). Caveat: it reproduces the defect only
  weakly (cross max 6.4 m, a hook of a few metres at the start): the departure starts from the stop's own fixes, and
  two bad bearings do not pull the line as far as the owner's departure did.

- **Scenario addition (2026-10-21, an indoor start and a placeholder bearing, score formula unchanged).** The owner's
  fourth preprod trip (0.25.5, a fix every 3 s, auto-pause on; private analysis, aggregates only) started indoors and kept
  23 fixes of jitter (27.5 m, 41 s of moving time) through the pause's purge, and drew 8-10 m hooks at walking arrivals
  and departures where the fused provider reported a placeholder bearing of exactly 90.0. `FixEdit` gains `noSpeed` and
  `bearing`, and `StartBearingScenarios` (through `FlpLikeScenarios.scenarios3s()`) adds four FLP-like 3 s scenarios with
  auto-pause on: an indoor start (a first fix without speed at 23 m, then positions jumping 15-20 m under exact-zero
  Doppler readings with a 0.1-rounded speed accuracy of 1.9-4.3 m/s, the pause two minutes in, a walk out after 10
  minutes); a walk north with a 4 min stop whose arrival and departure each carry a chain of 90.0 bearings opened by a fix
  without speed; and two guards, an eastward drive with real bearings near 90 (never exactly 90.0), and the same drive
  whose first three fixes and a chain after a mid-drive fix without speed read exactly 90.0 while heading east. They pool
  into the `walk-flp` and `car-flp` 3 s cells; the 1 s and 7 s cells are unchanged (composite over them 1.0000 against
  `20261020T192939Z-base-it1c-poorfirst`). Baseline: develop d8819f2 (0.25.6) with these scenarios, run
  `20261021T061746Z-base-0.25.6-startbearing` (all three sets, images). Before: the indoor start draws 29.3 m while still
  (distance +7.1 %, cross p95 18.5 m); the placeholder walk's cross max is 3.5 m (its synthetic fixes are more accurate
  than the owner's 5-9 m, so the hook is smaller). **Calibrated the same day** (`improvement-loop.md`, step 0b): that walk
  drew no hook to remove, so its chains now take the owner's speeds and accuracies (arrival 0.69 / 0.12 / 2.7 m/s at 5.3-9.6
  m; departure 1.6 m/s at 3.8 m); baseline for the placeholder item `20261021T070048Z-base-it1-placeholder2` (cross max 6.9
  m, heading jitter 10.3 deg; every other case as before).

- **Scenario addition (2026-10-21, day trip, score formula unchanged).** The owner's fifth preprod trip (0.25.7, 10.6 h,
  3 s / 7 s / ultra 1 Hz with sub-second fused extras, auto-pause off from midday; private analysis, aggregates only)
  measured its moving time 7.4 % over the Doppler references and drew a 14 m cut at a bus boarding and up to 18 m of drift
  beside its own 3-4 m fixes on a 2-3 Hz walk. `FlpProfile` gains `heldStops` (outdoors at a standstill the provider reads
  exactly 0 and holds its position), `nullSpeedExtraShare` (a sub-second fix without speed at 13 m accuracy, 1.1 % of the
  trip's 1 Hz fixes), `denseExtras` (extra fixes inside each second, each at its own instant), `bearingBiasDeg` and
  `walkingDips`; `DayTripScenarios` (through `FlpLikeScenarios.scenarios()`) adds four FLP-like 1 Hz scenarios with
  auto-pause off: a walk and an urban drive with stops of 6-14 s read as held exact zeros, plus the null-speed extras (the
  walk keeps the model's Doppler dips, which its positions cross at walking speed: the guard); a 2-3 Hz walk whose bearings
  read 15 deg off the path; and a vehicle stopped a minute that pulls away at 2 m/s round a right-angle corner while its
  first five seconds still read 0.04 m/s under a 0.1 m/s speed accuracy. They pool into the `walk-flp` and `car-flp` 1 s
  cells, so the 1 s cells change at this step: the "1 s and 7 s cells" line of a later run compares against this baseline,
  not against earlier runs. Baseline: develop 8152b16 (0.25.8) with these scenarios, run
  `20261021T202545Z-base-0.25.8-daytrip` (all three sets, images); against `20261021T195323Z-base-0.25.8` (the same code
  without them, itself identical to `it2-fake-bearing`) every TUNING and HOLDOUT cell is 1.0000. Before: the drive's short
  stops count +2.3 % of moving time, the 2-3 Hz walk draws cross p95 8.6 m and cross max 12.9 m (raw p95 3.2 m), the
  pull-away holds at the stop then runs about 5 m beside the fixes (cross p95 5.6 m, corner 6.1 m). **Completed the same
  day** (`improvement-loop.md`, step 0b): no scenario held the trip's 3-minute indoor episode, so the fixes without speed
  could not be scored where they matter; `DayTripScenarios.scenarios3s()` adds an FLP-like 3 s walk (auto-pause off) with a
  3-minute indoor stop read as exact zeros under a rounded 3.1-6.4 m/s speed accuracy, broken by runs of 4 and 9 fixes
  without speed at 17-52 m scattered 6-20 m, then a walk out whose first three fixes still read exact zeros under 3.5 m/s.
  It pools into the `walk-flp` 3 s cell (1 s and 7 s cells unchanged, 1.0000). Baseline for item 1 on:
  `20261021T204936Z-base-0.25.8-daytrip-b` (all three sets, images). Before: that stop counts +12.9 % of moving time and
  +4.7 % of distance, 41.5 m drawn while still, cross max 10.6 m.

- **Scenario addition (2026-10-21, indoor walk, score formula unchanged).** The owner's climbing-gym visits (2026-10-13 at
  1 Hz, 2026-10-21 in ultra 1 Hz with 2-3 Hz extras, both auto-pause off; owner's ground truth: he walks in and leaves the
  phone in a locker) walked the indoor fixes 15-30 m at 0.6-1.1 m/s while the Doppler read 0.06-0.15 m/s, never exactly 0.
  `IndoorWalkScenarios` (through `FlpLikeScenarios`) adds an FLP-like walk outdoors, about 40 m indoors at 1 m/s round a
  corner under such a Doppler (`FlpProfile.quietWalking`: 0.1 +- 0.03 m/s, course along the path) at the constant 3.0 m
  indoor accuracy, 20 minutes in a locker with the indoor wander, and the same walk out, at 1 s and 3 s; and a guard at 1 s,
  a 10-minute indoor stop whose Doppler reads exactly 0 throughout while the positions sweep 40 m out and back at 2 m/s
  (the 2026-10-13 home evening). They pool into the `walk-flp` 1 s and 3 s cells (TUNING and HOLDOUT unchanged). Baseline:
  develop 3aafc69 (0.25.9) with these scenarios, run `20261021T224758Z-base-0.25.9-indoorwalk` (all three sets, images).
  Before: the walk in is cut (locker walk at 1 s distance -19.5 %, moving time -32.3 %, corner mean 8.7 m; at 3 s distance
  -5.7 %, corner mean 13.8 m).

- **Scenario addition (2026-11-01, nights, departures and arrivals; score formula unchanged).** The owner's ninth preprod
  trip (0.25.10, 9 days, 3 s then ultra 1 Hz, auto-pause on; private analysis, aggregates only; owner's ground truth: asleep
  at home through two nights) resumed 44 times at home and stored 44 segments, 10.5 km and 130 minutes of moving time there,
  drew a 20-minute coast of the fused speed, cut 79 m off a drive away under a frozen still Doppler, resumed on garbage
  readings, drew false fast fixes at a signal loss and opened a 5-fix segment after a 15.2 s hole at a car park.
  `NightScenarios` and `ArrivalScenarios` (through `FlpLikeScenarios`) add, no real coordinate: a 40-minute night at 3 s with
  six coherent Doppler bursts (1.4-17 m/s under a confident speed accuracy, the positions moving with them by 40-190 m at
  6-95 m: a run that snaps back, a recurring false spot under still readings, a 30 m loop, a run that stays, a phantom drive,
  a run round a bend), a 25-minute night at 1 Hz with 3-fix bursts every 80 s (6 m) and one 20 s run of 60 m, a coasting
  Doppler (20 minutes at 1.33-1.02 m/s under 0.03-0.06 m/s, the fixes in the indoor wander at 35 m; auto-pause off), and as
  guards six laps of a 30 m circle at 3 m/s (1 Hz, auto-pause off); a drive away whose first 120 m read 0.05-0.09 m/s (3 s);
  garbage bursts of 5.8-8.3 m/s under 5-7 m/s with the positions jumping 60-240 m (3 s); false fast fixes at a signal loss
  (59, 15, 110 m out and 177 m back under 11-16 m/s, 1 Hz, auto-pause off); and a car-park arrival with an 18 s hole then
  still network fixes (3 s). They pool into the `walk-flp` and `car-flp` 1 s and 3 s cells; TUNING, HOLDOUT and the harsh
  cells are unchanged (1.0000 against `20261101T075141Z-base-0.25.10-restored`). Baseline: develop e4e75ff (0.25.10) with
  these scenarios, run `20261101T094639Z-base-0.25.10-night` (all three sets, images). Before: the 3 s night draws 7
  segments and 760 m while still (distance +134.5 %), the 1 Hz night never pauses (2 segments, +12.7 %), the coast +198 %
  (moving time +302 %), the frozen drive away -5.5 % (moving time -12.8 %), the garbage bursts 5 segments and +143.6 %, the
  signal loss +14.6 % (200 m drawn while still), the car park 3 segments; the laps -0.45 %.

- **Metric revision (2026-10-12, zigzag index; weights and floors unchanged).** `zigzag_index_pct` is
  now the mean *absolute* window excess (`ShapeMetrics.zigzagIndex`), no longer the mean of its
  positive part: a chord that cuts a bend draws a window shorter than the truth, which the positive
  part scored 0, while a curve following the bend a little wide scored above it. That blocked curves
  at walking pace and through hairpins (`improvement-loop.md`, iterations 2 and 4). Probe on the same
  code (TUNING car 7 s, curves on vs off): former index 0.782 % with chords, 0.825 % with curves
  (+5.5 %, penalised); revised index 1.723 % with chords, 1.679 % with curves (-2.6 %, rewarded). The
  revised index reads about twice the former one (the negative windows now count), so a run is
  scored only against a baseline measured with the same definition: baseline 0.23.0 (commit 9e82a8d)
  with the revised index, run `20261012T213947Z-base-0.23.0-zigzag-abs` (all three sets, numbers
  only; its `zigzag_pos_pct` equals the previous final state's index in every cell). Revised / former
  index on that baseline:

  | cell | 1 s | 7 s |
  |---|---|---|
  | TUNING car | 0.506 / 0.266 | 1.679 / 0.825 |
  | TUNING walk | 2.470 / 1.140 | 2.842 / 0.938 |
  | HOLDOUT car | 0.288 / 0.152 | 1.497 / 0.730 |
  | HOLDOUT walk | 2.008 / 0.780 | 2.408 / 0.473 |
  | SYNTHETIC walk | 2.930 / 1.942 | 4.915 / 3.135 |
  | SYNTHETIC bike | 1.904 / 0.965 | 3.168 / 1.404 |
  | SYNTHETIC car | 1.462 / 0.750 | 3.324 / 1.124 |

- **Reported metrics, not in the composite** (`eval/DrawnArtifacts.kt`, same addition): `needles`,
  `needle_max_m` (up to 3 consecutive drawn points the line visits out and back: both legs over
  max(50 m, 3x the excursion's worst accuracy), the neighbours closer than half the shorter leg; value
  = the shorter leg) and `still_drawn_m` (drawn length over pairs across which the truth did not move).
  Aggregates sum them (max for `needle_max_m`).
- **Reported metrics, not in the composite: the rendered line (2026-10-14, `eval/RenderedLineMetrics.kt`;
  score formula, weights, floors and scenarios unchanged, so no re-baseline).** Every other metric reads
  the full line; the trip detail screen draws the presented points through its own render path
  (`RenderedLineMetrics.tripDetailLine`, the production `renderedForDetail` then the renderer's curves),
  which can differ from it. Per case: `line_vertices`, `rendered_vertices`; `rendered_dev_max_m`,
  `rendered_dev_p99_m` (distance from every full-line vertex to the rendered line around the same
  instant: what rendering loses); `rendered_corner_mean_m`, `rendered_corner_p95_m`,
  `rendered_corner_max_m` (the corner metric on the rendered line, to compare with `corner_*`);
  `rendered_cross_p95_m`, `rendered_cross_max_m`, `line_cross_p95_m`, `line_cross_max_m` (both lines
  resampled every 5 m inside each segment, distance of each sample to the truth path between its drawn
  segment's end times +-60 s, not at an interpolated time: a simplified segment can span a stop). These
  cross figures depend on the vertex spacing (a longer segment widens the truth window), so compare
  `rendered_cross_*` with `line_cross_*` of the same run only. Aggregates sum the vertex counts and take
  the max of the others (`line_corner_max_m` = max `corner_max_m`).
  **Before / after the render fix.** Before, the trip detail strided its points above 3000 (every Nth
  point, then curves between the survivors). No bench trace reaches 3000 points, so run
  `20261014T084639Z-render-before` (all three sets, numbers only) reads `rendered_dev_max_m` 0
  everywhere: the defect was seen on the owner's 28k-point trip (28.6 m) and is covered by
  `map/RenderedLineLongTripTest` (synthetic 8 h urban drive: stride 42.7 m, now 0.50 m). After
  (`RenderedLine`, 0.5 m), run `20261014T092055Z-render-after`: `rendered_dev_max_m` at most 0.50 in
  every cell, vertices -68 % at 1 s (TUNING car 27 999 to 9 037, walks about -90 %), -23 % (car) to
  -49 % (walk) at 7 s; `rendered_corner_max_m` within 0.45 m of `corner_max_m` in every case; the
  composite's six metrics identical to the before run (they read the full line).

## Owner trips

The owner's own preprod trips are the bench's field check: real fused-provider fixes with no truth, judged against
references read off their own Doppler. One command replays a trip exported from the app as GPX:

```bash
GRADLE_LOCK=/path/to/lock scripts/eval/run_owner_trip.sh /home/ubuntu/data/owner-trips/preprod/<trip>.gpx \
    /home/ubuntu/data/owner-trips/analysis/<name> [/home/ubuntu/data/owner-trips/schedules/<trip>.txt]
```

**Privacy.** The exports, the schedules, every replay output and every image stay under
`/home/ubuntu/data/owner-trips/` (directories 700, files 600), never in the repository; `run_owner_trip.sh` and
`OwnerTripReplayTest` refuse an output path inside it. Commits, docs and reports carry aggregates only (distances, times,
counts, offsets in metres, UTC times): never a coordinate, an address or a place name read off a map, and images are
looked at, not committed. OSM tiles are fetched by z/x/y only, with an identifying User-Agent, and cached.

**What is replayed** (`OwnerTripReplay`, test sources): the GPX parsed with every `pt:` / `gpxtpx:` extension
(`OwnerTripGpx`, one `segment` per `<trkseg>`), then (a) **stored**: the trip as the app shows it now
(`TrackPresenter`, `SmoothedTotals` / `TripFinalizer`, `LiveSmoothedTotals` appended point by point, `TrackCurves`,
`RenderedLine`, `DashedJoins`) and (b) **recorder**: the same fixes, segments erased, through `FixPipeline` with the
settings in force at each fix (interval, auto-pause, ultra-precision: `OwnerTripSchedule`). A GPX does not record the
settings: give them in a schedule file when the owner's account fixes them, otherwise `OwnerTripScheduleInference`
infers them (cadence: the median interval over 5 minutes, ultra at 1.6 s or less, else the nearest of 3, 7, 12 s;
auto-pause: off where a still run of 3 minutes or more was stored, on where a segment break follows a gap of 2 minutes or
more at one place) and writes its evidence. From a GPX the recorder replays stored fixes, not every delivered one: what the
recorder of the time dropped while paused is not there to resume on (a preprod field log has them: "Field log" below).

Outputs in `<out>/replay/`: `input.csv` (the GPX, plus the `PositionWalks` and `FakeBearing` flags), `stored_smoothed.csv`,
`stored_pairs.csv` (each pair's drawn and counted distance, moving time, resting / short-stop flags, and since 2026-11-18
the `hole_chord` flag; counted through `SmoothedTotals.pairTotals`, the production per-pair rule), `*_line.csv` (the
curved line), `*_rendered.csv` (the trip detail's line), `*_live.csv` (live totals per minute), `recorder_stored.csv`,
`recorder_events.csv` (per fix: settings, paused, stored, pause anchor, purged), `segments.csv`, `schedule.txt`,
`metrics.json`.

**Revised stop criterion** (`scripts/eval/owner_trip.py`, judged on the recorder replay, reported for the stored trip):
1. no false resume or phantom segment: every segment after the first shows travel (3 readings at 0.5 m/s or more, or
   fixes reaching max(30 m, 2x their median accuracy) from its first one); a segment opened by auto-pause switched off
   (its first stored fix is the first at or after a switch-off in `recorder_events.csv`) is exempt, listed apart as
   `phantom_exempt`: "off means record from now" (ADR 0006, 2026-11-08) opens it by design (since 2026-11-10);
2. no needle (1-3 drawn points out and back, legs over max(50 m, 3x accuracy), return within half a leg; not when the
   readings cover every leg, at most 1.25x the faster of its two speeds over the interval plus the larger accuracy: a
   motorway loop whose tip a 7 s or 12 s cadence samples once, rendered and checked on the four 2026-10 matrix cases,
   final wave) and no gap
   (input travel missing from the replay: a run of 100 m of Doppler distance reaching 50 m; or a drawn pair of one
   segment over 30 s and 200 m apart); a gap lying wholly inside a ground-truth still or unjudged window (below;
   `owner_trip.py --truth`) is listed apart as exempt (`gaps_exempt`), not failed: the night travel the recorder drops
   is the intended result (since 2026-11-01, final wave);
3. distance within +-2 % of the Doppler integral over the replay's spans (trapezoid, readings under 0.3 m/s zeroed); the
   raw chord over the moving pairs is the cross-check; since 2026-11-18 both references add the replay's own credited hole
   chords (`hole_chord` pairs of `*_pairs.csv`, `HoleChords`): no reading covers a hole, and without them a credited hole
   would read as excess distance (a replay of earlier code has no such column and adds nothing);
4. moving time within +-3 % of the Doppler reference over the replay's spans: pairs with either end at 0.5 m/s or more
   (since 2026-11-10: a reading within its own speed accuracy counts only with a confident moving reading, over its
   accuracy, within 30 s of it in the same span; at home the fused provider reads 1.2-2.4 m/s under a 4-5 m/s accuracy
   alone, 30 minutes of reference movement on trip 18; dropping every reading within its accuracy also dropped 2.4 min of
   slow walks between confident readings on a 12 s cell; every earlier label is re-judged with it before a comparison,
   `owner_matrix.py summarize` on a copy),
   plus the credited hole chords' spans (since 2026-11-18, as in item 3), plus the dips the positions crossed (a run of 2 or more readings under 0.5 m/s or without speed, bracketed within 30 s
   by moving readings whose raw chord implies 0.5 m/s or more and exceeds hypot of their accuracies), plus the pairs inside
   a walk the positions show (`PositionWalks`, which the Doppler cannot see);
5. every drawn offset over 15 m and over 3x the fix's accuracy is rendered and judged by looking at it: a visible defect
   fails the trip; a long stop collapsed onto the mean of its indoor drift, or a sweep the provider itself reports as
   still (exact zeros), is the accepted class.

Reproduction on 0.25.10 (`4825bde`; schedules from the analyses: 10-13 ultra without auto-pause, 10-15 / 10-19 / 10-21
night 3 s with it, 10-21 day 3 s with auto-pause, then 7 s, ultra, 3 s without): the five trips pass items 1-4, moving
time 44.20 / 34.72 / 35.26 / 11.37 / 74.25 min (-0.63 / -0.48 / -0.19 / +0.32 / -1.39 % against the reference), distance
+1.03 / +1.02 / +0.59 / +1.53 / +0.97 % against the Doppler integral, the same figures as the analyses of record.

### Field log

The preprod app logs each recording (ADR 0007; format in `app/src/main/kotlin/com/personaltrack/fieldlab/FieldLogRecords.kt`):
every fix the fused provider delivered, with all its `Location` fields, the interval it was requested under and what the
recorder did with it (`stored`, `held` while auto-paused, `ceiling`, `duplicate`, `teleport`; `rel` counts the held fixes
a departure released with it; `purge` records give the jitter deleted at each pause), every recording-settings change and
its source (`start`, `user`, `random` from the random settings mode), pause and resume, service lifecycle (sticky
restarts included) and battery, plus `fieldlog/exits.ndjson`: why earlier processes died (`exit` records, Android 11+: user
request, signal, low memory, crash...) and, since 2026-11-12, a `crash` record with the stack trace of each uncaught
exception (R8-obfuscated: retrace with the `mapping.txt` of the build its `sha` names), in both exports. Exported from the trip detail as a ZIP with the trip's GPX and a manifest; the owner copies
it to `/home/ubuntu/data/owner-trips/preprod/` like a GPX (same privacy rules).

```bash
GRADLE_LOCK=/path/to/lock scripts/eval/run_owner_trip.sh /home/ubuntu/data/owner-trips/preprod/<trip>.zip \
    /home/ubuntu/data/owner-trips/analysis/<name>
```

With a field log (`FieldLogTrip`, `FieldLogComparison`, test sources) the **stored** path is the archive's GPX as before,
while the **recorder** replays the delivered fixes, not the stored ones, each under the settings it ran under on the phone
(`FieldLogTrip.settingsPerFix`: a `settings` record takes effect at the first fix delivered after it whose logged interval
is the new effective one, or at the first fix after it when the effective interval does not change; the service applies
interval, auto-pause and ultra-precision from separate collectors, so on the 0.26.0 logs one or two fixes after a record
still ran under the old settings, and a replay keyed on the record's time diverged on 15 fixes of one trip;
`interval_mismatches` counts the fixes whose logged interval still disagrees), so no inference and nothing missing where
the app dropped fixes. The "export all" archive holds the bare logs (`fieldlog/<trip id>.ndjson`) without GPX: pair a log
with the trip's own GPX export in a trip archive (`trip.gpx` + `fieldlog.ndjson` + `manifest.json`) to replay it.

**Settings periods** (`FieldLogPeriods`, `run_owner_matrix.sh` with `OWNER_PERIODS`): with the random settings mode a
field log holds every combination on the same phone and the same days; each run of delivered fixes under one setting
becomes a matrix trip `<log>-p<NN>-<setting>`, its `ref` cell its own setting (from a fresh recorder, like every cell of
it) and its other cells the settings its fixes can stand for (never upsampled), so the settings are compared on
identical ground, period by period. Both sides are classified by the
production `FixFateTracker`: `fieldlog_compare.csv` (`ts_ms,received_ms,interval_ms,app,replay,app_rel,replay_rel` per delivered fix) and
`metrics.json` `fieldlog` (per-fate counts, agreeing decisions, the differing `app>replay` pairs, the held fixes released
at each resume on both sides (`release_mismatches`; a release changes the stored set, not a fate), and the final stored
sets: the GPX against the replay, by fix time). A replay of the same code reproduces every decision (`FieldLogTripTest`);
a difference measures what the code under test changes on a real trip.

### Regression matrix

Before a release, every fix is replayed on every owner trip under every setting its fixes can stand for (GPS points are
GPS points: a fix tuned on one trip at 3 s must not break another at 12 s):

```bash
GRADLE_LOCK=/path/to/lock scripts/eval/run_owner_matrix.sh develop-0.25.10               # this checkout's code
GRADLE_LOCK=/path/to/lock scripts/eval/run_owner_matrix.sh night-fixes ../PersonalTrack-night-fixes
scripts/eval/run_owner_matrix.sh --compare develop-0.25.10 night-fixes                     # exit 1 on a regression
```

**Cells** (`OwnerTripVariants`, test sources): per trip, `ref` (its recorded schedule, fixes as delivered), then forced
`3s`, `7s`, `12s` (one setting for the whole trip; the fixes resampled to what a fused provider asked for that interval
delivers: per tick, the delivered fix nearest to it within half an interval, none invented) and `ultra` (ultra-precision,
fixes as delivered), each with auto-pause on (`-ap`) and off (`-noap`). Never upsampled: a forced interval needs every
schedule entry in force over the trip at that interval or faster, ultra needs ultra throughout; `matrix.json` and the
summary list what each trip cannot have. The 2026-10 trips give 42 cells: 10-13 (ultra source) 9; 10-15, 10-19, 10-21
night and 10-22 (3 s, with ultra from 10-28 on 10-22) 7 each; 10-21 day (3 s, 7 s and ultra) 5, no 3 s and no ultra.

**Limit: stored fixes only.** A GPX export holds the fixes the recorder of the time stored; what it held during an
auto-pause is gone. A variant can add pauses (auto-pause on over a source recorded without it) but never recover a
paused stretch: auto-pause off over such a stretch replays a time gap, not the indoor fixes the recorder would have
stored. Affected (gaps of 2 min or more between stored segments, `source_pauses` in `matrix.json`): 10-15 (7 pauses,
514 min), 10-19 (8, 1 343 min), 10-21 night (1, 255 min), 10-21 day (3, 203 min, the morning until 12:13 UTC) and 10-22
(76, 11 777 min, most of both nights); 10-13 (auto-pause off throughout) has none. The `-noap` cells of those trips
therefore judge the recorder on the stretches the old auto-pause let through (its false resumes included), not on a
night of indoor fixes; their segment counts include the breaks those gaps force.

**Per cell**: `OwnerTripReplay` (recorder path only, plus `recorder_pairs.csv`: the distance and moving time the finalized
totals credit each stored pair), the revised criterion items 1-4 (item 5 counted, judged on images), and the ground truth
of `/home/ubuntu/data/owner-trips/ground-truth/<trip>.json` (private; `scripts/eval/owner_matrix_truth.py`):
- **still windows** (10-22: both nights, owner asleep): at most 1 min of moving time and 100 m credited over pairs ending
  inside, and no segment opened inside (judged with auto-pause on only);
- **real departures** (proposed from the Doppler by `owner_matrix_truth.py propose`: a moving reading after 3 min without
  one, or the first fix after a recorded pause, followed within 3 min by 100 m of Doppler distance reaching 50 m;
  checked against the analyses, nights and known home resumes excluded): the first stored fix within 60 s, and 70 % of
  the delivered fixes' Doppler distance over the next 3 min credited;
- **unjudged windows** (10-22: three resumes the analyses classed uncertain or home, export segments 30, 34 and 89,
  also left out of the departures): no check of their own; they and the still windows exempt the criterion's gap check;
- **walk-ins** (the 10-13 and 10-21 day gym visits: the walk to the locker is real): 80 % of the delivered fixes stored,
  half the walk's chord credited, no drawn offset over 15 m and 3x accuracy from the walk to 2 min into the stop after it.

**Outputs** (`/home/ubuntu/data/owner-trips/matrix/<label>/`, 700/600): `<trip>/<variant>/replay/` and
`criterion.{json,md}` per cell, `matrix.json` (cells, runtimes, skipped variants, source pauses), `source.txt` (worktree,
commit, date), `summary.{json,md}` (one row per cell: items, distance and moving time against the cell's own Doppler
references and against the trip's `ref` cell, segments, offsets, ground truth). `--compare A B` writes
`B/compare-A.{json,md}` and flags a cell as regressed when an item or a ground-truth check passes in A and fails in B, a
distance or moving-time error moves 0.5 point further from its reference, a needle, gap or phantom segment appears,
segments grow with auto-pause on, or a cell is missing. Same privacy rules as above: the ground truth and every output
stay under `/home/ubuntu/data/owner-trips/`; reports carry aggregates and UTC times only.

**Baseline `develop-0.25.10`** (develop e4e75ff code, 2026-11-01; 112 s for the 42 cells, build included, 2 threads,
peak RSS 0.6 GB): every `ref` cell reproduces the figures above (10-22: item 1 FAIL, one phantom segment, item 4 -4.21 %);
item 3 (distance) passes in all 42 cells; 16 cells pass items 1-4. Failures by cause: phantom segments in every `-noap`
cell of 10-15 and 10-19 (the old false resumes' fixes replayed without a pause) and in every 10-22 cell; needles of
60-150 m at 7 s and 12 s (10-13, 10-21 night, 10-22) and dropped travel (gaps) with auto-pause on over 10-13 (its 20:55
home evening) and over the 10-22 nights; moving time beyond 3 % in 15 cells: at 12 s (10-13 +4.4 %, 10-15 -4.2 %, 10-21
night -3.0 %), in `-noap` cells at 3-12 s (-3.3 to +4.8 %) and on 10-22 `ref` / 3 s (-3.7 to -4.2 %). Ground truth 271 of 306 checks: both 10-22 nights fail in every cell (46 / 84 min of moving
time in `ref`), the 10-13 locker walk is cut whenever auto-pause is on (3 s, 7 s, 12 s, ultra) and drawn up to 18-21 m off
at 7 s and 12 s without it (10-13 and 10-21 day), and 11 departures start 60-206 s late or under-credited at 7 s / 12 s
(and 10-22 10-28 17:31 at 3 s, the ultra stretch resampled).

**Final wave `final-wave`** (2026-11-01, develop 0.25.11 + the final wave, every label re-judged with the final scripts:
exempt gaps, turn loops): items 1-4 pass in 19 cells (0.25.10: 18, 0.25.11: 18), ground truth 273 of 306 (271, 265),
needles 0 in every cell; against `develop-0.25.11` no regression. Still failing, by cause: phantom segments in the `-noap`
cells of 10-15, 10-19 and 10-22 (the old recorder's false resumes replayed without a pause) and in 10-22 12 s with
auto-pause (night sampling, below); moving time beyond 3 % at 7 s / 12 s and in `-noap` cells (stop edges and post-stop
drift at sparse cadence against references that count a stop edge whole; 10-22 `-noap` -3 / -8 %, the coast the reference
counts); night 1 at 12 s with auto-pause (3 segments, 419 m: a 12 s cadence samples 4 bursts in a row and never their
dips) and night 2 at 7 s (1 segment, 140 m); departures whose first move is a short walk under 30 s before a wait
(10-27 21:56, 10-28 17:31 and 10-30 21:45 at 3 s: delay 104-134 s, distance credited 1.03-1.17), 10-28 15:59 at 7 s / 12 s
(0.47 / 0.61), 10-30 21:45 at 7 s (none: 3.5 minutes of parking manoeuvres whose readings and positions are out of phase,
4 m/s on frozen fixes and 0 m/s on 6 m steps), 10-21 16:58 at 12 s (0.73), 10-15 16:35 at 12 s (0.92, delay 81 s; its
walk's readings within their speed accuracy), 10-13 16:33 at 7 s / 12 s / ultra and 10-19 17:56 at 12 s (delay 60.1-62.4 s
for a 60 s limit, credited 0.99-1.04); the gym walk-in at 7 s / 12 s (too few fixes for a position test).

## Known biases

- **Car = Bay Area freeways, 2020 phones** (Pixel 4 generation). Raw FLP fixes there are already good
  (median 1-2 m): the car numbers say little about urban canyons or poor accuracy. Every car trace
  is tagged "highway".
- **Walking truth is partial**: Hervanta keeps only fixed-ambiguity RTK epochs (its float epochs
  zigzag by metres and would be scored as the phone's fault), about 40 % of each walk, mostly the
  open parts; its distance and moving-time errors are not computed. The urban stratum is 1.3 km
  per set.
- **No bike data** (only the synthetic bike scenario), **no tunnel or harsh-urban drive**.
- Pedestrian logs are the GPS provider, not FLP. The head- and backpack-mounted antennas sit up to
  a metre from the phone.
- One session per stratum in several HOLDOUT cells: a holdout gain on walking is a few walks.
- OSM backgrounds are for reading the images only; offsets are measured against the truth, never
  against the map.

## Baseline 0.21.0 (2026-10-12)

Superseded by the 0.21.1 baseline of the composite score above and the improvement loop's final
state (`improvement-loop.md`); kept as the snapshot the loop started from.

Dated snapshot of run `20261012T071450Z-baseline-0.21.0` (commit 8feda34).

| set | activity | interval | cross RMS / p95 (m) | raw p95 (m) | corner mean / p95 (m) | zigzag index (%) | heading jitter (deg) | distance err mean / max (%) | moving gaps (spurious) |
|---|---|---|---|---|---|---|---|---|---|
| TUNING | car | 1 s | 1.78 / 3.06 | 3.12 | 2.54 / 4.06 | 0.26 | 0.71 | 0.10 / 0.22 | 1 (0) |
| TUNING | car | 7 s | 1.81 / 3.08 | 3.14 | 6.50 / 13.40 | 0.78 | 2.01 | 0.16 / 0.36 | 3 (3) |
| TUNING | walk | 1 s | 7.38 / 7.46 | 7.58 | 5.22 / 9.81 | 1.29 | 8.02 | 0.82 / 1.21 | 1 (0) |
| TUNING | walk | 7 s | 6.76 / 7.20 | 7.04 | 6.30 / 13.25 | 0.95 | 9.38 | 0.32 / 0.56 | 3 (2) |
| HOLDOUT | car | 1 s | 1.10 / 2.11 | 2.41 | 2.62 / 4.69 | 0.15 | 0.60 | 0.08 / 0.12 | 0 (0) |
| HOLDOUT | car | 7 s | 1.12 / 2.30 | 2.38 | 7.88 / 12.87 | 0.70 | 1.96 | 0.20 / 0.52 | 2 (2) |
| HOLDOUT | walk | 1 s | 8.89 / 13.35 | 11.36 | 3.75 / 5.76 | 0.85 | 7.65 | 0.67 / 1.29 | 0 (0) |
| HOLDOUT | walk | 7 s | 9.10 / 12.82 | 11.22 | 5.63 / 12.62 | 0.49 | 9.92 | 0.51 / 0.55 | 0 (0) |
| SYNTHETIC | all | 1 s | 2.59 / 5.55 | 14.28 | 3.81 / 6.06 | 0.94 | 3.17 | 0.74 / 2.22 | 1 (0) |
| SYNTHETIC | all | 7 s | 3.63 / 7.24 | 15.74 | 5.67 / 8.95 | 1.49 | 4.20 | 1.01 / 2.26 | 0 (0) |

Reading: on real data the drawn trace barely beats the raw fixes on offset (car p95 3.06 vs 3.12 m)
and is **worse than raw on HOLDOUT walking** (p95 13.4 vs 11.4 m at 1 s), unlike the synthetic
scenarios (5.6 vs 14.3 m) whose noise model is far harsher than real fused fixes in open sky;
corners at 7 s are cut 2.5-3x deeper than at 1 s (car corner mean 6.5-7.9 m against 2.5-2.6 m);
every car "moving gap" is an auto-pause engaged at 7 s while the car crept 40-70 m in stop-and-go
traffic.

Worst real cases of that run (images in its `images/` directory):

- `hervanta-S4-20230811_SamsungA52@1s` (cross p95 70.6 m, raw 53.0 m; corner max 57.7 m): the A52
  repeats a frozen position (constant 3.79 m accuracy) for about 3 minutes, then jumps; the drawing
  joins the jump with a long chord and stays 5-10 m off the path beside it.
- `hervanta-S3-20230811_SamsungA52@1s` (cross p95 44.1 m, raw 26.7 m): same phone, same failure: a
  straight chord across buildings where the fixes froze, plus a steady 5-8 m bias the smoother
  cannot remove; here the smoothing makes the offset worse than the raw fixes.
- `2020-07-08-US-MTV-1_Pixel4@7s` (corner max 26.7 m, mean 10.8 m): at 7 s the drawing is a
  polyline of 7 s chords: freeway ramps and cloverleaves are cut by 13-27 m; small hooks near stops
  give +24-39 % zigzag windows.
- `2020-05-21-US-MTV-1_Pixel4XL@7s` (corner max 23.8 m, one spurious break): an auto-pause in
  creeping traffic swallows a 70-degree turn (the drawing stops before it and resumes after);
  elsewhere 7 s chords cut corners by 5-10 m.
- `hervanta-S4-20230811_GooglePixel7@1s` (zigzag index 4.4 %, the worst good phone): the drawing
  follows every 1 Hz fix closely, so small fix-to-fix wiggles survive (+4-8 % over 50 m windows);
  offset and corners are fine (p95 3.8 m, corner mean 1.8 m).
