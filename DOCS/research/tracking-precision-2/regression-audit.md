# Regression audit: 0.19.2 (develop 3336b82) vs 0.18.0 (production tag v0.18.0)

> Agent research snapshot, 2026-09-23 -- not maintained documentation. Source for the 0.20.0 revert recorded in AGENTS/adr/0005-tracking-precision-pipeline.md ("Superseded in part (0.20.0)"); on divergence, the code and AGENTS/ win. Scratchpad paths it cites no longer exist; its full replay table is replay-results.md in this folder.

Investigation only. No tracked file modified. The replay harness and its results live in the
scratchpad (`scratchpad/replay/`), not in the repo. The first Gradle run died with "daemon
disappeared" (host memory), so the harness was compiled and run standalone: the Gradle-cached
`kotlin-compiler-embeddable` 2.1.0 compiled the real develop sources (processor, Kalman filter,
gates, auto-pause, display gate, purge anchor, smoother, presenter, elevation) plus
`git show v0.18.0:` copies of the 0.18.0 processor and auto-pause detector.

## Findings first

1. **The live screens now redraw lines already on screen every second.** `RecordViewModel.liveTrack`
   (1 s `sample`), `GlobalMapViewModel.activeTrip` and `StatsViewModel` run
   `TrackPresenter.present(allPoints, smoothed=true)` on the whole growing trip on every tick. RTS
   smoothing revises the recent past each time a point is added. Replay, per tick, maximum
   displacement of a point already drawn: mean 0.3-2.5 m, p95 1.0-6.1 m, max 2.4-21 m. 1-53 % of
   ticks move a drawn point by more than 2 m (car 164/868, stop-go 60/252, urban walk 186/352,
   slow walk 1/132). 0.18.0 drew
   raw points that never moved. **This is the most direct match for "small jumps in several
   places", on foot and in a car.** Points older than 20 s move at most 1.5 m, and points older than
   60 s at most 0.3 m. Freezing the prefix therefore costs no accuracy (see the target in section 4).
2. **The GNSS gate freezes the live dot and the stored trace, and at driving speed the dot then
   jumps ahead.** A fix rejected by `passesGnssGate` (and by the bearing gate) returns before
   `advanceFilterTo`. `filteredPosition` stays where it was for that second, then jumps 2 s of travel
   (about 30 m at 15 m/s). Car replay (windscreen C/N0 24 +/- 4, 1-2 % of fixes under 15 dB-Hz):
   36 dot jumps and a dot max error of 29.8 m. Without the GNSS gate: 3 jumps and 13.4 m.
3. **The innovation-gate recovery re-seeds the Kalman filter, so the dot snaps.** Urban-canyon walk
   (optimistic accuracy, 12 m multipath steps lasting 5-20 s): the gate rejected 19 fixes and
   produced 6 dot leaps over 8 m. Without it: 0 leaps. The stored trace barely improves (line
   deviation p95 10.6 vs 10.5 m, max 17.9 vs 20.1 m).
4. **The dot freezes while the escape hatch or auto-pause skips fixes (new in 0.19).** Skipped fixes
   never reach the filter, so the dot holds, then leaps. At 0.9 m/s the hatch swallows 820 of 1200
   fixes (Doppler hovers around the 1.0 m/s bypass threshold). Result: 13 leaps over 8 m, dot max
   error 18 m. In 0.18.0 the dot was the raw fix on every branch (max 11.7 m).
5. **Straight chords now appear where 0.18.0 left gaps.** `segmentIntervalMillis` is the user interval
   (default 7 s, so a break needs 21 s) instead of 1 s in ultra. Rejections advance `lastConsidered`,
   and `noteSkipped()` joins hatch and pause windows. Any rejection run shorter than 21-60 s is now
   drawn as one straight line:
   - car with poor-accuracy episodes: max chord 99 m and 9 chords over 60 m, vs 45 separate
     segments with no chord in 0.18.0;
   - slow walk: max chord 21 m and 5 chords over 15 m.

   0.18.0 broke the line into segments (gaps) instead, and dropped single-point segments entirely.
   The owner prefers gaps to chords.
6. **"Less precise" is reproduced in poor-accuracy driving.** 0.19.1 deleted the ultra accuracy caps
   (from 30/25/15 m to 50/35/20 m). In ultra mode, fixes at 25-35 m accuracy are now stored. Replay
   (car, accuracy about 14 m with bad episodes at 25-45 m):

   | Metric | 0.19.2 | 0.18.0 ultra |
   |---|---|---|
   | Stored points more than 10 m off the true path | 43 | 16 |
   | Line deviation p95 | 11.0 m | 8.5 m |
   | Smoothed-line deviation max | 24.8 m | 19.9 m |

   Restoring the caps alone, with 0.19 segment semantics, is worse still: 421 m chords. The caps and
   the 1 s segment interval only work together.
7. **`RAW_GPS` is the prime unreplayable suspect for "less precise / jumps".** It stores the
   chipset's solution with no FLP filtering or fusion, whereas 0.18.0 always recorded fused fixes.
   The project's own error record already names it as "the honest next suspect". Replay cannot
   model FLP, so this is reasoning, not measurement.
8. **Live distance and finalized distance disagree (a correctness defect).** The live total prefers
   the Doppler integral. `TripFinalizer` and `TripMetrics` recompute haversine from the stored
   points, and `seed()` after every auto-pause purge does the same. So the displayed distance
   changes at stop and after each purge:

   | Scenario | Live | Finalized |
   |---|---|---|
   | Walk | +9.2 % | +15.4 % |
   | Car | -1.5 % | +2.3 % |
   | Urban walk | +109 % | +126 % |

   The processor's own doc claims the two mirror each other. They no longer do.
9. **Power: the new cost is mostly in the UI layer, not in the sensors.**
   - `GlobalMapViewModel.activeTrip` is a cold flow collected twice (the `liveSummary` stateIn with
     `Eagerly`, and the init `combine`). Each collection now runs full-trip presentation: smoother,
     geoid, DEM bilinear with PNG tile decodes through a 4-tile LRU shared by every consumer,
     elevation smoothing, and ascent/descent. That happens every second.
   - The ViewModel lives in a saved bottom-nav back stack (`saveState`/`restoreState`). Once the Map
     tab has been opened, it keeps presenting with the screen off for the whole recording. In ultra,
     the wake lock keeps the CPU up anyway.
   - Server-JVM cost: about 6 ms per call at 10.8k points (3 h at 1 Hz). Expect 5-15x that on the
     phone, times 2-3 consumers, growing linearly.
   - The rest is small: GNSS status callback at about 1 Hz in every mode (an app wakeup per second in
     non-ultra), accelerometer at `SENSOR_DELAY_UI` all session, barometer every 5 s in ultra.
   - Side effect of the escape-hatch bypass: about 2x more stored points in a car (868 vs 450 in
     15 min). That means 2x Room inserts, and 2x full-trip `observePoints` re-queries per observer.
10. **The escape hatch in 0.18.0 was quietly halving the sampling rate.** It swallowed every other
    fix while moving below 108 km/h, in the car and at 1.3 m/s alike. That partly explains why 0.18.0
    was cheaper, and why it looked less zigzagged at walking pace: chord-length excess +2.3 % vs
    +15.4 % in 0.19.2.
11. **Gates that are inert in the replay:** the bearing gate (0-1 rejections in every scenario), the
    accelerometer veto after the 0.19.2 fix (slow-walk max chord 21.2 m with the IMU vs 19.1 m
    without), and the Doppler distance for anything shape-related.
12. **Pre-existing 0.18.0 defects the revert brings back (flag, do not bundle):**
    - A slow walk under about 1 m/s is shredded into single-point segments. Replay: 77 segments for
      80 points and -98 % distance, and 0.18.0 does not draw single-point segments at all.
    - Poor-accuracy driving loses distance at segment breaks: -53 % in the harsh replay.
    - The 0.18.0 dot freezes whenever accuracy exceeds 30 m (it is not updated past the ceiling):
      dot max error 301 m in the harsh car replay.

    The owner preferred 0.18.0 anyway. Treat these as follow-ups to decide with him, not as reasons
    to keep 0.19 code.

## 1. Behavioural change inventory (v0.18.0..develop, app/src/main)

**Classification key.**
- **KEEP**: a clear win.
- **REVERT**: made it worse, or an unproven risk.
- **REWORK**: keep the idea, change the implementation.

### Fix to stored point (`recording/`)

| # | Change | Where | Classification | Why |
|---|---|---|---|---|
| R1 | Location source abstraction: `RAW_GPS` option, `RecordingSensors`, retry poll every 15 s while the provider is disabled | `recording/sensors/LocationSource.kt`, `RecordingSensors.kt`, `RecordingService.startLocationUpdates` | REVERT | Raw GNSS is unfiltered (finding 7). The retry job exists only because the abstraction lost the fused request's "stays pending" behaviour. |
| R2 | GNSS quality gate (at least 4 satellites, mean C/N0 at least 15 dB-Hz) plus `GnssQualityMonitor`/`GnssQualityScorer` | `FixGates`, `TrackPointProcessor.passesGnssGate` | REVERT | Freezes, then jumps, the dot and the trace in a car (finding 2). Wakes the app about 1 Hz. The stored benefit is unmeasurable. |
| R3 | Bearing-consistency gate | `FixGates.bearingConsistent` | REVERT | Inert (0-1 rejections). When it does fire, it freezes the dot like R2. |
| R4 | Kalman innovation gate (chi-square 9.21) and re-seed on recovery | `TrackPointProcessor.passesJumpAndAccuracyGates`, `TrackKalmanFilter` | REVERT | Dot leaps in multipath (finding 3). Marginal stored benefit. It is loose for poor fixes (R = accuracy squared) and tight only for optimistic ones. |
| R5 | Ultra accuracy caps deleted (ultra now uses 50/35/20 like standard) | `TrackPointProcessor` companion | REVERT | Less precise in poor accuracy (finding 6). The caps must come back together with R6. |
| R6 | Segment-break semantics: user interval instead of 1 s in ultra; `lastConsidered` advanced on every rejection; `SEGMENT_BREAK_NO_ACCEPT_MILLIS` = 60 s; `noteSkipped()` | `TrackPointProcessor`, `RecordingService.segmentIntervalMillis` | REVERT | Chords instead of gaps (finding 5). This is the 0.19.1/0.19.2 "fix" of holes. The owner prefers the holes. |
| R7 | Doppler distance (`DopplerDistanceAccumulator`) | `FixGates.kt`, `creditStep` | REVERT | The live total diverges from the finalized one (finding 8). No shape effect. |
| R8 | Monotonic-clock durations (`FixClock`) | `TrackPointProcessor` | REVERT, with the processor | Harmless and correct. Unneeded for the owner's complaint, and it only complicates the revert. It can be re-added alone later. |
| R9 | Rejection counters, `RecordingDiagnostics`, notification second line | `RecordingDiagnostics.kt`, `DiagnosticsFormatter.kt`, `RecordingContract.diagnostics` | REVERT | Instrumentation for gates that are being removed. A new snapshot object on every fix. |
| R10 | Accelerometer stillness (`StillnessSensor`/`StillnessDetector`) feeding `AutoPauseDetector(imuStill)` | `recording/sensors/`, `AutoPauseDetector` | REVERT | A sensor on for the whole session in every mode. After 0.19.2 it only vetoes the ambiguous band. It caused the 0.19.1 walking regression. Unvalidated threshold. |
| R11 | Escape-hatch Doppler bypass (a fix above 1 m/s is never hatch-skipped) | `AutoPauseDetector.isWithinStationaryEscapeHatch` | REVERT | Owner baseline. It doubles stored points and DB churn in a car and increases walking zigzag (finding 10). Keep it only if the owner wants full 1 Hz sampling; it is a one-liner. |
| R12 | Barometer (`PressureSensor`, ultra, every 5 s) and `pressureHpa` per point | `RecordingSensors`, `RecordingService.enqueueInsert` | REVERT | Exists only to feed E3. |
| R13 | Extra raw columns (`verticalAccuracyMeters`, `speedAccuracyMps`, `bearingDeg`, `provider`); Room v7, `MIGRATION_6_7` | `Entities.kt`, `Migrations.kt` | KEEP | Additive and already on preprod. Reverting the schema would need a downgrade path. Writing the columns is free, and the raw data may be useful later (owner memory: "keep raw data"). Stop writing `pressureHpa` once R12 is reverted. |
| R14 | `distinctUntilChanged` on every settings flow | `SettingsRepository` | KEEP | Genuine 0.18.0 bug: any preference write re-requested location updates mid-recording. |
| R15 | Wake lock (ultra) | `RecordingService.updateWakeLock` | Unchanged since 0.18.0 | ADR 0005 "Consequences" wrongly calls it new. |

### Displayed position and trace (`recording/`, `map/`, `stats/`, `ui/`)

| # | Change | Where | Classification | Why |
|---|---|---|---|---|
| D1 | Live dot = Kalman `filteredPosition`, then `DisplayPositionGate` | `RecordingService.resolveDisplayPosition` | REVERT (raw fix as in 0.18.0) | Smoother on average (RMS 3.8 vs 4.9 m walking), but it inherits every freeze and reset of R2/R4/hatch (findings 2-4). It also sits 3-7 m off the line end, where the raw dot matched the vertices (tail-dot mean 2.8 vs 0.4 m). |
| D2 | `TrackSmoother` (RTS) plus `TrackPresenter`, and the `smoothedTracksEnabled` toggle | `stats/`, `SettingsRepository` | KEEP | This is what the owner likes. Smoothed-line deviation p95 is lower than raw in 7/7 scenarios, and the max is within +0.6 m of raw (lower in 4/7). |
| D3 | Live trip presented through `TrackPresenter` every second (Record, global map active trip, Stats live) | `RecordViewModel.liveTrack`, `GlobalMapViewModel.activeTrip`, `StatsViewModel` | REWORK | Tail wiggle (finding 1). O(n) per tick, run by 2-3 consumers, one of them with the screen off (finding 9). |
| D4 | `GlobalMapViewModel` historical presentation (`presentByTrip` on reload) | `GlobalMapViewModel.snapshotFrom` | KEEP geometry, REWORK elevation | One-shot per reload, but it includes DEM decodes over tens of thousands of points. |
| D5 | GPX export of presented points (smoothed geometry when the toggle is on) | `HistoryViewModel` export path, `GpxWriter` doc | REWORK | An export should carry the recorded geometry. At most apply the geoid to `<ele>`. The owner decides. |
| D6 | Merge preview and trip detail presented | `HistoryViewModel` | KEEP | Static, one-shot. |
| D7 | Single-point segment drawn as a dot; `multiLineStringOf` moved to `TrackGeometry` | `map/TrackGeometry.kt` | KEEP | Correct and cosmetic. It becomes relevant again after R6 is reverted (0.18.0 produced single-point segments). |

### Elevation (all read-side)

| # | Change | Where | Classification | Why |
|---|---|---|---|---|
| E1 | Geoid (EGM96, `res/raw` about 2 MB) | `stats/elevation/Geoid*` | KEEP | An objective bias fix (about -45 m over France), cheap per point. Mention it to the owner, since displayed altitudes move. |
| E2 | DEM sampling (`TerrariumSampler`, 4-tile LRU) in `ElevationPipeline` | `map/dem/TerrariumSampler.kt` | REVERT from the live path; completed trips only if the owner wants it | PNG decodes on every presentation. The LRU is shared by up to 3 consumers and thrashes on multi-tile trips. |
| E3 | Barometric altimeter re-anchoring | `recording/BarometricAltimeter.kt`, `ElevationPipeline` | REVERT | Tied to R12. Unvalidated constants (`TODO.md` §8). |
| E4 | `AscentDescent` source-aware hysteresis (2 m / 8 m, replacing a flat 3 m) and `ElevationSmoothing` | `stats/elevation/` | REVERT unless the owner validates | It silently changes D+/D- of every historical trip. Out of the smoothing scope the owner approved. |
| E5 | `TripSummary`, `HudAggregationCalculator` raw/presented split | `stats/` | Follows D3/E2-E4 | Collapses back to raw-only if E2-E4 are reverted and E1 is applied at read time. |

### Settings UI

| # | Change | Where | Classification | Why |
|---|---|---|---|---|
| S1 | Location-source picker | `SettingsScreen`, `SettingsViewModel` | REVERT | Goes with R1. |
| S2 | Smoothed-tracks toggle | `SettingsScreen`, `SettingsViewModel` | KEEP | Goes with D2. |

## 2. Replay: mechanisms, numbers

### Method

- **Truth.** Kinematic truth at 10 Hz on routes made of arcs and straights.
- **Noise.** 1 Hz fixes with per-axis AR(1) correlated noise plus a white component, reported
  accuracy, Doppler speed and bearing, and C/N0 and satellite count. Optional multipath steps and
  poor-accuracy episodes.
- **Service loop.** Each pipeline runs the service's `handleFix` logic, including auto-pause, the
  escape hatch, the `segmentNeedingAnchorSync` force-anchor, and the purge plus re-seed when a pause
  engages.
- **Pipelines compared.**
  - 0.18.0 ultra: `git show v0.18.0` processor and auto-pause, 1 s segment interval, raw dot.
  - 0.19.2 ultra: the real develop classes, 7 s segment interval.
  - An ablation copy of the current processor, with flags per gate.
- **Metrics.**
  - Deviation of the drawn line (chord samples) from the true path: raw and smoothed.
  - Holes: chords longer than 15 m (walk) or 60/40 m (car) with more than 5 s gap.
  - Chord-length and live-distance error.
  - Live dot error, jumps/leaps (step error above threshold / above twice the threshold), and
    backward steps.
  - Live wiggle: maximum displacement of already-drawn smoothed points per tick, by point age.

Seeded, reproducible. `scratchpad/replay/results2.md` holds the full table, including every ablation.

### Condensed table

| Scenario | Pipeline | Stored | Segments | Max chord (m) | Holes | Line dev p95/max (m) | Chord length err | Live dist err | Smoothed dev p95/max (m) | Dot RMS/max (m) | Dot jumps/leaps | Live wiggle p95/max (m) | Wiggle, age >20 s (m) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| WALK 1.3 m/s | 0.18.0 | 207 | 10 | 14.1 | 0 | 5.8/9.3 | +2.3 % | +2.3 % | 5.7/9.2 | 4.9/11.7 | 233/3 | (raw, 0) | - |
| WALK 1.3 m/s | 0.19.2 | 240 | 1 | 13.2 | 0 | 6.1/10.6 | +15.4 % | +9.2 % | 5.8/9.9 | 3.8/7.4 | 0/0 | 2.3/4.7 | 0.9 |
| SLOW WALK 0.9 m/s | 0.18.0 | 80 | **77** | 7.5 | 0 | 6.6/8.1 | **-98 %** | -98 % | 6.6/8.1 | 5.1/11.7 | 253/4 | (raw, 0) | - |
| SLOW WALK 0.9 m/s | 0.19.2 | 132 | 1 | **21.2** | **5** | 5.9/8.1 | +6.7 % | +8.6 % | 5.7/7.3 | 4.9/**18.0** | 73/**13** | 1.0/2.4 | 1.4 |
| URBAN WALK (noisy) | 0.18.0 | 233 | 19 | 32.1 | 8 | 10.6/20.9 | +54 % | +54 % | 9.7/13.6 | 8.5/28.3 | 732/173 | (raw, 0) | - |
| URBAN WALK (noisy) | 0.19.2 | 352 | 1 | 27.6 | 4 | 10.7/22.9 | +126 % | +109 % | 9.2/12.2 | 5.2/10.9 | 0/0 | 5.6/13.5 | 1.5 |
| CANYON (optimistic accuracy, 12 m steps) | 0.18.0 | 222 | 9 | 27.2 | 0 | 11.4/20.1 | +14.7 % | +14.7 % | 10.1/17.8 | 7.0/23.2 | 80/31 | (raw, 0) | - |
| CANYON (optimistic accuracy, 12 m steps) | 0.19.2 | 241 | 1 | 25.2 | 1 | 10.6/17.9 | +21.6 % | +14.2 % | 10.5/18.3 | 6.4/20.8 | 8/**6** | 3.1/7.0 | 0.6 |
| CANYON, 0.19.2 without innovation gate | ablation | 247 | 1 | 27.2 | 0 | 10.5/20.1 | +24 % | +17 % | 10.3/19.6 | 5.6/18.1 | **0/0** | 3.1/7.0 | 0.3 |
| CAR 15 m/s | 0.18.0 | 450 | 1 | 51.2 | 0 | 7.0/20.1 | +0.7 % | +0.7 % | 6.2/11.9 | 5.5/22.7 | 34/7 | (raw, 0) | - |
| CAR 15 m/s | 0.19.2 | 868 | 1 | 47.2 | 0 | 7.0/20.1 | +2.3 % | -1.5 % | 6.3/13.6 | 4.8/**29.8** | 36/2 | 3.4/**17.1** | 0.0 |
| CAR, 0.19.2 without GNSS gate | ablation | 885 | 1 | 43.3 | 0 | 7.0/20.1 | +2.4 % | -1.6 % | 6.2/13.6 | 4.3/**13.4** | **3/0** | 3.4/18.9 | 0.0 |
| CAR, accuracy 14 m + bad episodes 25-45 m | 0.18.0 | 250 | **45** | 50.2 | 0 | **8.5**/19.9 | **-53 %** | -53 % | 8.4/19.9 | 40.9/301 (ceiling freeze) | 444/84 | (raw, 0) | - |
| CAR, accuracy 14 m + bad episodes 25-45 m | 0.19.2 | 543 | 1 | **99.3** | **9** | **11.0**/24.8 | +1.5 % | -0.2 % | 10.1/24.8 | 7.3/35.9 | 77/3 | 6.1/21.1 | 1.4 |
| CAR bad episodes, 0.19.2 + ultra caps | ablation | 439 | 1 | **421** | **31** | 9.0/19.9 | +0.7 % | -1.1 % | 8.5/23.8 | 43/306 | 444/82 | 4.9/23.6 | 4.5 |
| STOP-GO (stops 10-150 s) | 0.18.0 | 137 | 8 | 33.9 | 0 | 8.0/9.5 | -1.0 % | -1.0 % | 7.8/10.2 | 6.1/12.1 | 12/0 | (raw, 0) | - |
| STOP-GO (stops 10-150 s) | 0.19.2 | 252 | 2 | 20.6 | 0 | 7.7/11.0 | +3.5 % | +1.0 % | 7.5/11.6 | 5.1/11.0 | 2/0 | 5.7/11.2 | 0.5 |

**Wiggle past 60 s of age** was at most 0.3 m in every run.

**Ablations with no effect** on the six regular scenarios: bearing gate, IMU, and Doppler (except
live distance). The ultra caps had no effect there either, because accuracies stayed below 15 m; in
the bad-episodes scenario, adding them back alone produced the 421 m chords shown above.

### Display-side answers to the specific questions

- **Live re-smoothing of the growing trip:** confirmed, finding 1. It is per tick, whole trip, and
  run by 2-3 consumers.
- **Per-segment or per-run re-initialisation kinks:** runs are cut at a segment change or a gap over
  15 s. Segments are separate LineStrings, so no kink is drawn across them. Runs shorter than 3
  points are drawn raw inside a smoothed line, which could make a 1-2 point kink; none showed up in
  the smoothed maxima. Minor.
- **DEM/geoid effect on anything horizontal:** none. The DEM is sampled at the smoothed position, and
  only altitude changes. The cost is CPU (E2).
- **Kalman live dot:** not itself worse (lower RMS, no per-second jitter). Its failure modes are
  discrete freezes and leaps coupled to the gates and skip branches (findings 2-4). It also no longer
  sits on the line's last vertex.
- **Doppler distance:** distance only, but live and final diverge (finding 8).
- **Minimum-displacement gate at 1 Hz:** the gate itself is unchanged. What changed is how many
  fixes reach it: the hatch bypass means more stored points (+16 % walking, x1.9 car) and more
  zigzag chord length.

## 3. "Consumes more": inventory (new since 0.18.0)

| Item | Frequency | Condition | Weight |
|---|---|---|---|
| `GlobalMapViewModel.activeTrip`: full-trip `present()` (smoother + geoid + DEM + elevation smoothing + ascent) plus `TripSummaryCalculator.compute(raw, presented)` | 1 Hz, **x2** (cold flow collected by `liveSummary` Eagerly and by the init `combine`) | Whenever the VM is alive, including with the **screen off**. It stays alive in the saved bottom-nav back stack once the Map tab has been visited. | **High**, O(n) and growing; about 6 ms per call on the server JVM at 10.8k points, x5-15 on the phone, x2 |
| `RecordViewModel.liveTrack`: `present()` plus summary | 1 Hz | Record screen visible (`WhileSubscribed` 5 s) | Medium-high, O(n) |
| `StatsViewModel` live session `present()` | Per sampled emission | Stats screen visible | Medium |
| DEM tile decodes (`BitmapFactory.decodeByteArray` 256x256 plus SQLite blob read) | On LRU miss; the 4-tile LRU is shared by all consumers and every full-trip pass starts from the trip start | Offline DEM area covering the trip (z12, about 7 km tiles) | High on multi-tile trips, zero on single-tile walks |
| New `TrackPointEntity` copies (smoother, then altitude), `ElevationSample` list, anchors: about 3n allocations per call | Per `present()` | As above | GC churn |
| Room `observePoints` full re-query | Per insert, per observer | 0.19 stores about 2x more points in a car (hatch bypass), so 2x re-queries | Medium |
| `GnssStatus.Callback` (2 arrays allocated plus scoring) | About 1 Hz while GNSS navigates | **All modes**, whole session | Low CPU, but a process wakeup every second in non-ultra |
| Accelerometer `SENSOR_DELAY_UI` (about 16 Hz), 1 s batch; per sample `Triple` boxing, a `Sample` object, and 2 passes over about 32 samples | 16 Hz | All modes, whole session | Low (sensor hub); delivered to the main thread every second |
| Barometer | Every 5 s | Ultra | Negligible |
| Kalman predict/update, Doppler accumulate, gate checks, `RecordingDiagnostics` snapshot copy | Per fix | All | Negligible |
| Notification with diagnostics | Every 10 s (throttled, unchanged) | All | Negligible |
| Location retry poll | Every 15 s | Only while the provider is disabled | Negligible |
| EGM96 grid parse (about 2 MB, once) and resident memory | Once per process | First presentation | Memory only |

Not new: the ultra partial wake lock (it is in v0.18.0).

## 4. Recommended minimal target

### Recording path: revert to v0.18.0 byte-for-byte

**Revert to the v0.18.0 content** (`git show v0.18.0:<path>`, or `git checkout v0.18.0 -- <paths>`
in a worktree):

- `TrackPointProcessor.kt`. This brings back `PrecisionMode` with the ultra caps 30/25/15, the 1 s
  segment interval in ultra, no gates, no Kalman, no Doppler, no `noteSkipped`, and no counters.
- `AutoPauseDetector.kt`: no `imuStill`, no hatch bypass.
- `DisplayPositionGate.kt`: doc only.
- `RecordingService.kt`: the inline fused request, the raw dot computed before any branch,
  `effectiveIntervalMillis` passed to `process()`, and the insert without extras.
- `RecordingContract.kt`.

**Two deviations** in the reverted service, both free:
- Keep writing the four raw extra columns (R13). `pressureHpa` stays null.
- Keep `SettingsRepository`'s `distinctUntilChanged` (R14). It lives in another file, so it survives
  the revert on its own.

**Delete:**
- `recording/sensors/` (all of it), `RecordingSensors.kt`, `TrackKalmanFilter.kt`, `FixGates.kt`
  (including `DopplerDistanceAccumulator`), `RecordingDiagnostics.kt`, `DiagnosticsFormatter.kt`,
  `BarometricAltimeter.kt`;
- `data/settings/LocationSource.kt` and its setting, UI and strings;
- the notification diagnostics strings;
- the matching tests.

The schema stays at v7 (additive, no downgrade path needed).

**Resulting behaviour:** exactly production's recording (verified by construction: the replay's
0.18.0 pipeline *is* this code). The pre-existing 0.18.0 defects of finding 12 come back with it.
Hand them to the owner as a separate, evidence-backed decision, not as part of this revert.

### Display: keep the smoothing, smallest correct version

1. **Completed trips** (trip detail, merge preview, global-map historical): `TrackSmoother` via a
   geometry-only presenter. `present(points, smoothed)` returns the smoothed lat/lon, plus the geoid
   correction of altitude (E1) if the owner accepts the altitude shift.
   - No DEM, no barometer, no source-aware `AscentDescent`; revert E2-E4. The historical reload is
     then O(n) arithmetic with no I/O.
   - `TripSummary`/`HudAggregationCalculator` go back to raw-only signatures, since geometry
     smoothing does not feed them.
2. **Live trip** (Record, global map active trip, Stats live). **Frozen prefix, one shared producer:**
   - **Frozen prefix.** Keep the smoothed positions of points older than 60 s (at most 0.3 m of later
     revision in every replay) cached and never recomputed. On each tick, re-smooth only the last
     window (60 s plus about 10 points of overlap) and splice it on. Per tick this is O(window), not
     O(n), and drawn points older than a minute never move. The tail (the last minute) still adjusts
     by p95 2-6 m. That is inherent to any smoother; the only alternative is to draw the tail raw.
   - **One shared producer.** Compute this once in a single shared producer (`shareIn` with
     `WhileSubscribed`, owned by the container), not once per ViewModel and not `Eagerly`. Fix
     `GlobalMapViewModel.activeTrip`'s double cold collection in the same change (share it once), so
     nothing runs with the screen off.
   - **Minimal fallback, if even that is too much:** draw the live trip raw, as in 0.18.0, and
     smooth only after stop. The cost is a visible reshape of the trace at the moment of stop.
3. **Live dot:** the raw fix through `DisplayPositionGate`, as in 0.18.0 (D1 revert). It sits on the
   line's last vertex and has no freeze or leap coupling.
4. **GPX export:** raw geometry. Optionally geoid-corrected `<ele>`. Never the smoothed geometry
   unless the owner explicitly wants it.
5. **Toggle:** keep `smoothedTracksEnabled` (default on). It only switches the geometry pass.
6. **Doc sync in the same commit:**
   - ADR 0005: superseded or amended, including correcting the claim that the wake lock is new.
   - `AGENTS/ARCHITECTURE.md` and `AGENTS/GLOSSARY.md`: drop the gate, Kalman, Doppler, stillness
     and GNSS-monitor terms.
   - `TODO.md` §8.
   - The error record `2026-09-11-quality-gates-shred-trace-into-holes.md`: its "fix" is reverted, so
     record the revert as an attempt and reopen or annotate it.
   - The CHANGELOG.

### Risks and uncertain assumptions

- **Synthetic noise model.** White-noise-heavy scenarios exaggerate zigzag. FLP versus raw GNSS
  cannot be replayed, so finding 7 is inference.
- **Owner's settings unknown.** His actual interval setting (3 / 7 / 12 s) and Doppler speed
  behaviour are unknown. With a 3 s interval, 0.19.2 breaks segments at 9 s rather than 21 s, which
  shortens the chords of finding 5.
- **DEM cost unmeasured.** It could not be measured on JVM (Android `BitmapFactory`); it is inferred
  from the 4-tile LRU size, z12 tiles and the full-trip pass per tick.
- **ViewModel lifetime.** The Map-tab ViewModel's retention in the saved back stack follows from
  Navigation's `saveState`/`restoreState` semantics. It was not verified on a device.
- **Reverting R6 knowingly brings back production's holes and distance loss** in poor accuracy and
  at slow walking. That is the owner's stated preference, not a hidden regression; state it to him.
