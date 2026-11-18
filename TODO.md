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

- [x] **UX polish seen on the 0.24.0 emulator pass** (pre-existing, not regressions; closed 2026-10-15,
  owner-approved look, no emulator check): the waypoint edit sheet's media buttons now reuse the
  mark-point sheet's `MediaActionRow` (`ui/common/MediaActionRow`, icons and labels); trip detail
  Split/Crop shows one Cancel (the active toggle is disabled, its Confirm/Cancel row stays,
  `ui/history/TripDetailEditBar`); the Resume-trip picker shows "No trip to resume" when there is no
  completed trip (`ui/record/ResumeTripPicker`). Unit test: `EditModeButtonTest`; no Compose UI test
  (`ui-test-junit4` is not a project dependency).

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

- [x] **Orphan recovery races a sticky service restart** (`RecordingControllerImpl.recoverOrphanTripIfAny`,
  `RecordingService.beginRecording`): a `START_STICKY` restart creates the process, whose `AppContainer`
  finalized the `RECORDING` trip on IO while the service adopted it on main; if the service read first, it
  went on inserting points into a trip the recovery had just marked `COMPLETED`. Fixed 2026-10-20: a sticky
  restart resumes. `ActiveTripLock` orders the two (the recovery skips a trip while a service is alive in the
  process, the service reads its trip under the same lock), the recovery waits a 10 s grace and runs once per
  process, and a point insert or a finalization only applies while the trip is still `RECORDING`
  (`AGENTS/errors/recording/2026-10-20-orphan-recovery-races-sticky-restart.md`).

- [x] **Crash loop while recording, 0.27.2 preprod** (owner's phone, 2026-11-12). Closed 2026-11-12: 0.27.3's crash
  capture caught an `OutOfMemoryError`; the global map read the whole history at once. Streamed per trip with a bounded
  cache (`AGENTS/errors/recording/2026-11-12-crash-loop-while-recording-0272.md`).

## §4 Data

- [ ] **The Stats tab keeps every completed point.** `StatsViewModel.completedPoints` holds slim entities
  (`StatsPoints`, about 95 bytes a point: 23 MB for the owner's 241 637 points in November 2026, down from 56 MB) for
  as long as the tab's back-stack entry lives, so it still grows linearly with the history (about 115 MB at five
  times the data, against a 256 MB heap). Next: keep per-trip aggregates or primitive arrays for the engines
  (`StatsEngine`, `SpeedEngine`, `ExplorationEngine`), which needs their signatures changed. The trip detail holds a
  trip three times (Room's emitted list in `HistoryViewModel.observePoints`'s `combine`, the presented copy, the
  `TrackPoint` list), about 30 MB for a 60 000-point trip: bounded by one trip, not urgent. Found with the global map's
  out-of-memory crash (`AGENTS/errors/recording/2026-11-12-crash-loop-while-recording-0272.md`).

- [ ] **The live trip re-reads every stored point on each insert.** `TripDao.observePoints` (a Room
  `Flow<List<TrackPointEntity>>`) re-runs the whole query whenever a fix lands, so
  `data/trips/LiveTrackFeed` reads the full trip once per update (throttled to 1/s) and once more when it
  restarts after a screen comes back. Measured on the emulator (loaded host): about 2 s for 28,800 points on
  a restart, the remaining wait before the catch-up of an 8 h, 1 Hz trip
  (`AGENTS/errors/map/2026-10-21-live-trace-late-on-reopen.md`). Non-trivial: an incremental read (points
  after the last id seen, plus a cheap signal for the auto-pause purge, which deletes a suffix) changes the
  feed's contract with `LiveTrackPresenter`, which detects edits by comparing whole lists.

## §5 Tooling

- [x] **Anti-monolith allowlist to drain** (introduced 2026-09-01 with the pre-commit gate):
  `scripts/check_file_size.py` enforces 400 LOC per file and 75 LOC per function.
  `scripts/monolith_allowlist.txt` grants a 600 LOC tolerance and a full exemption from the
  function-LOC check to the files over threshold when the gate landed, so it started green with
  zero refactor. All entries drained on 2026-10-12: RecordScreen, GlobalMapScreen, TripDetailScreen,
  SettingsScreen, WaypointRelocate, WaypointDetailSheet, WaypointStylePicker, WaypointDateTime,
  MarkPointSheet, HistoryScreen, OfflineMapsScreen, AddOfflineAreaScreens, AddCustomAreaScreen,
  StatsScreen, PeriodBarChart, MainActivity, TrackMap, OfflineAreaManager and DemTileStore split into
  per-concern files with no behaviour change (the allowlist is empty; keep it that way).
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
  under which a hole's straight line counts as distance (`SmoothedTotals.pairDistanceMeters`), the hole chord's bounds
  (`HoleChords`: 0.5 m/s of chord, 30 s of evidence, 30 minutes, the frozen run's 8 m/s^2; fitted on trip 24), and
  the smoother's own `SmoothingModel`. The synthetic noise is 60 % white; fused-provider output is
  more time-correlated. Owed: a few real trips with a known path (a mapped road, a track) compared
  against the owner's feel for distance and moving time, at 7 s and in ultra-precision. Since
  2026-10-12 the drawn geometry is also scored on 41 real phone traces with a reference truth
  (`DOCS/research/tracking-precision-2/bench.md`, `improvement-loop.md`): cars only on Bay Area
  freeways (2020 Pixel 4 / Mi 8), walks mostly open sky; no bike, no urban drive, no tunnel.

- [x] **A hole over 60 s drops its straight-line distance even when the app never stopped** (closed 2026-11-18, owner
  decision, ADR 0006 addendum: a hole crossed while moving counts its chord and its span, `HoleChords`; resumes, restarts
  and merges are marked as interruptions by a two-step segment number). Original entry: `TraceContinuityTest` measured
  -14 % on a walk with a 3 min provider silence; the 60 s limit existed so an auto-pause or a resume added no distance.
  **Left**: trips recorded before, GPX imports and GPX replays carry no interruption marker; an auto-pause relies on its
  join's chord speed.

- [ ] **Slow-walk moving time reads a few percent low** (`PipelineEvaluationTest`: -3.6 % at 0.8 m/s
  and 1 s): below `SmoothingModel.LOW_SPEED_LINEARIZATION_MPS` the speed-only Doppler constraint
  becomes a zero-centred ring (`ConstantVelocityRts.speedOnlyUpdate`), which pulls a 0.8 m/s estimate
  that has dipped under 0.5 m/s further toward zero, so the smoothed geometry briefly stalls. Choosing
  the constraint from the *measured* speed instead would fix it but weakens the zero-velocity update
  at a stop whose Doppler noise reads above 0.5 m/s; needs its own evaluation. **Evaluated
  2026-10-12, left open**: four candidates (the magnitude constraint from the measured speed, alone,
  with a 3-fix or a 3-of-5 persistence test, and a Doppler-aided moving-time rule that leaves the
  geometry alone) each fixed the walk (-4.1 % -> -0.1 to -2.6 %) only by drawing stops longer (21 ->
  24-46 m on the stop-and-go walk) or counting stop time as moving (+2 points on the urban drive, +0.5
  on real drives); the synthetic Doppler noise at rest overlaps the walk's dips (`improvement-loop.md`,
  "TODO §8 pass", step 4). **Re-evaluated 2026-10-14** under the recalibrated still Doppler (resting
  pairs): rejected again, eight real drives/walks gain 0.06-0.47 points of moving time on creeping
  pairs (`improvement-loop.md`, step 3b). Needs real slow walks and stops.

- [x] **Bench zigzag index rewards cutting corners** (closed 2026-10-12: `zigzag_index_pct` is now the
  mean absolute window excess, weights unchanged, re-baselined on 0.23.0; curves on the car at 7 s now
  lower it, -2.6 %, where they raised the former index by 5.5 %; `bench.md`, metric revision). Original
  entry: it kept only the positive excess of each 50 m window, so a chord cutting a corner scored 0 and
  a curve following it slightly wide scored positive, which blocked curves at walking pace and through
  hairpins (improvement loop, iterations 2 and 4).

- [x] **SPEED/ALTITUDE colourings still draw chords** (closed 2026-10-12: each coloured pair carries
  its `TrackCurves.between` vertices, drawn as one multi-vertex feature of the same colour; feature
  count unchanged). Original entry: the per-pair coloured features did not go through `map/TrackCurves`,
  so a coloured trip at 7 s still cut its bends.

- [x] **Dense Doppler-still stops still wander** (closed 2026-10-12: inside a window where every Doppler
  reading within 3 fixes reads still, the zero-velocity update is held to 0.2 m/s and the stillness
  process noise applies from the first pass, `RunInputs.dopplerStill`; synthetic dense indoor stop drawn
  814 -> 340 m on an old trip, 282 -> 88 m on a new one; decision 0.9858, HOLDOUT 0.9895; owner's backup
  dense still drawn length 39.7 -> 18.8 km). Original
  entry: on the owner's backup 39.7 km of drawn path remained over Doppler-still pairs 15 s apart or
  less (fixes scattering 20-60 m at an optimistic 3-8 m accuracy); the stillness noise needed the first
  pass to find the receiver still, which the scatter prevented.

- [x] **Long Doppler-still windows wandered, distance and moving time counted the drift** (closed
  2026-10-14: `RunInputs.longStill` collapses a 60 s stillness to a point; `SmoothedTotals.restingPairs`
  removes a stop's pairs from distance and moving time; `TrackPointProcessor.segmentGapMillis` floors the
  segment gap at 15 s; `improvement-loop.md`, "Indoor stillness"; ADR 0006 addendum). FLP indoor stops
  drawn while still 210 -> 15 m and 1094 -> 19 m, distance error mean 82 -> 0.42 %; owner trip still drawn 1,152 -> 194 m,
  distance 28.53 -> 27.48 km (reference 27.22-27.52), moving time 46.9 -> 44.6 min (reference
  42.2-43.9, a residue stays). The live-distance side effect is closed too (2026-10-14, step 6 of the
  same pass): a step inside a long stillness is a resting pair (`SmoothedTrack.longStillStep`), so the
  live tail stops counting the shift between two windows' collapse points; `live_vs_final_pct` on the
  two indoor stops 2.70 -> 0.05 % and 2.26 -> 0.21 %, peak above the stored figure during the stops +5.3 and +3.9 -> at most +0.2 %
  (`LiveTotalsIndoorStopTest`).

- [ ] **Resting pairs only exist at 1 Hz** (`SmoothedTotals.DOPPLER_STILL_MAX_PAIR_MILLIS` = 2 s): at the 3 s
  and 7 s settings a stop's Doppler-still pairs never rest, so its smoothed wander can count as distance
  and moving time (a long stillness still collapses through `longStillStep`). Evaluated 2026-10-15
  (`improvement-loop.md`, "3 s cadence with auto-pause", steps 2b-2d): a cadence-independent run (15 s or
  30 s and 3 still readings) broke real walks' distance at 7 s (+44 %, hard constraint) and, on moving time
  alone, worsened the FLP-like walk at 3 s (-4.7 -> -5.1 to -7.0 %) for gains at 7 s only. Needs a walk
  model whose slow turnarounds next to Doppler dips are checked against real 3 s walks. **Uncertain zeros,
  2026-10-21** (`improvement-loop.md`, "An indoor start and a placeholder bearing", step 1b): pairs up to 15 s apart
  whose two readings are an exact 0 m/s under a speed accuracy of 1 m/s or more (the fused provider's indoor signature)
  counted as still pairs of the 15 s resting run: every bench case identical (no bench trace holds such a reading,
  the FLP-like walk's dips report the profile's accuracy), owner trips -9 m and -9 s on one trip; rejected as
  unmeasured where it could hurt (2-3 such zeros per owner trip fall inside movement). The indoor start that
  motivated it is handled by the purge instead (`StationaryPurgeAnchor`, segment that never left its first point).
  Needs a walk model whose dips carry the provider's rounded speed accuracy. **Day trip, 2026-10-21**
  (`improvement-loop.md`, "Moving time, dense drift and a pull-away", item 1): moving time is now cadence-independent
  through the positions, not the Doppler alone: a run of still readings bounded by moving ones within 45 s, whose raw
  fixes on either side lie closer than half the Doppler's travel over the span, counts no moving time (`ShortStops`;
  real drives at 1-3 s 0.1-0.3 points closer, the owner's day trip 74.2 -> 72.9 min); applied to distance too it cost the
  held-out walks (HOLDOUT 1.0023), so distance keeps the dense rule. Uncertain zeros rejected again on a measured case:
  the 3 s indoor-stop scenario lost its walk out (distance -0.2 -> -2.4 %), and on the day trip exact zeros under a
  1-3.8 m/s speed accuracy also fall inside real walking (an arrival, a walk out of a shop). Open: the day trip still
  measures 72.7 min against a Doppler "either" reference of 71.8 min; the difference is the Doppler dips the positions
  crossed at travel speed (a reference counting them reads 72.8 min), which the app counts as moving on purpose.

- [ ] **Reversal hooks at walking turnarounds stay** (item 4 of the 2026-10-14 pass, rejected: extra
  manoeuvre noise across a speed dip between opposite headings worsened SYNTHETIC walk-flp zigzag,
  heading jitter and distance, and improved no real walk; `improvement-loop.md`, step 4a). The hooks
  remain visible at the ends of owner walks and in slow corners. Needs a different mechanism (a
  velocity reset at the dip rather than more noise). **Velocity reset tried 2026-10-15** (`improvement-loop.md`,
  "3 s cadence with auto-pause", steps 4a-4d): velocity variance alone at a dip between opposite bearings,
  or at a start from rest, gave no clean win (FLP-like walk at 3 s heading jitter +5 to +150 %, real
  walks 1.001-1.002) and the synthetic hooks grew slightly (2.68 -> 2.84 m): the overshoot is not carried
  momentum. Needs a bench metric of the hook itself on real walks with turnarounds (none in the datasets)
  before another mechanism. **Departure offsets, 2026-10-20** (`improvement-loop.md`, "Paused resumes and the
  speed accuracy", item 2): on the owner's 2026-10-19 trip two departures on foot are drawn up to 9.2 and 7.5 m
  off their own fixes for their first 30-45 s, after a poor first fix and Doppler bearings 40-60 deg off the path
  at a claimed 0.2-0.3 m/s (the phone's walking Doppler also reads about 8.5 % low). A speed-accuracy floor at
  walking speeds (0.3 + 0.08 x speed) cut them to 6.9 / 5.0 m but broke the real 1 Hz walks' heading jitter
  (+13.9 %); confined to a run's first 30 s it cut them to 7.0 / 5.2 m with no bench gain; down-weighting the poor
  first fix changed nothing. Same need: a measure of the hook on real departures before another mechanism.
  **Placeholder bearing, 2026-10-21** (`improvement-loop.md`, "An indoor start and a placeholder bearing", step 2): part
  of the owner's stop-edge hooks came from the fused provider's 90.0 placeholder bearing, now ignored
  (`FakeBearing`; owner hooks 10.8 / 7.0 / 3.2 -> 6.8 / 5.2 / 1.6 m). What remains (6.8 m at that arrival, a 2.7 m/s
  reading at a 9.6 m fix) and the hooks without a placeholder stay open here.

- [ ] **A biased Doppler bearing on a walk pulls the line off its fixes** (2026-10-21 day trip, `improvement-loop.md`,
  "Moving time, dense drift and a pull-away", item 2): the fused provider's walking bearings read 15-30 deg off the path for
  40 s; the line follows them and the robust reweighting then down-weights the fixes it has left. The sub-second part is
  fixed (`RunInputs.velocityInflation`, 18.2 -> 12.9 m); the remaining 12.9 m is the bias at the 1 Hz balance, which real
  1 Hz walks need tight (inflating there: TUNING heading jitter +19 %). The same balance kept the day trip's bus 12-15 m
  beside its fixes for 25 s after boarding at 1.2-2.4 m/s (14.6 m; releasing the still readings at the pull-away and Huber
  weights for a lasting offset changed nothing, items 3a-3b). Needs a bearing-bias estimate per stream window, or a
  reweighting that does not turn a persistent position residual against the positions.

- [ ] **Network and refused fixes at 12 s** (2026-11-10, ADR 0006 addendum; owner trip 18): fixed, a paused departure
  across a fix refused at the ceiling, segments shredded at a stop on network fixes, coarse network fixes amid a drive.
  **Open**: a moving recorder still breaks a segment at a hole made of refused fixes (stored-to-stored rule; since
  2026-11-18 such a hole over 60 s counts its chord when crossed while moving, `HoleChords`); a coarse fix at a segment's last GNSS fix (no reading after it in the
  segment) stays drawn where reported (trip 18 23:22:51, 37 m); the departure's 38 s refused pair is drawn straight and
  the criterion lists it as a hole. Owner answers (2026-11-11, ADR 0006 addendum): D3 fixed (`StartJumps`); D5 and D6
  not defects once looked at (the "180 m in the destination stop" window held a real 140 m walk, the bar credits 35 m in
  one GNSS burst reading a confident 1-1.3 m/s; the arrival's 230 m under exact zeros is the car's approach into the car
  park). Left: the start jump's exit is a straight join (it crosses a building corner on trip 18), and a start jump at a
  trip's first fixes or at a segment starting away from the last stop is still arbitrated by the reweighting.

- [ ] **Short walks under exact zeros** (2026-11-15, `CoherentWalks`, ADR 0006 addendum; owner principle: a smooth,
  logical trajectory is a real move). Fixed when the provider's velocity sees part of the walk (trip 22 walk to the car and
  back 0 -> 50 m). **Open**: a walk wholly under exact zeros (no reading at 0.3 m/s or more along it) still rests, and so
  do the moves around the door after it (trip 22 10:01:05-10:02:27): on this phone the positions alone are the night
  drift's signature (15-50 m smooth walks at 1-2.4 m/s while asleep, 15 m per hour in the still windows once exact zeros
  are allowed). The seed's speed-accuracy bound (2.5 m/s) separates one real walk (1.8-2.7 m/s) from two night bursts of
  agreeing readings (2.9-3.3 m/s, one drawn 62-81 m without it): a thin margin fitted on one phone. Needs more field logs with short real walks next to home, and another witness
  (step counter, activity recognition: a new sensor, owner decision).
- [ ] **Bearing accuracy is not stored** (2026-11-15, ADR 0006 addendum, item 2): the field log records it (15-95 deg on a
  1 Hz walk), Room does not, so the smoother cannot weight a Doppler bearing by it. Adding it is a schema change (Room
  migration); the 2026-11-12 walk that raised it showed no over-smoothing (offset a 10.9 m translation, shape residual
  2.3 m RMS), so it waits for a case it would fix. **2026-11-18**: the trip 25 car-park exit (readings at 6 m/s pointing
  east under a 180 / 73.5 deg bearing accuracy, drawn 47 m off across a building) was such a case; fixed without the field
  by the placeholder's signature (`FakeBearing`: a chain opening within 0.5 deg of 90 and drifting under 10 deg). Still
  open: a wrong bearing with a poor accuracy away from 90 (the provider's heading filter converging from another start,
  e.g. 45-90 deg accuracies on chain openers elsewhere) is taken as a confident direction.

- [ ] **A still phone with auto-pause off, at 3-12 s** (2026-11-09, `StillStops`, ADR 0006 addendum): fixed for the bulk
  (home 160-230 -> about 30 m per hour, 3-4 -> 0.4-0.5 min per hour; night jumps of 130-210 m gone). **Open**: the 30 m per
  hour left (stop edges, GNSS bursts between still runs whose readings are not uncertain zeros), the 3 s FLP-like indoor
  stop's walk out under zeros resting its first fixes (moving time -0.8 -> -3.5 %), and the CPU cost (+14 % per fix at
  1 Hz), and a walk leg ending in a stop under readings below 0.5 m/s rests at 7-12 s (10-13 gym locker leg credited
  4.4 -> 0 m; the approach trim needs a confident moving reading before it). A loop-bridging rule (two stops 5 minutes
  apart at most, returning, readings within 1.5x their speed accuracy, reach under max(30 m, 4x accuracy)) took 13-25 %
  of the home residual in a probe but needs the live tail to un-count pairs frozen before the return (ADR 0006 addendum,
  "Verified before merge"). Needs more 0.26.x field logs with auto-pause off.

- [ ] **Short moves between two pauses are not recorded since the 30 s confirmation** (2026-11-01, `improvement-loop.md`,
  "Nights at home, departures and arrivals", item 1; partly fixed in the final wave, "Final wave"): a paused departure is
  confirmed over 30 s. **Fixed**: the release now starts where the movement began (`DepartureStart`: the stop's last still
  reading when the positions confirm, and a walk to the car before a wait under 2 minutes); 10-28 15:59 credited 0.42 ->
  0.97, six departure checks of the owner matrix FAIL -> PASS. **Open, decided**: a move alone that ends within 30 s (six of
  11-34 m on the 9-day trip) still never resumes: at 1 Hz the night bursts read 5-12 m of accuracy and draw 10-38 m chords
  in 6-14 s, only their speed accuracy (0.38-0.95 against 0.21-0.30 m/s) separates them, on one phone; a short first move
  before a wait whose reach stays under 15 m (10-27 21:56, 10-28 17:31: delay 104-134 s, distance credited in full).
  **Open, limits**: 10-30 21:45 parking manoeuvres at 7 s (readings and positions out of phase for 3.5 minutes: none
  credited; at 3 s now credited 1.17); 10-28 15:59 at 7 s / 12 s (0.47 / 0.61) and 10-21 16:58 at 12 s (0.73): the walk's
  runs are too sparse to confirm; 10-15 16:35 at 12 s (readings within their speed accuracy). Needs more field trips at
  7 s / 12 s (the owner records at 3 s and ultra).

- [ ] **Auto-pause switched during a recording** (2026-11-08, record
  `AGENTS/errors/recording/2026-11-08-autopause-switch-releases-held-fixes.md`): fixed, off while paused records from now
  and every switch restarts the detector (field logs of trips 14-16: switch-off releases 9 831 / 4 888 / 0 fixes -> 0,
  instant pauses after a switch-on 22 / 11 / 0 -> 0). **Open, limits**: the 2 minutes after a switch-on are stored like
  a recording's start (a 12 s night jump of 160 m kept on trip 15); a departure not yet confirmed at a switch-off loses
  its held start (30 s at most); a walk back under a 0.4 m/s Doppler at about 0.25 m/s (trip 14, from the shop) still
  pauses 2 minutes after the switch-on and its last 76 s stay held. Needs more 0.26.x field logs with the random mode.

- [ ] **Nights at 7 s and 12 s with auto-pause** (2026-11-01, final wave): night 1 at 12 s stores 3 segments (419 m, 7 min),
  night 2 at 7 s one (140 m, 1.1 min): a 12 s cadence samples four bursts in a row and none of their dips, a 30 s streak of
  four readings. Six fixes at least per confirming streak emptied night 1 at 12 s but lost two real walk departures at 12 s
  (10-15 15:06, 10-27 22:22): rejected. Same 3 s and ultra nights: empty.

- [ ] **Moving time at 7 s and 12 s** (2026-11-01, final wave, item 4): against the trip's dense cell, the sparse cells of
  10-13 count +3-5 % (post-stop drift on still pairs 2.2 -> 2.4-3.2 min, stop edges 1.1 -> 3.6-5.1 min); against the cells'
  own Doppler references the sign flips by trip (10-15 -3 to -4 %, 10-19 / 10-21 +3 to +5 %), those references counting a
  stop edge whole and crossing no dip at 12 s. Judging sparse pairs on their readings (still-still with a raw chord under
  0.3 m/s: none; a stop edge by readings: half) fixed 10-13 and cost 10-15, 10-21 day and 10-22 2-4 points: rejected. Needs
  a sparse-cadence moving-time reference built from a dense recording of the same trip, not from the sparse cell itself.

- [ ] **The gym walk-in at 7 s and 12 s** (2026-11-01, final wave, items 2 and 3): 3-5 fixes that zigzag (chord / path
  0.33-0.6): no `PositionWalks` window, so with auto-pause the walk to the locker is cut (0 of 3-5 fixes stored) and
  without it the walk is drawn 18-21 m off its fixes, collapsed into the stop. Fixed at 3 s and ultra (re-anchor on a
  position walk). A sparse window of 3-4 fixes let the bench's harsh 7 s dense stop pass (2026-10-21): left.

- [ ] **A long indoor stop collapses to the mean of its drift** (2026-10-21, `improvement-loop.md`, "A walk under a still
  Doppler"): the walk into a climbing gym is now drawn (`PositionWalks`), but 20-35 minutes of indoor drift still collapse
  to one point, 15-20 m from where the fixes sit at some moments (10-13 15:57 19.7 m, 10-21 16:45 18.3 m), the same as at
  home. Short carries inside the stop (11-14 m, under a nonzero Doppler) are now drawn and counted, which splits the stop;
  whether each was a real carry or slow drift is unknown. Needs a ground-truth stop (phone left at a known spot for an hour)
  before any change to the collapse point (arrival point vs mean).

- [x] **50-100 m single fixes at a standstill between long holes still draw short needles** (closed
  2026-10-12: at a standstill the isolated-fix threshold is max(50 m, 3x accuracy) and runs of three
  qualify, `IsolatedFixes`; owner's backup needles 17 -> 10, the rest at driving speed or next to a fix
  reporting motion or no speed; bench lone-fix scenario 3 -> 0 needles, decision 0.9830, HOLDOUT
  0.9895). Moving, the 100 m threshold stays.

- [x] **A curve is never drawn across a short segment break** (closed 2026-10-12: `map/TrackCurves`
  curves across a break of at most 15 s, the smoother's run horizon; bench, 1 s car with 4-10 s
  dropouts: corner 22.3 -> 9.6 m, decision 0.9960, HOLDOUT unchanged). Longer breaks stay straight or
  dashed joins.

- [x] **The raw view curves too** (closed 2026-10-12, owner decision: the raw view draws strictly
  straight lines; `TrackPresenter.straight` drops the stored bearing from every drawn raw point, live
  view included, so `map/TrackCurves` never curves it). Original entry: `toTrackPoint` carried the
  stored Doppler bearing, so raw fixes curved under the same guards, a broken bearing stream included.

- [x] **The live tail decides the bearing verdict on its own window** (closed 2026-10-12: the live
  drawing and totals carry the history's counts, `BearingTally`; live vs stored distance at worst
  0.70 -> 0.13 % on TUNING, 0.36 -> 0.09 % held out, score unchanged). Original entry: a 60 s window of
  a phone with streaks of bearings disagreeing with its positions was called broken while the whole
  trip was not (Samsung A52, Hervanta, 1 s).

- [x] **Tight urban drives at 7 s measure short** (closed 2026-10-12: distance follows the drawn
  curve, `HeadingCurves.lengthRatio`; sound urban drive at 7 s -5.1 -> -2.0 %, real drives at 7 s mean
  error 0.134 -> 0.085 %, decision 0.9867, HOLDOUT 0.9937). The remaining -2 % is the 4-fix
  roundabout, whose 90-degree steps exceed what one arc per pair can follow; no urban real data yet.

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

- [x] **Live top speed still reads the raw Doppler of every fix** (closed 2026-10-13): the live peak
  (`TrackPointProcessor.currentTopSpeedMps`, folded by `StatsViewModel.liveBoostedSpeedRecords`) is the
  shared `stats/RobustSpeedPeak` rule (3-sample median peak), fed per fix as `SpeedEngine` samples a
  stored point, so the live value equals `SpeedEngine.topSpeedMps` over the same points.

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

- [x] **GPX export omits the new per-point columns**: closed, `pt:verticalAccuracy`, `pt:speedAccuracy`
  and `pt:provider` now export and re-import next to `gpxtpx:speed`, `gpxtpx:course` and `pt:accuracy`
  (`pressureHpa` stays null since 0.20.0, not exported).

- [x] **R8 keep check for the bundled geoid resource**: `res/raw/egm96_15min.bin`, read via
  `R.raw.egm96_15min` by `stats/elevation/GeoidFactory`. Verified on a minified `assemblePreprod`
  build (`isShrinkResources = true`, 2026-10-12): the APK keeps the entry as `res/lP.bin`
  (2,077,974 bytes, magic `EGMG`), `resources.arsc` maps `raw/egm96_15min` (0x7f0c0000) to it, the
  dex holds the matching `const/high16` reference, and `mapping.txt` keeps
  `AppContainer.geoidOrNull()` calling `GeoidFactory`. No keep rule was needed. Build-level evidence
  only: the on-device load of the grid is covered by the owner's visual pass, not by this check.
