# TODO — PersonalTrack (debt register)

> **Convention**: a `TODO §N` marker in the code is a pointer to a section of this file — the
> only `TODO` form `scripts/check_no_todos.py` accepts. The `§N` numbers are **immutable**: never
> renumber, never reuse a retired number. A new item goes into the matching section; a new
> section takes the next free number.
>
> **This file is for debt**: known defects, deliberate shortcuts, missing pieces of an existing
> feature. Product ideas go to `DOCS/IDEAS.md`. Solved non-trivial errors go to `AGENTS/errors/`
> (an error record with status `open` links back to its entry here).
>
> **Format**: `- [ ]` open, `- [x]` done (kept with the date and what closed it — the history is
> the value). State the observed fact, the file, and what makes it non-trivial. No emoji.

## Index

| Domain | Section |
|---|---|
| App (Compose UI, navigation, view models) | §1 |
| Map (MapLibre, offline, DEM) | §2 |
| Recording (service, GPS, tile) | §3 |
| Data (Room, migrations, GPX, backup) | §4 |
| Tooling (Gradle, lint, tests, guardrails) | §5 |
| Deploy (scripts, host, pages) | §6 |
| Docs (agentic documentation) | §7 |
| Tracking precision (field validation) | §8 |

---

## §1 App

_(empty)_

## §2 Map

- [x] **Direction flow and chevrons not seen on the emulator** (closed 2026-10-12, emulator-only, no
  code change): with `-gpu swiftshader_indirect` (the emulator tooling's default, `Android Emulator
  OpenGL ES Translator (Google SwiftShader)`) MapLibre Native 13.4.1 draws no atlas-textured primitive
  at all: no `line-dasharray` (flow, the 0.23.0 dashed joins), no symbol icon (chevrons) and no text
  label (the base map shows no street or place name). The same APK and user data restarted with
  `-gpu swangle_indirect` (ANGLE on SwiftShader Vulkan) draws the white flow, the chevrons and the
  labels, with the flow and the chevrons skipping the dashed gap
  (`runs/heatmap-flow/swangle-detail-{chevrons,animated,both}.png` against `detail-chevrons*.png` in
  the emulator tooling). The flow shipped in 0.4.0 (5f11e3f, 2026-08-11) and no report of it missing
  on the owner's phone exists. Do not check any MapLibre symbol, text or dash feature on the emulator
  without `swangle_indirect` (`AGENTS/errors/map/2026-10-12-dashed-join-not-drawn.md`).
- [x] **Emulator exits when the global map switches to HALO** (closed 2026-10-12, emulator-only, no
  code change): it is the host `qemu-system-x86_64-headless` process that dies of SIGSEGV
  (`/var/log/apport.log`: signal 11 at 14:51, 15:47, 16:08 and 19:05 on 2026-10-12, every one with
  `-gpu swiftshader_indirect`; core limit 0 and an unpackaged binary, hence no dump), not the app: the
  guest log (crash, main, system and events buffers) up to the loss of the device has no `FATAL
  EXCEPTION`, no native crash, no `am_proc_died` or low-memory kill, and the app process kept its pid
  through Classic and Heatmap (heatmap drawn). Reproduced on the third switch, Traces -> Classic ->
  Heatmap -> Speed: qemu died 1.3 s after the tap leaving Heatmap. With
  `swangle_indirect`, 15 switches (three full rounds through Heatmap) ran with no crash
  (`AGENTS/errors/tooling/2026-10-12-emulator-segfault-swiftshader-heatmap.md`).

## §3 Recording

_(empty)_

## §4 Data

_(empty)_

## §5 Tooling

- [ ] **Anti-monolith allowlist to drain** (introduced 2026-09-01 with the pre-commit gate):
  `scripts/check_file_size.py` enforces 400 LOC per file and 75 LOC per function.
  `scripts/monolith_allowlist.txt` grants a 600 LOC tolerance and a full exemption from the
  function-LOC check to the **21 files already over threshold** when the gate landed, so it
  started green with zero refactor. Since 2026-10-12 the four files over 600 carry a `max=N`
  ceiling (their LOC that day): growing past it is blocking, so only the split remains as debt.
  Every entry there is debt, not an endorsement. Read the list — it records each file's measured
  LOC and its biggest function — before working in a listed file, and split it in the same commit
  whenever the change already touches its structure. Worst first (file LOC / biggest function,
  2026-10-12): `ui/record/RecordScreen.kt` 1030 / `RecordingContent()` 588 ·
  `ui/map/GlobalMapScreen.kt` 959 / `GlobalMapScreen()` 629 · `ui/settings/SettingsScreen.kt` 663
  · `ui/common/WaypointRelocate.kt` 617 / `RelocateContent()` 460 ·
  `ui/common/WaypointDetailSheet.kt` 558 / `WaypointDetailSheet()` 386 ·
  `ui/history/TripDetailScreen.kt` 520 / `TripDetailScreen()` 369. Target: zero active entry.
  Drained in 0.21.0: `recording/RecordingService.kt` (per-fix logic moved to `FixPipeline`) and
  `recording/StationaryJitterPurgeScenarioTest.kt` (rewritten), both back under the limits.

- [x] **Host cron wipes Gradle mid-build** (found and fixed 2026-09-02): `/home/ubuntu/clean_disk.sh`
  now skips its Gradle purge while a Gradle/Kotlin daemon is alive and keeps `wrapper/dists`.
  Remaining host constraint, not fixable from this repo: RAM. R8 (`minify*WithR8`) dies when the
  host swaps heavily (other sessions' `tsc`/`eslint` fleets); run deploys when `free -m` shows
  more than about 2.5 GB available. Record:
  `AGENTS/errors/tooling/2026-09-02-gradle-dist-wiped-by-clean-disk-cron.md`.

## §6 Deploy

_(empty)_

## §7 Docs

_(empty)_

## §8 Tracking precision (field validation)

> Introduced with the tracking-precision programme (ADR `AGENTS/adr/0005-tracking-precision-pipeline.md`,
> 2026-09-09). Every item here is a principled starting estimate, not a value measured against real
> devices in the field — none of it blocks the feature, all of it needs real-world confirmation
> before being trusted further.
>
> **0.20.0**: the recording path went back to 0.18.0 and the elevation pipeline down to the geoid
> correction (ADR 0005, "Superseded in part (0.20.0)"; audit in
> `DOCS/research/tracking-precision-2/regression-audit.md`). Items about removed code are closed as
> obsolete below; fixes of 0.19.1/0.19.2 recorded here were reverted with the code they fixed.
>
> **0.21.0**: every fused fix is stored, the robust smoother draws the trace, distance and moving
> time are read off it (ADR 0006; evaluation in
> `DOCS/research/tracking-precision-2/pipeline-0.21-evaluation.md`).

- [ ] **0.21 constants chosen on synthetic data only**: `SmoothedTotals.MOVING_SPEED_MPS = 0.3`
  (moving time), `TrackPointProcessor.MAX_ACCURACY_METERS = 100f` (sanity ceiling), the 60 s limit
  under which a hole's straight line counts as distance (`SmoothedTotals.pairDistanceMeters`), and
  the smoother's own `SmoothingModel`. The synthetic noise is 60 % white; fused-provider output is
  more time-correlated. Owed: a few real trips with a known path (a mapped road, a track) compared
  against the owner's feel for distance and moving time, at 7 s and in ultra-precision. Since
  2026-10-12 the drawn geometry is also scored on 41 real phone traces with a reference truth
  (`DOCS/research/tracking-precision-2/bench.md`, `improvement-loop.md`): cars only on Bay Area
  freeways (2020 Pixel 4 / Mi 8), walks mostly open sky; no bike, no urban drive, no tunnel.

- [ ] **A hole over 60 s drops its straight-line distance even when the app never stopped**
  (`SmoothedTotals.pairDistanceMeters`): `TraceContinuityTest` measures -14 % on a walk with a 3 min
  provider silence and -5 % with 60 s of fixes past the 100 m ceiling; the trace itself is drawn
  continuous since the fix after 0.21.0. The 60 s limit exists so an auto-pause or the resume of a completed trip
  adds no distance; with the departure stored on resume (same fix) an auto-pause join is a few metres,
  so only the resume and merge joins still need it. Counting a long hole would need moving time to
  stay 0 there (`MAX_MOVING_GAP_MILLIS`), which inflates the average moving speed. Owner decision.

- [ ] **Slow-walk moving time reads a few percent low** (`PipelineEvaluationTest`: -3.6 % at 0.8 m/s
  and 1 s): below `SmoothingModel.LOW_SPEED_LINEARIZATION_MPS` the speed-only Doppler constraint
  becomes a zero-centred ring (`ConstantVelocityRts.speedOnlyUpdate`), which pulls a 0.8 m/s estimate
  that has dipped under 0.5 m/s further toward zero, so the smoothed geometry briefly stalls. Choosing
  the constraint from the *measured* speed instead would fix it but weakens the zero-velocity update
  at a stop whose Doppler noise reads above 0.5 m/s; needs its own evaluation.

- [ ] **Bench zigzag index rewards cutting corners** (`app/src/test/kotlin/com/personaltrack/eval/
  BenchCase.kt`, `zigzag_index_pct`): it keeps only the positive excess of each 50 m window, so a chord
  cutting a corner scores 0 and a curve following it slightly wide scores positive. It blocked curves at
  walking pace (improvement loop, iteration 2: heading jitter -20 %, signed excess closer to 0, index
  +14 %) and hairpin curves (iteration 4, +5.1 %). A symmetric version (mean absolute excess) needs a
  new baseline and an owner decision, since the loop's score is frozen.

- [ ] **SPEED/ALTITUDE colourings still draw chords** (`map/SpeedTrackCalculator`,
  `AltitudeTrackCalculator`): the per-pair coloured features do not go through `map/TrackCurves`, so a
  coloured trip at 7 s still cuts its bends. Splitting each pair's curve into sub-pairs of the same
  colour would fix it; not JVM-measured by the bench.

- [ ] **Dense Doppler-still stops still wander** (`stats/smoothing/ProcessNoise`, `RunInputs`): on the
  owner's backup 39.7 km of drawn path remain over pairs whose Doppler reads under 0.5 m/s and whose
  fixes are 15 s apart or less (indoor or urban standstill, fixes scattering 20-60 m with an optimistic
  3-8 m accuracy). The stillness process noise needs the first pass to find the receiver still, which
  the scatter prevents, and old trips' 1 m/s fallback speed sigma makes the zero-velocity update weak.
  Holding the zero-velocity update to 0.2 m/s at every still Doppler reading (as the stationary bridge
  does) is the candidate; it touches new recordings' stops and the slow-walk stall above, so it needs
  its own bench iteration.

- [ ] **50-100 m single fixes at a standstill between long holes still draw short needles**
  (`stats/smoothing/IsolatedFixes`): 17 needles of 50-98 m remain on the owner's backup: 9 short runs
  drawn raw (mostly at a standstill between holes of a minute or more), 5 drive manoeuvres at 7 s
  inside smoothed runs (possibly real), 3 three-fix excursions at a standstill. The isolated-fix threshold is max(100 m, 5x accuracy); lowering it to 50 m has no
  bench signal (no such scenario) and risks hiding a real short excursion during an outage.

- [ ] **A curve is never drawn across a short segment break** (`map/TrackCurves`): the 1 s car with
  4-10 s dropouts keeps a 22 m corner chord (bench) although the run now spans the breaks and the points
  carry a heading. Allowing curves across a break of 15 s or less would conflict with the straight-join
  rule of `continuousLineOf`; owner call.

- [ ] **The raw view curves too** (smoothing off): `toTrackPoint` carries the stored Doppler bearing,
  so `map/TrackCurves` curves raw fixes under the same guards. Vertices stay the raw fixes; whether the
  owner wants strictly straight lines there is an owner call (make `TrackPresenter.present(smoothed =
  false)` drop the bearing). With a broken bearing stream (stuck at 0, frozen, random) the raw view
  keeps curving with it, under those guards only: the smoother's `BearingConsistency` verdict is not
  applied there (it could strip the bearings of a trip it calls broken, at the cost of one O(n) check
  per raw read, live view included).

- [ ] **The live tail decides the bearing verdict on its own window** (`RobustTrackSmoother.smoothTail`,
  `BearingConsistency`): a 60 s window of a real phone with streaks of bearings that disagree with its
  positions can be called broken while the whole trip is not, so the live trace and the live totals
  are smoothed speed-only there. Bench: live vs stored distance 0.07 -> 0.70 % at worst (Samsung A52,
  Hervanta, 1 s), under the 2 % the pipeline tests allow; sound phones unaffected. A verdict carried
  over from the frozen prefix would remove it.

- [ ] **Tight urban drives at 7 s measure short** (`BadBearingScenarios`, sound bearing: -5.1 %
  distance): distance sums the chords between smoothed points, and a 4-fix roundabout or an 8 m corner
  between two fixes 70 m apart is shorter as chords; the curves are display only. Not seen on the real
  freeway drives (0.13 %); needs urban real data before any change.

- [x] **Ascent/descent over every stored fix** (closed 2026-10-12): measured on synthetic hours at 1 Hz
  with correlated vertical noise, the raw 3 m hysteresis read +1940 m on a flat walk (5 m noise, 10 s
  correlation; truth 0) and +1960 m on a 175 m hilly one. `TripSummaryCalculator` now averages the
  altitudes over +-45 s before the hysteresis: 37 m flat, 176 m hilly (sigma 5, tau 10 s); sigma 8 /
  tau 30 s: 123 m flat, 223 m hilly (was 1820 m). Residual: slow-drifting noise (tens of seconds) still
  leaks a little; altitude min/max stay raw. Not validated on a real hilly trip.

- [x] **Global map smoothing is O(history) per reload** (closed 2026-10-12): `ui/map/TripSmoothingCache`
  memoizes the per-trip smoothing keyed by (trip id, point count, first ts, last ts); a reload re-smooths
  only trips that changed (crop, split, merge, resume, new trip); LRU bounded at 400 000 points.
  Loading and altitude correction are still O(history), the smoothing was the dominant cost.

- [ ] **Live top speed still reads the raw Doppler of every fix** (`TrackPointProcessor.currentTopSpeedMps`,
  `StatsViewModel.liveBoostedSpeedRecords`): the stored-points path (`SpeedEngine.topSpeedMps`, trip
  summary, HUD, records) is robust since 2026-10-12 (peak of a 3-sample median), but the running max
  kept live while recording and folded into the records still takes one raw reading. Same median
  would need a 3-sample buffer in the processor (`recording/`).

- [x] **0.18.0 recording defects brought back by the 0.20.0 revert** (closed 2026-09-23 by 0.21.0,
  ADR 0006; each replayed against 0.20.0 in `recording/Recording018DefectsTest`):
  - slow walk shredded into segments: the stationary escape hatch is gone and every fix is stored;
    replay at 0.8 m/s in ultra-precision: 1 segment instead of 74, moving time -3.6 % instead of -97 %;
  - distance lost at segment breaks in poor-accuracy driving: no accuracy cap under the 100 m sanity
    ceiling, and a hole of at most 60 s keeps its straight-line distance; replay with 12-42 m
    accuracy: 1 segment instead of 15, distance -0.1 % instead of -58 %;
  - live dot frozen past the ceiling: `FixPipeline` updates the dot before any other decision;
    replay: 104 m worst dot error (a multipath fix) instead of 801 m.
  Original entry (audit finding 12, replay numbers from
  `DOCS/research/tracking-precision-2/regression-audit.md`): a slow walk under about 1 m/s shredded
  into single-point segments (77 segments for 80 points, distance -98 %); poor-accuracy driving lost
  distance at every segment break (-53 %); the live position dot froze whenever accuracy exceeded the
  ceiling (dot error up to 301 m).

- [x] **`StillnessDetector` thresholds measured on synthetic signals, not on real devices** (obsolete
  in 0.20.0: the accelerometer stillness feed was removed with the rest of `recording/sensors/`) (retuned
  2026-09-12 after the walking-jumps report): `DEFAULT_VARIANCE_THRESHOLD = 0.02` (was 0.05) plus
  `MAX_PEAK_TO_PEAK_MPS2 = 0.65`, `ASSERT_AFTER_MILLIS = 5_000` (was 3_000), clearing on a single
  non-quiet window. Chosen from 2 s windows at 16 Hz (`StillnessDetectorTest`, seeded): slow walk
  (0.4 m/s^2 gait) variance 0.052-0.109 and peak-to-peak 0.739-1.169; gentler 0.25 m/s^2 gait
  0.019-0.052 (mean 0.039) — under the old threshold, which is what let a walk read as motionless;
  phone flat on a table 0.0004-0.0015; car idling at a red light 0.0047-0.0164 with peak-to-peak
  0.28-0.57. Margins against the red-light case are thin on purpose (1.2x on variance, 1.14x on
  peak-to-peak): a false "moving" is inert, a false "still" loses trace. **Still owed**: confirmation
  against real accelerometer noise floors, which vary by chipset — and the known detection floor,
  a gait under ~0.2 m/s^2 (a glide with the phone perfectly steady), where a 2 s window cannot
  separate the gait from a 0.1 m/s^2 noise floor at all. Record:
  `AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md`.

- [x] **The accelerometer veto over Doppler resume evidence** (found and fixed 2026-09-12; the whole
  mechanism, `noteSkipped` and the escape-hatch Doppler bypass included, was removed in 0.20.0): a
  stillness reading vetoed both of `AutoPauseDetector`'s gradual resume paths, so a slow walk stayed
  in the candidate-stationary state — nothing stored — until drift crossed the 30-60 m band, then
  escaped with a fabricated segment break. Now: `imuStill` vetoes only the ambiguous drift band, the
  escape hatch stands down for a fix above `DOPPLER_RESUME_MPS`, and `TrackPointProcessor.noteSkipped`
  keeps caller-side skips from fabricating breaks. Same record as above.

- [x] **`StillnessDetector`'s window-full test was device-dependent** (found and fixed 2026-09-12;
  the detector was removed in 0.20.0):
  it required a retained sample exactly `windowMillis` old, which only happens when the sample period
  divides 2 s — satisfied on 97 % of samples at 20.000 ms but 0.2 % at 19.99 ms and never at 66.5 ms,
  so on some devices `isStill` could never assert at all. Measured from the feed's own start now,
  with a minimum sample count and a history restart after a window-long gap. Same record as above.

- [x] **GNSS quality gate was rejecting ordinary driving fixes** (found and fixed 2026-09-11; the
  gate itself was removed in 0.20.0 — replay: it froze then jumped the live dot in a car):
  `GnssQualityScorer` fabricated `meanCn0DbHz = 0f` on an empty used-set, so one out-of-phase
  `GnssStatus` snapshot failed both halves of `FixGates`' gate at once, and the 20 dB-Hz floor sat
  mid-distribution behind an athermic windscreen. Now: nullable mean C/N0, `satellitesUsed == 0`
  read as unknown, `MIN_MEAN_CN0_DB_HZ = 15f`, and the gate split into
  `passesSatelliteCount()`/`passesCn0()` so each rejection is counted separately. Record:
  `AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md`.

- [x] **GNSS quality gate on `FUSED` default to watch** (obsolete in 0.20.0: the gate and the
  `RAW_GPS` source were removed): `recording/FixGates.passesSatelliteCount()`
  / `passesCn0()` (>= `MIN_SATELLITES_USED = 4` when the count is non-zero, mean C/N0 >=
  `MIN_MEAN_CN0_DB_HZ = 15f`) read satellite status regardless of `LocationSource`. The fused
  provider can blend in a network/Wi-Fi-derived fix that reports no satellite status at all — the
  gate passes it on missing evidence by design (see `FixGates`'s own KDoc) — so its practical bite
  is mostly on `RAW_GPS`. Watch whether the default `FUSED` path ever needs its own signal instead
  of silently passing through. The notification's diagnostics line now measures this directly.

- [x] **Ultra-precision accuracy caps made ultra the hole-ridden mode** (found and fixed
  2026-09-11; **reverted in 0.20.0**: the caps are back with the rest of 0.18.0's processor — the
  replay showed they only work together with the 1 s ultra segment interval, and that removing
  them stored more poor fixes: 43 points over 10 m off the path vs 16. **Removed again in 0.21.0**
  with every other cap, now that the smoother down-weights a poor fix instead: see the closed
  0.18.0-defects item above): the 30/25/15 m `ULTRA_*` set rejected roughly four times more 3 s-plus runs than the
  standard set on an identical stream, because raw GPS accuracy in a moving vehicle is routinely
  25-35 m. The set and `PrecisionMode` are gone — ultra-precision is 1 Hz plus the barometer and
  nothing else. Same record as above.

- [x] **A run of rejections fabricated segment breaks** (found and fixed 2026-09-11; **reverted in
  0.20.0**: the "fix" drew every rejection run shorter than 21-60 s as one straight chord, up to 99 m
  in the replay, and the owner prefers 0.18.0's holes; 0.21.0 stores every fix, so a rejection run
  no longer exists to break or bridge: see the closed 0.18.0-defects item above): only the
  minimum-displacement gate advanced `lastConsidered`, so three consecutive rejections at the user's
  own cadence produced a phantom tunnel — losing the transition's distance and moving time with it.
  `lastConsidered` now advances for every fix past the absolute ceiling, with
  `SEGMENT_BREAK_NO_ACCEPT_MILLIS = 60_000L` added so a real blackout still breaks the trace. The
  bearing gate's self-amplification against a frozen anchor, and the outlier-recovery path skipping
  the accuracy cap, were fixed in the same batch. Same record as above.

- [x] **Barometer 1 hPa/s spike guard vs cable cars** (obsolete in 0.20.0: the barometer path was
  removed): `recording/BarometricAltimeter.MAX_PRESSURE_RATE_HPA_PER_SECOND = 0.2`
  (about 1 hPa over the nominal 5 s sample period) rejects a pressure jump that fast as an
  enclosure artifact (pocket, car door, air conditioning). A genuine climb faster than ~1.7 m/s —
  a cable car, a fast lift — is indistinguishable from that and gets absorbed the same way, walked
  back only slowly by `recalibrate()`. No field data yet on how often PersonalTrack's actual usage
  (foot, bike, vehicle) hits that ceiling for real.

- [x] **`AscentDescent` 2 m threshold on steep terrain** (obsolete in 0.20.0: the DEM correction and
  the source-aware thresholds were removed, ascent/descent is back to a flat 3 m hysteresis):
  `stats/elevation/AscentDescent.BAROMETRIC_THRESHOLD_METERS = 2.0`
  is applied to DEM-sourced altitude as well as barometer, but `TerrariumSampler`'s own RMSE
  (~3-6 m against the source data) can exceed that hysteresis band on steep terrain, where
  consecutive DEM samples can legitimately differ by more than a flat 2 m even at a fixed
  sampling rate — untested against a real steep-terrain trip.

- [x] **Chi-square innovation gate drops ~1 % of clean fixes** (obsolete in 0.20.0: the live Kalman
  filter and its gate were removed — replay: its re-seed made the dot leap in multipath):
  `TrackPointProcessor.INNOVATION_CHI_SQUARE_GATE = 9.21`
  is the 99 % chi-square quantile by design (see `TrackKalmanFilter`'s own KDoc) — on clean
  Gaussian noise alone, about one fix in a hundred is expected to fail it and be silently dropped.
  Accepted as the intended cost (a skipped point on an over-sampled trace vs. a visible spike), but
  never measured against a real trace to confirm the actual rejection rate matches the theoretical
  one. The notification's `jump` counter now makes that measurable in the field.

- [x] **Stage-1 diagnostics are notification-only** (obsolete in 0.20.0: the diagnostics were
  removed with the gates they counted): `RecordingDiagnostics` is published live in
  `RecordingSnapshot` and rendered as the ongoing notification's second line, but never persisted —
  closing a trip discards the tally, so a hole noticed on the map afterwards can no longer be
  attributed. Deliberate for stage 1 (no Room migration, no UI surface). A stage 2 would persist a
  per-trip summary row and surface it on the trip detail screen.

- [x] **`SEGMENT_BREAK_NO_ACCEPT_MILLIS = 60_000L` assumes short polling intervals** (obsolete in
  0.20.0: the criterion went with 0.19's segment semantics): the second
  segment-break criterion is interval-independent, which is safe only while
  `SettingsRepository.INTERVAL_CHOICES` tops out at 12 s (so the interval-scaled criterion stays
  under 36 s). Adding a 30 s or 60 s choice without revisiting this constant would break a segment
  on almost every stored point.

- [ ] **GPX export omits the new per-point columns**: speed, course and accuracy now export as
  `gpxtpx:speed`, `gpxtpx:course` and `pt:accuracy` (see the GLOSSARY GPX entry).
  Still unmapped: `verticalAccuracyMeters`, `speedAccuracyMps` and `provider` (Room v7, written by
  `RecordingService`; `pressureHpa` stays null since 0.20.0). Owner decision needed on a PersonalTrack
  element for each (`pt:` namespace) before they round-trip.

- [x] **R8 keep check for the bundled geoid resource**: `res/raw/egm96_15min.bin`, read via
  `R.raw.egm96_15min` by `stats/elevation/GeoidFactory`. Verified on a minified `assemblePreprod`
  build (`isShrinkResources = true`, 2026-10-12): the APK keeps the entry as `res/lP.bin`
  (2,077,974 bytes, magic `EGMG`), `resources.arsc` maps `raw/egm96_15min` (0x7f0c0000) to it, the
  dex holds the matching `const/high16` reference, and `mapping.txt` keeps
  `AppContainer.geoidOrNull()` calling `GeoidFactory`. No keep rule was needed. Build-level evidence
  only: the on-device load of the grid is covered by the owner's visual pass, not by this check.
