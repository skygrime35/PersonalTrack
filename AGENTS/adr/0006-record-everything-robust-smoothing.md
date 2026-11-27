# ADR 0006 — Record every fused fix, smooth robustly at read time, measure the smoothed geometry

Date: 2026-09-23 · Status: accepted

## Context

0.20.0 restored production 0.18.0's recorder (ADR 0005, "Superseded in part") and kept a read-time
display smoother the owner likes. 0.18.0's recorder decides at record time, fix by fix, what to
throw away: an accuracy ceiling and dynamic caps (tighter in ultra-precision), a warm-up cap, an
implied-speed rejection, an anchored minimum-displacement gate, and a stationary escape hatch that
skips fixes near the auto-pause anchor. Each is a one-shot decision taken from the past alone, and
the replay audit (`DOCS/research/tracking-precision-2/regression-audit.md`, finding 12) measured
what they cost: a slow walk shredded into single-point segments, distance lost at every break in
poor-accuracy driving, a live dot frozen past the ceiling. 0.19 tried to fix gates with more gates
and a live Kalman filter, and made everything worse
(`AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md`).

The second research round (`DOCS/research/tracking-precision-2/state-of-the-art.md`,
`apps-in-practice.md`) is unanimous: well-regarded recorders take the fused provider's fixes and
filter nothing destructively at record time; hard gates create chords and lost corners; the gain
comes after the fact, from forward-backward smoothing with Doppler velocity and robust (Huber,
Cauchy) weights instead of rejection. The owner's constraints: 0.18.0 is the reference the owner trusts,
and battery use must not grow.

## Decision

1. **Record every fix the fused provider delivers.** Same `FusedLocationProviderClient` request as
   0.18.0 (priority, intervals, ultra-precision's 1 s and wake lock, no new sensor). `recording/
   TrackPointProcessor` stores every fix except: accuracy past a 100 m sanity ceiling (a cell-grade
   fallback that carries no trace shape), a duplicate or out-of-order timestamp, and a corrupt
   teleport (farther than 300 m *and* faster than 70 m/s from the last stored point, the definition
   `Geo.plausibleDistanceMeters` already used) that the next fix does not confirm. Fixes during an
   auto-pause are not stored; auto-pause and its purge stay, but the escape hatch is gone and the
   purge never deletes a point the smoothed geometry shows moving (`StationaryPurgeAnchor`). A
   segment breaks only on a real hole: a stored-to-stored gap past 3x the effective interval (every
   auto-pause is one), or the resume of a completed trip. `recording/FixPipeline` holds every
   per-fix decision, the live dot first, so it never freezes.
2. **Smooth robustly at read time.** `stats/smoothing/RobustTrackSmoother`: a 2D constant-velocity
   Rauch-Tung-Striebel smoother per run, position weighted by the reported accuracy, Doppler speed
   and bearing as velocity measurements, a zero-velocity update at standstill, process noise from the
   apparent regime, and iteratively reweighted passes (plain, Huber, Cauchy) so an outlier keeps a
   vanishing weight instead of being deleted. `TrackPresenter` (trip detail, merge preview, global
   map) and `LiveTrackPresenter` (the live trip, frozen prefix unchanged) draw it when "Smoothed
   tracks" is on; off, the map draws the stored fixes, now dense and noisy: the honest raw view. The
   live dot stays the raw fix; the GPX export stays the recorded geometry.
3. **Distance and moving time are the smoothed geometry's.** `SmoothedTotals`: every consecutive
   pair's plausible distance, a hole in a segment counting its straight line only up to 60 s; moving
   time is a pair's dt up to 60 s while the smoothed geometry moves at 0.3 m/s or more. The recorder
   keeps the same totals live (`LiveSmoothedTotals`: pairs frozen past 60 s, the tail re-smoothed per
   stored fix), `TripFinalizer` stores them at stop, `TripMetrics` recomputes them after a split,
   crop, merge or GPX import, and the Stats engines attribute each trip's stored totals over time in
   proportion to its fixes.

## Rationale

`PipelineEvaluationTest` replays synthetic ground truth through the production 0.21 pipeline and
through 0.20.0's recorder (test copies), 7 scenarios at 1 s and 7 s
(`DOCS/research/tracking-precision-2/pipeline-0.21-evaluation.md`): the drawn trace is closer to the
truth in every one (RMS 2.6-5.1 m against 4.2-19.2 m in ordinary conditions), the stored distance is
within 2.2 % everywhere (0.20.0: -58 % to +99 %), the trace is cut only at real holes (0.20.0: up to 74
segments on a slow walk), and the live distance ends within 0.11 % of the stored one. Summing raw
fixes was only tolerable while the gates thinned them; with every fix stored it is a random walk
(+81 % on a 1 Hz walk), hence distance from the smoothed geometry.

## Consequences

- Battery: same request and sensors as 0.18.0. New costs are CPU, about 179 us per stored fix at
  1 Hz on the build host's JVM (1-2 ms on a phone), and more Room inserts in ultra-precision.
- Storage: about 150 bytes per point, every delivered fix: 77 KB per hour at the default 7 s,
  540 KB per hour at 1 s (up to 5x 0.18.0 on foot in ultra-precision).
- The global map smooths per trip through `ui/map/TripSmoothingCache`: a reload re-smooths only the
  trips whose points changed (about 2.7x the 0.20 smoother per point); rendering stays bounded by
  `TrackDownsampler`.
- Existing trips keep the distance and moving time they were stored with until an operation
  recomputes them; `MetricsHealer` stays at version 1, which every existing install already ran, so
  there is no mass rewrite. A crop, split or merge of an old trip now measures its smoothed geometry.
- More altitude samples would inflate the 3 m ascent/descent hysteresis (measured: x10 or more on
  dense noisy altitude), so `TripSummaryCalculator` averages altitudes over +-45 s first; top speed is
  the peak of a 3-sample median (`SpeedEngine.robustPeak`).

## Alternatives considered

- **Keep 0.18.0's gates and only fix the three defects** (a longer ultra segment interval, no escape
  hatch at walking pace, the dot before the ceiling): each fix moves the failure to the next gate,
  exactly the 0.19 lesson; the gates still delete information the smoother would have weighted.
- **Live Kalman filtering at record time (0.19)**: the dot froze and leapt with every gate it
  inherited, and the stored trace barely improved. Rejected again; filtering is read-time only.
- **Distance from the Doppler integral**: no shape, and live and final disagreed in 0.19 (+9 % vs +15 %
  on a walk). The smoothed geometry uses the Doppler already, through its velocity measurements.
- **Moving time from gaps only**: counts every stop shorter than the auto-pause delay as moving, now
  that those stops are stored. The smoothed speed is the physical criterion.
- **Distance from the UI's live feed**: it only runs while a screen observes it; the notification and
  the stored figures must not depend on that.
- **Raw GNSS measurements, map matching**: out of reach or harmful (ADR 0005, research round two).

## Addendum (2026-10-12): a trip never stopped draws continuous

Owner report on preprod 0.21.0: "sometimes there is empty space between two traces, although I never
stopped the app". Two mechanisms, confirmed by replay (`recording/TraceContinuityTest`):

1. **Every renderer drew one line per `segment`.** A segment breaks on any stored-to-stored gap past
   3x the effective interval, 3 s in ultra-precision: a tunnel, a provider silence, a run of fixes past
   the 100 m ceiling, every auto-pause. Each break was empty space on the map, in the SPEED and
   ALTITUDE colourings too. Now `map/TrackGeometry.kt` `continuousLineOf` draws one trip as one line
   with a straight join across each break, and the pair calculators keep the cross-segment pair.
   Different trips are never joined. The resume and merge joins, where the user did stop, are joined
   too: the owner's rule is no empty space inside a trip. Segments keep every other meaning (distance
   and moving time across a hole, smoother runs, GPX `trkseg`).
2. **The departure from an auto-pause was never stored.** Nothing was stored while paused, and the
   pause resumes only once movement is confirmed (two Doppler fixes, or a drift past twice the
   radius), so the trace restarted at the confirming fix: 93 m from the stop for a car pulling away
   at 7 s, 16 m on foot. `FixPipeline` now holds back the last `MAX_HELD_FIXES` (120) paused fixes
   and, on resume, stores those from the last one still within the stop's drift radius before the
   resuming fix: the join hides 18 m of travel instead of 104 m in the car, and that stretch counts
   in the distance. The segment boundary stays where the pause was, so pause semantics are unchanged.

Ruled out: the smoother's run split at a segment change or a gap over 15 s, and its raw copy of runs
under 3 points (same `LineString`, a seam at most, never a gap); the live presenter's frozen-prefix
junction (one list, at most 0.4 m of seam); `TrackDownsampler`/`SegmentThinning` (they keep each
segment's endpoints, which are exactly the join's ends). Not changed: the 100 m ceiling (past it a
fix is a network fallback; the join now covers such a run), the 3x segment rule, and the distance
rule (a hole over 60 s still counts no distance: -14 % on a walk with a 3 min silence, open in
`TODO.md` §8). A dashed style for the joins is an idea (`DOCS/IDEAS.md`), not done: it needs a
dash layer (or a data-driven dash pattern, not verified on the MapLibre Native version in use) in
four renderers, none of them JVM-testable.

## Addendum (2026-10-12): bench-driven improvement loop on the drawn trace

An autonomous loop scored candidates on the real-trace bench (`DOCS/research/tracking-precision-2/
bench.md`: 41 phone traces with a reference truth, a composite score frozen before the first
iteration, hard constraints on gaps and on any tuning metric worse by 5 %, a held-out set to catch
overfitting). Log: `DOCS/research/tracking-precision-2/improvement-loop.md`. Two changes accepted,
four rejected; request, priority and sensors untouched (battery unchanged).

1. **Curves between sparse points** (`map/TrackCurves.kt`, display only). The smoothed heading rides
   on each drawn point (`bearingDeg`, set by `SmoothedTrack.applyTo`) and `continuousLineOf` draws a
   cubic Hermite arc between two points of a segment instead of a chord when both carry a heading,
   one end moves at 2.5 m/s or more, the headings lie on opposite sides of the chord and none is more
   than 75 deg off it. Drives at 7 s: corner depth mean / p95 6.24 / 12.45 -> 3.88 / 6.68 m (held out:
   7.24 / 11.84 -> 4.84 / 9.93 m), heading jitter 2.0 -> 1.2 deg. Walking keeps chords: the bench's
   zigzag index (positive length excess only) penalises any curve at walking pace. The bench samples
   offsets at the drawn points only, as before; the shape metrics read the curved line.
2. **Correlated 1 Hz walking fixes** (`RunInputs.correlationInflation`): in the walking regime, on
   fixes with a Doppler vector, the filter's position variance is scaled by `max(1, 3 s / step)`;
   the robust residuals keep the nominal sigma. Tuning walks at 1 s: zigzag index 1.29 -> 1.14 %,
   heading jitter 7.69 -> 7.08 deg, distance error 0.82 -> 0.59 %; the 7 s cadence is untouched.

Composite (1 = 0.21.1): decision 1.000 -> 0.951, held-out 1.000 -> 0.964. Rejected: walking curves,
hairpin curves, lower walking process noise, Doppler-lag compensation of the curve headings (numbers
in the log). Finding: on real walks the smoother is not worse than the raw fixes once both are
compared on the same fixes; their error is a slow bias no smoother removes, so offset gains on foot
need information the app does not have (no road snapping, by decision).

## Addendum (2026-10-12): a broken bearing stream cannot steer the smoothed track

Emulator check of 0.22.0 (`/home/ubuntu/tools/personaltrack-emu`, a 7 s urban drive with a 40 m
roundabout and right-angle corners): the raw view drew the roundabout as a loop, the smoothed view
folded it into a self-overlapping spike. `geo fix` cannot set a course, so the app received bearing 0
with every non-zero speed, and the smoother took it as a confident Doppler direction (a few degrees
at 10 m/s). Real phones send real bearings, but a device sending a zeroed, frozen or default bearing
must not be able to wreck the trace. The robust reweighting does not save it: its residuals are taken
against a first pass the wrong bearings already bent.

Decision: `stats/smoothing/BearingConsistency` checks each bearing (at most one every 5 s) against the
bracket of two raw-position chord headings around its fix (chords at least 3x the sum of their ends'
accuracies, at most 30 s, and consistent with the Doppler distance over the same fixes; rejected
more than 45 deg outside the bracket). When at least a quarter of at least 5 tested bearings of the
smoothed window (the whole trip on a full smooth, every run of it) are rejected, the stream is broken
and every Doppler vector of the window becomes a speed-only reading: the speed magnitude stays, the
direction comes from the positions. A run too short to smooth no longer copies a broken bearing into
its velocity either, so `map/TrackCurves` (which curves the smoothed view with the smoothed heading)
never sees one in the smoothed view. Not per fix: on the bench's worst real phone (Samsung A52,
Hervanta) streaks of bearings disagree with biased, frozen positions and were the closer of the two to
the truth; demoting them per fix raised the TUNING walking heading jitter by 17 % (hard constraint).
Rejected share over the 82 real bench cases: 0 in 67, at most 8.6 %; broken streams on the urban
drive: 44-77 %.

Measured on the new SYNTHETIC scenarios (urban drive at 1 s and 7 s, bearing sound / zero / frozen /
random; `BadBearingTraceTest`, `DOCS/research/tracking-precision-2/improvement-loop.md`): cross-track
p95 11.0-32.4 m -> 4.2 / 7.5 m (sound: 3.1 / 6.6 m), corner depth mean 21-36 m -> 8.3 / 10.2 m (sound
7.1 / 10.7 m), roundabout loop area at 7 s 0-21 % -> 73 % of the true circle (sound 87 %). Real cells
(TUNING, HOLDOUT) unchanged to three decimals; smoothing cost unchanged (bench runtime per fix within
noise). Not changed: the raw view (smoothing off) still curves with the stored bearing under the
`TrackCurves` guards (`TODO.md` §8), and a live tail window decides on its own 60 s, so on that A52
the live distance ends up to 0.7 % off the stored one (was 0.1 %).

## Addendum (2026-10-12): needles and stop clouds at breaks

A private replay of the owner's real backup (aggregates only, `AGENTS/errors/recording/
2026-10-12-needles-at-breaks.md`) found the smoothed view drawing out-and-back needles at signal
breaks (29, the longest 702 m between its joins), pre-0.21 stops as clouds of jumps (118.7 km of drawn
path at standstill) and 1 s recordings shredded into raw fixes. One rule caused all of it: a run ended
at every `segment` change and every gap over 15 s, and a run under 3 points was copied raw, so a fix
alone between two holes was never judged, and since 0.21.1 the continuous line joins it.

Decision (`stats/smoothing`, read time only; storage, the raw view and the GPX export unchanged):

1. **Isolated far fix** (`IsolatedFixes`): a run under 3 points whose two joins both exceed
   max(100 m, 5x its accuracy) and twice the straight line between its neighbours is drawn on that
   line at its own time, with the smallest weight. Chosen over a robust test across holes under 60 s:
   the needle is a shape whatever the holes last, and the rule leaves the runs alone. The live tail
   decides once the next fix arrives (the point stays raw until then, never frozen before).
2. **Runs ignore a segment change within 15 s** (`RobustTrackSmoother.startsNewRun`). Segments keep
   every other meaning: the distance rule across a hole, the straight join, curves only inside a
   segment, GPX `trkseg`.
3. **Stationary bridge**: inside one segment, a gap over 15 s whose two ends read a Doppler under
   0.5 m/s and lie within max(30 m, 3x accuracy) of each other stays in the run, modelled as a 5 s step
   with the stillness process noise and a zero-velocity update held to 0.2 m/s at both ends (old trips
   store no speed accuracy; the 1 m/s fallback could not hold a stop). Within one segment only: a
   segment change past 15 s (auto-pause, resume, merge) still cuts the run.
4. **Run-end jump at a standstill** (`RunInputs`): the first or last 1-2 fixes of a run, past a jump
   over 50 m and 15 m/s while the Doppler at both ends reads still, start at the smallest weight, when
   the inner side holds more fixes.

Bench (`DOCS/research/tracking-precision-2/improvement-loop.md`, "Break patterns", eight new
SYNTHETIC scenarios): decision 1.000 -> 0.981, TUNING and HOLDOUT unchanged, no gap added; the far-fix
scenarios lose their needle (distance error +149 % -> +0.3 % on foot), the sparse stops their cloud
(168 / 116 m drawn while still -> 2 / 3 m), the 1 s dropouts their raw fixes (distance +17.3 ->
+1.6 %). Backup replay: needles 29 -> 17 (none over 100 m, longest 98 m), drawn length at standstill
118.7 -> 55.4 km, raw-copied fixes 5.3 -> 0.9 %.

Consequences: drawing and stored figures follow the same geometry, so a crop, split or merge of an old
trip now measures its stops still (less distance and moving time) and no longer counts a needle;
existing stored totals are untouched until such an operation (`MetricsHealer` unchanged). New
recordings in ultra-precision measure across short delivery holes with the merged runs. Not fixed:
dense Doppler-still wander (39.7 km on the backup) and 50-100 m single fixes at a standstill between
long holes (`TODO.md` §8).

## Addendum (2026-10-12): long joins are dashed

Owner decision, after the needle fix above: the continuous line keeps joining every break, but a join
across a gap whose ends are more than 60 s or 300 m apart is drawn dashed (`map/TrackGeometry.kt`
`DashedJoins.MIN_GAP_MILLIS`, `MIN_CHORD_METERS`), so a long signal loss, an auto-pause, a resume or a
merge reads as "path unknown here" without leaving empty space; a shorter join (a tunnel, a delivery
hiccup) stays solid. `tripFeaturesOf` splits a trip into solid parts (each drawn by `continuousLineOf`,
curves and short joins included) and two-point dashed joins that meet them end to end, flagged by a
`dashedJoin` feature property; every line layer (trip line live and in detail, the global map overlay,
the merge preview, the SPEED and ALTITUDE pair layers) filters the flag out and gets a dashed twin
layer on the same source that draws only those features (`map/DashedJoinLayers.kt`). The dashes are
geometry, not a paint property: `DashedJoins.dashesOf` cuts each dashed join into a `MultiLineString`
of dashes every 40 m (at most 60), drawn by the twin with butt caps. A constant `line-dasharray` on the
twin (the first version) drew nothing at all on MapLibre Native 13.4.1 on the emulator, leaving empty
space (`AGENTS/errors/map/2026-10-12-dashed-join-not-drawn.md`); dashes fixed on the ground also mean
they lengthen with the zoom. The geometry is JVM-tested (`DashedJoinsTest`); the layers are checked on
the emulator. The direction chevrons and flow filter the dashed joins out too: the path is unknown
there, so no direction is claimed along it.

## Addendum (2026-10-12): TODO §8 pass on the drawn trace

Eight open trace defects, each judged as its own bench iteration (`DOCS/research/tracking-precision-2/
improvement-loop.md`, "TODO §8 pass"), after one metric revision: the bench's zigzag index is the mean
absolute window excess, so a chord cutting a bend no longer scores better than a curve following it
(`bench.md`, metric revision; re-baselined on 0.23.0, weights unchanged).

1. **The raw view draws straight lines** (owner decision). With "Smoothed tracks" off the map draws the
   stored fixes and nothing else: `TrackPresenter.straight` drops the stored Doppler bearing from every
   drawn point (`present`, `presentByTrip`, and `LiveTrackPresenter` for the raw view and for the fixes
   appended between two re-smoothings), so `map/TrackCurves` never curves a pair there. Only a smoothed
   heading curves the line, which is also the only one a broken bearing stream cannot reach
   (`BearingConsistency`). The global map's raw view reads `presenter.mslCorrected` directly in
   `GlobalMapViewModel.snapshotFrom` and goes through `TrackPresenter.straight` there.
2. **The SPEED and ALTITUDE colourings curve like the plain line.** Each coloured pair carries the
   vertices `TrackCurves.between` inserts for it (`via` on the pair, one multi-vertex `LineString` per
   pair in `GradientTrackRenderer`, same colour along it), so a coloured trip no longer cuts the bends
   the plain line rounds. Feature count unchanged (still one per pair, under `PAIR_THRESHOLD`); dashed
   joins stay straight. Display only, not measured by the bench (it reads the plain line).
3. **A curve may cross a short segment break** (`TrackCurves.MAX_BREAK_MILLIS`, 15 s, the smoother's
   own run horizon). Since the needle fix a `segment` change within 15 s no longer cuts a smoothing
   run, so both headings of such a pair come from one continuous estimate; a longer break stays a
   straight (or dashed) join. Bench: the 1 s car with 4-10 s dropouts, corner 22.3 -> 9.6 m; decision
   0.9960, HOLDOUT 1.0000.
4. **Distance follows the drawn curve** (`stats/smoothing/HeadingCurves`, the curve geometry and its
   guards moved out of `map/TrackCurves`, which now draws from it). `SmoothedTotals.pairDistanceMeters`
   stretches a pair's plausible chord by the length ratio of the curve the map draws between the two
   smoothed points (smoothed headings, same guards), live (`LiveSmoothedTotals`, the last frozen
   heading kept) and stored alike. Bench: the sound urban drive at 7 s -5.1 % -> -2.0 %, real drives at
   7 s 0.134 -> 0.085 % mean error (held out 0.16 -> 0.09 %), walking unchanged (no curve under
   2.5 m/s); decision 0.9867, HOLDOUT 0.9937. Moving time unchanged. Stored trips keep their distance
   until an operation recomputes it.
5. **A live tail inherits the trip's bearing verdict** (`stats/smoothing/BearingTally`). The live
   drawing (`LiveTrackPresenter`) and the live totals (`LiveSmoothedTotals`) keep the
   `BearingConsistency` counts of the history before each tail's window, counted once with 30 s of
   chord context, and `smoothTail` judges the stream on those plus the window's own, as the stored
   figure's full smoothing judges the whole trip. Bench: live vs stored distance at worst 0.70 ->
   0.13 % (TUNING walk 1 s; the Samsung A52 at Hervanta 0.70 -> 0.05 %), held out 0.36 -> 0.09 %;
   score unchanged (0.9867 / 0.9937), runtime per fix within noise. The live totals keep 45 s more
   history for it (at most 175 points at 1 Hz).
6. **A stop the Doppler reports is held** (`RunInputs.dopplerStill`). Where every Doppler reading within
   3 fixes either side reads under 0.5 m/s, the zero-velocity update is held to 0.2 m/s (as at a
   stationary bridge; old trips store no speed accuracy) and the stillness process noise applies from
   the first pass: the first-pass test cannot see a stop whose fixes wander 20-60 m at an optimistic
   3-8 m accuracy, since they read as motion. A window, not a reading: a walk's Doppler dips under
   0.5 m/s now and then, and holding every still reading raised the TUNING 1 Hz walking heading jitter by
   11 % (hard constraint); a tighter 0.02 m/s^2 stillness noise there raised the held-out walking
   jitter by 26 % (a phone stopped 40-60 s, tiny hooks at the stop's ends) and was dropped. Bench,
   new stop-pattern scenarios (`bench.md`): dense indoor stop drawn while still 814 -> 340 m (old trip),
   282 -> 88 m (current recorder); SYNTHETIC walk 7 s cell 0.903, TUNING walk heading jitter 7.08 ->
   6.47 deg at 1 s, distance error 0.33 -> 0.25 % at 7 s; decision 0.9858, HOLDOUT 0.9895.
7. **A lone far fix at a standstill** (`IsolatedFixes`). When every fix of a short run reports a still
   Doppler and neither neighbour a moving one, the isolated-fix joins need only exceed max(50 m, 3x
   accuracy) instead of max(100 m, 5x), and a run of three fixes qualifies too; moving, the 100 m rule
   stays, so a real short excursion during an outage is not hidden. Bench (stop-pattern scenarios): the
   lone 69-94 m fixes lose their needles (3 -> 0, distance error +47.8 -> +0.5 %); decision 0.9830,
   HOLDOUT 0.9895 (real traces unchanged).

Owner backup, 0.23.0 -> this pass (private replay of the stored trips through the display path,
aggregates only): needles 17 -> 10 (the 10 left: 5 at driving speed, possibly real; 4 next to a fix
reporting motion or no speed; 1 three-fix run with a fix without speed), drawn length over pairs whose
Doppler reads still at both ends 55.4 -> 34.5 km, of which dense (15 s or less) 39.7 -> 18.8 km.

## Addendum (2026-10-14): indoor stillness and moving totals from a real FLP trip

A real 9 h trip recorded with the fused provider (indoor stops of 55 min and 5 h, fixes wandering with a
constant 3 m accuracy, Doppler near 0.07 m/s) showed three defects, fixed on the bench protocol
(`DOCS/research/tracking-precision-2/improvement-loop.md`, "Indoor stillness"):

1. **Long stillness** (`RunInputs.longStill`): 60 s of Doppler-still readings with raw drift under 30 m
   per 60 s gets a pure zero-velocity update and a process noise of 1e-5 m/s^2, so the stop is one point.
2. **Resting pairs** (`SmoothedTotals.restingPairs`): dense pairs with a still Doppler inside a run of 15 s
   or more contribute neither distance nor moving time. The run length, not the Doppler alone, is the
   discriminator: exact-zero Doppler also occurs while still (458 of 741 zeros in the field trip) and a
   walker's dips last at most 11 s. A step between two points of one long stillness
   (`SmoothedTrack.longStillStep`) is resting too, whatever its interval: each live tail window collapses
   a stop to its own mean, and without it the shift between two windows counted on the stop's sparse
   pairs (live distance +5.3 % above the stored one during the 55 min FLP stop, now under +0.2 %). Live
   and final totals share the definition.
3. **Segment gap floor**: `max(3 x interval, 15 s)` (`TrackPointProcessor.segmentGapMillis`), so 1 Hz
   indoor drops of 7 s no longer shred the GPX.

Rejected: distance only on moving pairs (broke slow real walks), the slow-walk moving time (again), and
extra manoeuvre noise at walking reversals. Field trip (aggregates): still drawn 1,152 -> 194 m, distance
28.53 -> 27.48 km, moving time 46.9 -> 44.6 min, recorder segments 13 -> 5.

## Addendum (2026-10-15): a 3 s trip with auto-pause on a fused provider

The owner's second preprod trip (0.25.1, 9.5 h, a fix every 3 s, auto-pause on; private analysis,
aggregates only) showed what the 1 s trip without auto-pause could not. Same bench protocol
(`DOCS/research/tracking-precision-2/improvement-loop.md`, "3 s cadence with auto-pause"), after an
interval and scenario addition: every real trace also at 3 s, and FLP-like 3 s scenarios with auto-pause
on, one an indoor stop with a provider glitch (`bench.md`; the composite over the frozen 1 s and 7 s cells
stays printed, so earlier runs remain comparable).

1. **A paused detector resumes only on movement confirmed over 8 s** (`AutoPauseDetector`,
   `RESUME_CONFIRM_MILLIS`). Indoors the provider read 2-3 fixes at 2-4 m/s while the positions jumped
   15-45 m, then exact zeros: the reactive rules (two fixes over 1 m/s, one fix past twice the radius)
   resumed three times during a long indoor stay and stored the indoor wander (127 fixes, 116 m of scribble, a segment break
   each). Once paused, a resume needs at least 3 fixes over 1 m/s, or fixes past the radius that no still
   Doppler vetoes (the fix's own reading, not only the median) with 2 past twice it, either streak lasting
   8 s: a duration, the same at every interval. Before a pause the reactive rules stay, since they only
   postpone it. The departure (ADR addendum of 2026-10-12) starts at the last held fix within the radius
   at or before the first fix of the confirming streak (`departureStartMillis`): with the confirmation
   taking longer, a walker leaving round a bend could be back inside the radius meanwhile, and the bench's
   walks lost their start (TUNING walk 1 s corner mean +6 %, rejected first version). Bench: glitch stop
   drawn while still 62.9 -> 2.2 m, distance +7.1 -> +1.7 %; decision 0.9951 (1 s and 7 s cells 0.9997),
   HOLDOUT 1.0003 (one frozen-position A52 case, flagged in the log); field trip replay 8 -> 3 segments,
   real departures kept 11.6 and 12.6 m from the stop. Rejected: releasing from the last still held fix
   when none lies within the radius (real walkers read under 0.5 m/s as they set off).
2. **A stop-edge pair counts half its time** (`SmoothedTotals.pairMovingMillis`, `STOP_EDGE_MOVING_MPS`,
   live and stored alike): a moving pair whose smoothed speed is under 0.3 m/s at one end and 2 m/s or
   more at the other holds the start (or the stop) somewhere inside, half way on average; counting all of
   it added half an interval per stop edge. Bench moving-time error, real drives at 7 s +1.27 -> +0.13 %
   (held out +0.92 -> -0.06 %), at 3 s +0.75 -> +0.40 %, FLP-like drives at 3 s +2.44 -> +0.40 %; walks
   unchanged (the 2 m/s bound keeps a walker's start whole: without it the FLP-like walk lost moving time).
   The pair-duration bound of resting pairs (2 s, so no resting pair at 3 or 7 s) was kept: a
   cadence-independent run (15 s and 3 still readings at any interval) cost the real walks at 7 s their
   distance (+44 % error, hard constraint), and applied to moving time alone it did not help the FLP-like
   3 s cells (walk -4.7 -> -5.1 to -7.0 %, drive unchanged); `TODO.md` §8.
3. **The speed accuracy stays as reported.** The fused provider reports two kinds (a continuous
   0.1-0.4 m/s and a 0.1-rounded 0.4-4.1 m/s that overstates the Doppler's measured scatter of 0.41 m/s
   about 3.7 times); capping the rounded kind at the 1.0 m/s fallback left every TUNING cell identical,
   worsened the held-out walks a little (HOLDOUT 1.0002) and moved the field trip both ways: rejected.
4. **Reversal hooks stay** (`TODO.md` §8): a velocity reset (velocity variance alone on one step) at a
   Doppler dip between opposite bearings, or at a start from rest, gave no clean bench win (FLP-like walk
   at 3 s heading jitter +5 to +150 %, FLP-like drive at 3 s 1.054, real walks 1.001-1.002) and did not
   shrink the synthetic hooks: their overshoot is not carried momentum.

Not changed: the request, priority and sensors (battery unchanged), the composite score.

## Addendum (2026-10-20): paused resumes, the Doppler accuracy and a restarted service

The owner's third preprod trip (0.25.2, 3 s, auto-pause on; private analysis, aggregates only) still resumed
four times during a long indoor stay: bursts of 4-5 fixes at 1.0-2.4 m/s over 9-15 s, longer than the 8 s confirmation of
2026-10-15, each reporting a speed accuracy of 2.7-7.6 m/s, at or above the speed. Same bench protocol
(`improvement-loop.md`, "Paused resumes and the speed accuracy"), after a scenario addition (`bench.md`,
2026-10-20: an indoor stop with four such bursts, and two guards).

1. **While paused, a Doppler reading within its own accuracy is no evidence of movement**
   (`AutoPauseDetector`, the speed accuracy now passed by `FixPipeline`; nothing changes when it is null).
   Such an *uncertain* reading does not count toward the Doppler streak and does not break it; within twice
   the radius it vetoes the drift streak like a still reading; past twice the radius it still counts, the
   drift streak then lasting `UNCERTAIN_RESUME_CONFIRM_MILLIS` (16 s), so a walker leaving a building under a
   large rounded speed accuracy still resumes, while a burst whose positions jump 15-35 m and come back
   cannot. A Doppler departure starts at the first fix of the run of readings over 1 m/s, uncertain ones
   included, so a car pulling away under a rounded accuracy keeps its first metres. Before a pause nothing
   changes (the reactive re-anchor only postpones a pause). Bench: burst stop 5 -> 2 segments, drawn while
   still 131 -> 3.7 m, distance +13.1 -> -1.3 %; every real cell identical (TUNING and HOLDOUT 1.0000),
   decision 0.9958; field trip 8 -> 4 segments, distance +2.3 -> -0.4 % against the Doppler, moving time
   back within its references. Rejected first version: an uncertain reading vetoing the drift everywhere and
   breaking the Doppler streak, which held a walker under a lasting large accuracy paused, and cut the start
   of a slow pull-away.

2. **A restarted recording service starts paused at a stop** (`FixPipeline.resumeAfterRestart`, called by
   `RecordingService.beginRecording` except on a user's resume). A fresh detector after a sticky restart
   stored two minutes of jitter before pausing, and the purge left a phantom segment of a few points with a
   dashed join on each side (field trip 2026-10-19: a 4-fix segment 38 min after the previous one, its first
   fix without speed). When the first fix comes `RESTART_PAUSED_GAP_MILLIS` (120 s, the pause delay) or more
   after the trip's last stored point, the detector starts paused, anchored at that point; a departure then
   resumes and is stored from the stop as after any pause. Not bench-scored (the bench replays one
   uninterrupted service); unit tests in `FixPipelineTest`. The race of such a restart with the orphan
   recovery stays open (`TODO.md` §3).

3. **Departure offsets on foot stay** (`TODO.md` §8): a floor on the speed accuracy at walking speeds, everywhere
   or within a run's first 30 s, and a weaker poor first fix were rejected on the bench (TUNING walk 1 s heading
   jitter +13.9 %; no clean win; no effect), after a scenario addition (`bench.md`, departure after a poor first
   fix).

Not changed: the request, priority and sensors, the composite score, the pre-pause rules.

## Addendum (2026-10-21): an indoor start and a placeholder bearing

The owner's fourth preprod trip (0.25.5, 3 s, auto-pause on; private analysis, aggregates only) started indoors and drew
hooks at walking arrivals and departures. Same bench protocol (`improvement-loop.md`, "An indoor start and a placeholder
bearing"), after a scenario addition (`bench.md`, 2026-10-21: an indoor start, a placeholder 90.0 bearing at a walking
stop, two eastward-drive guards).

1. **A segment that never left its first point is purged back to it** (`StationaryPurgeAnchor`). The purge keeps
   everything up to the last point the smoothed line shows moving; indoors the fused provider reads exactly 0 m/s under a
   0.1-rounded speed accuracy of about 2.4 m/s, the zero-velocity update is weak, the line follows 15-20 m jumps, and a
   recording started during a long indoor stay kept 23 fixes of jitter (27.5 m, 41 s of moving time). When the detector's anchor is the
   current segment's first point, every later point lies within twice the drift radius of it and no Doppler reading is
   over 1 m/s and over its own speed accuracy, the purge goes back to the anchor. Only at a segment's first point: at any
   anchor the same test ate 2-3 m of real approach at real arrivals (analysis variant C2). Bench: indoor start drawn while
   still 29.3 -> 4.0 m, distance +7.1 -> +1.2 %; one real drive starting at rest loses its start jitter (drawn while still
   8.0 -> 2.2 m at 3 s); decision 0.9987, HOLDOUT 1.0000. Field trips: 10-21 distance +2.1 -> +1.8 % against the Doppler,
   moving time 12.05 -> 11.37 min (references 10.66-11.55); 10-19 loses its 3-fix indoor start; 10-13 and 10-15
   unchanged. Rejected: counting a pair of exact-zero readings under a speed accuracy of 1 m/s or more as a resting pair at
   any cadence (no bench trace holds one, 9 m on one field trip; `TODO.md` §8).

2. **The fused provider's placeholder bearing is no bearing** (`stats/smoothing/FakeBearing`, read by `RunInputs` and the
   raw copy of a short run). A bearing of exactly 90.0 whose chain of exact 90.0 bearings goes back to a fix without speed
   or to the first fix of a segment after another is used as no bearing: the fix is a speed-only reading. On the field trip
   16 of 224 bearings read exactly 90.0 (26 deg median off the chord heading, 1 deg for the others); too few to break the
   stream verdict ([BearingConsistency], 0 rejected of 88), they steered 7-11 m hooks at walking stop edges. A 90.0 reached
   from another bearing is kept (an integer-rounded real eastward heading); no chord test overrides the signature, the
   chords at a walking stop edge being too short for their accuracy; the list's first point is not a segment opener (a
   live tail's buffer does not start the trip). Read time only: the stored bearing and the GPX keep the value received.
   Bench (scenario calibrated on the owner's arrival speeds and accuracies first, its first version drawing no hook):
   placeholder walk cross max 6.9 -> 3.2 m, heading jitter 10.3 -> 2.3 deg; the eastward-drive guard whose genuine
   heading reads exactly 90.0 after a fix without speed is unchanged to 0.001 deg; every real cell identical; decision
   0.9986, HOLDOUT 1.0000. Field trips: 10-21 hooks 10.8 / 7.0 / 3.2 -> 6.8 / 5.2 / 1.6 m (arrival, departure, car park),
   distance -3 m; the other three trips draw identically.

Not changed: the request, priority and sensors, the composite score, the stored data.

## Addendum (2026-10-21): a day trip's moving time, dense drift and a pull-away

The owner's fifth preprod trip (0.25.7 = 0.25.8's recording logic; 10.6 h at 3 s, 7 s and ultra 1 Hz with 2-3 Hz fused
extras, auto-pause off from midday; private analysis, aggregates only) failed the agreed stop criterion: moving time 77.11
min against the Doppler references 67.36-71.79, and drawn defects over 10 m. Same bench protocol (`improvement-loop.md`,
"Moving time, dense drift and a pull-away"), after a scenario addition (`bench.md`, 2026-10-21, day trip).

1. **Fixes without speed no longer break a stop, and pairs touching them are judged.** The fused provider slips fixes
   without speed into a stop (1 Hz extras at 13 m, network fixes at 17-52 m indoors). They cut the Doppler stillness
   around them, so a 3-minute indoor stop drew a 24 m scribble, and every pair touching one counted its whole time as
   moving (3.6 min on the trip). Now `RunInputs.dopplerStill` judges readings only (a reading and the 3 readings either
   side under 0.5 m/s) and a fix without speed is still when the nearest reading on each side is; the dense resting run
   passes over it; and a pair touching one is judged on the smoothed geometry whenever the trip carries a Doppler speed
   (`SmoothedTotals.carriesDoppler`; the live totals once one stored point did), the gap rule staying for a trip without
   any (imported GPX). Bench (3 s indoor stop with network fixes): moving time +12.9 -> -0.8 %, distance +4.7 -> -0.2 %,
   cross max 10.6 -> 5.1 m; decision 0.9982, HOLDOUT 1.0000, every other case identical.
2. **A short stop the positions confirm counts no moving time** (`ShortStops`). A run of still readings bounded by
   moving ones within 45 s is a stop when the raw fixes on either side lie closer than half what their Doppler speeds
   would cover over the span; otherwise it is a Doppler dip the positions crossed (the provider holds its position under
   exact zeros while the receiver goes on, then catches up in one step: 10 m/s steps after 10-20 s dips on the 2026-10-13
   walks), and keeps its time. Cadence-independent, the test the 2026-10-15 attempts lacked: the positions, not the run's
   length. Moving time only: applied to distance too, the held-out walks lost a little (HOLDOUT 1.0023, rejected). The 45 s
   bound keeps the run inside the live freeze horizon, so the live and the stored figures agree. Bench: real drives'
   moving-time error 0.1-0.3 points closer at 1 and 3 s (one at 7 s 0.3 further), stop-and-go drive +2.3 -> +0.2 %; the
   stop-and-go walk -2.3 -> -3.6 % (its stops are truth stops; the model's dips already under-read it); composite
   unchanged.

3. **Sub-second Doppler vectors are correlated too** (`RunInputs.velocityInflation`). At 2-3 Hz the fused extras repeat
   the same filter's bearing error (15-30 deg off the path for 40 s on the trip): the positions were inflated for their
   correlation, the Doppler not, so the line followed the bearing and the robust reweighting then down-weighted the fixes
   it had left (weights 0.2-0.3), up to 18.2 m beside 3-4 m fixes. The Doppler variances now take `c - (E - 1) E / c`
   (c = the positions' factor, E = 3 s): 1 at 1 Hz, close to c under a second. Inflating by c everywhere (candidate A of
   the analysis) or the cross-track part alone loosened the real 1 Hz walks (TUNING heading jitter +19 %, +22 %: hard
   constraint); the 1 Hz-relative factor (A1, `max(1, c / E)`) only restores the 1 Hz balance, under which a 15 deg
   bias still drifts (bench 7.5 m, trip 16.9 m). Bench: 2-3 Hz walk cross p95 8.60 -> 3.10 m, max 12.94 -> 5.14 m;
   decision 0.9997, HOLDOUT 1.0000, every real case identical. Trip: 18.2 -> 12.9 m; what remains is the bearing bias
   itself, which the robust reweighting turns against the fixes once the line has left them.

Rejected as well: dropping the still readings the fixes contradict at a departure (the bus boarding): bench-neutral, and on
the trip the line still ran 12-13 m beside the fixes once the Doppler read 1.2-2.4 m/s, the walking-regime balance of item
3 at 1 Hz (`TODO.md` §8). Rejected: uncertain zeros (exact zeros under a speed accuracy of 1 m/s or more) as still pairs of the resting run at any
interval, now measured: the 3 s indoor stop's walk out rests (distance -0.2 -> -2.4 %), and the day trip reads such zeros
inside real walking. Field trips (moving time against the references): day 77.11 -> 72.73 min (67.36-71.79; 72.80 counting
the dips the positions crossed), 10-13 44.60 -> 42.78 (40.66-41.94; 42.57), 10-15 35.62 -> 34.72 (32.24-36.27), 10-19 35.43
-> 35.26 (35.46-38.49), 10-21 night 11.37 unchanged (10.66-11.55); distances within 0.2 points of before.

## Addendum (2026-10-21): a walk the positions show overrides a still Doppler

The revised stop criterion failed the 10-13 trip and the 10-21 day trip at one place, an indoor venue: indoors the fused fixes
walked 15-30 m at 0.6-1.1 m/s while the Doppler read 0.06-0.15 m/s, and the Doppler-still hold and the long stillness cut the
walk and parked the stop 15-20 m off the stop point (field ground truth: the phone is carried in and left at one spot). The
Doppler was the only witness of stillness the smoother trusted; the positions now get a veto when their evidence is
unambiguous (`PositionWalks`): over 20 s and 5 fixes of still readings (fewer than half exactly 0), a net 0.5-2.5 m/s, a chord
at least 0.7 of the path and twice the ends' combined accuracy, no step over 0.4 of the chord or the walking ceiling. Those
fixes are never Doppler-still nor long-still, their readings are dropped (walking regime kept), their pairs never rest.

An exact 0 is not overridden: the provider reports it when it asserts a standstill, and the 10-13 indoor evening read 0 at
every fix while its positions swept 25-90 m at up to 4.5 m/s. Thresholds from the five trips (`improvement-loop.md`, "A
walk under a still Doppler"): the indoor walk-ins read 0.60-1.11 m/s over 20 s, the still windows elsewhere 0.21 m/s at p95 and
0.44 at p99. Bench: decision 0.9924, HOLDOUT 1.0000, every real case identical; the synthetic indoor walk-in at 1 s distance
-19.5 -> +2.9 %, corner mean 8.7 -> 4.4 m. Field trips: both pass the fifth item, every drawn point outside the indoor visits and
one short visit unchanged; moving time +1.5 / +1.6 min where the walks now count (the Doppler reference cannot see them).
Accepted cost: a carry of 11-14 m in a stop (four on the trips) is drawn and counted, and a long indoor stop still collapses
to the mean of its drift, which can lie 15-20 m from where the fixes sit at a given moment.

## Addendum (2026-11-01): long stationary nights, departures and arrivals

The owner's ninth preprod trip (0.25.10, 9 days, 3 s then ultra 1 Hz, auto-pause on; private analysis, aggregates only)
resumed 44 times during a long indoor stay over two nights during a long stationary period (field ground truth): 44 segments, 10.5 km and 130 minutes of
moving time stored there. Same bench protocol (`improvement-loop.md`, "Long stationary nights, departures and arrivals"), after a
scenario addition (`bench.md`, 2026-11-01).

1. **A paused departure must be sustained, and its positions must confirm it** (`AutoPauseDetector`, `RecentFixes`).
   The requested test, a speed-and-bearing integral agreeing with the position displacement over the confirmation, does
   not separate the nights: the fused provider integrates its own velocity into its positions, so a phantom burst agrees
   with itself (44 of 44 night resumes still confirmed at a relative error of 0.5 over 20 s; at their own confirmation,
   real departures read 0.11-0.97 and night bursts 0.08-1.41). What separates them is duration and noise: night bursts last
   2-30 s and move fixes of 15-50 m accuracy by 30-90 m. The paused confirmation now lasts 30 s (8 s since 2026-10-15),
   both streaks tolerating an exact-zero walking dip of up to 12 s (none among 14 212 night fixes, frequent in a walk);
   a Doppler resume also needs the fixes since its run began to have moved past max(15 m, twice their median accuracy) at
   a median accuracy of 20 m or better (real Doppler departures: 10.1 m at most on six trips); and before a pause a
   Doppler re-anchor needs the same displacement over the last 20 s (1-5 s bursts every minute or two kept the 1 Hz
   detector from ever pausing). `FixPipeline` keeps 600 held fixes (10 min at 1 Hz), never releases a departure across a
   hole (a night's last paused fix would be stored alone hours later), and never counts a held fix without speed as at the stop (a network fix 91 m off lay within its own widened radius, 80 m into a drive). Live display: a departure shows up to 30 s later;
   the trace and totals are unchanged since the held fixes are stored.
   Bench: decision 0.9951 (TUNING 1.0000; 1 s and 7 s cells 0.9976), HOLDOUT 0.9998, every real cell within 0.6 %; 3 s night
   7 -> 2 segments, distance +134.5 -> +0.6 %; 1 Hz night pauses (distance +12.7 -> -2.9 %); garbage bursts 5 -> 2 segments,
   +143.6 -> -0.7 %. Field trips: both nights 44 segments, 10.5 km, 130 min -> nothing; the five older trips unchanged except
   10-21 day (a walker's departure starts 15 s and 14 m later); 9-day trip 91 -> 36 segments, moving time against the reference
   -4.2 -> -1.8 %, distance +0.6 -> +1.6 %. Cost: a move between two pauses that ends within 30 s and 30 m (six short walks of
   11-34 m on the 9-day trip) is no longer stored, and the walk before a drive is cut when its Doppler dips under 1 m/s without
   reaching exact 0 (`TODO.md` §8). Rejected: the speed-and-bearing integral test (see above); extending the departure back over
   moving fixes within the radius (TUNING walk 1 s heading jitter +16 %, hard constraint).

2. **A speed the positions deny is no movement** (`stats/smoothing/CoastingSpeed`, the mirror of `PositionWalks`). At one point
   the phone coasted 20 minutes at 1.33 -> 1.02 m/s under a 0.03-0.06 m/s speed accuracy while its fixes stayed within 24 m
   at a 31-45 m accuracy. Over 2 minutes or more of confident readings (at least 0.5 m/s, over their own accuracy), fixes
   within max(10 m, 1.5x their median accuracy) of their mean while the speed integrates 5 times that extent: the readings
   become zero-velocity updates (`RunInputs.coasting`, hence Doppler-still) and the pairs rest. On the six field trips it marks
   155 fixes, all in that coast; laps of a 30 m circle at 3-4 m sweep past the extent and keep their distance. Bench: decision
   0.9903 against step 1 (every real cell 1.0000), coasting stop +198.3 -> -1.2 %, moving time +302 -> -3.6 %; laps
   identical. Owner 9-day trip as stored: -1.11 km, -18.7 min (the coast); the recorder replay no longer reaches it after 1.

3. **A drive away under a frozen still Doppler is a walk the positions show, beyond walking speed** (`PositionWalks`, fast
   steps). On 2026-10-23 the first 99 m of a drive read 0.05-0.1 m/s under a 0.1 m/s speed accuracy while 3.7-4.5 m fixes
   stepped 14-27 m every 3 s; the zero-velocity update held the line at the car park and cut 79 m. Three or more consecutive
   steps, each over 3x the accuracy of its two fixes at 5 m or better, under still readings, each farther from the run's first
   fix: those readings are dropped like a position walk's, and the regime follows the fixes' own speed (`ProcessNoise`). On
   the six field trips only that run qualifies. Bench: decision 0.9942 against step 2 (every real cell 1.0000), the frozen
   drive-away distance -5.5 -> -0.6 %, moving time -12.8 -> -1.7 %, zigzag 10.8 -> 1.2 %; guards identical.

4. **A jump the receiver's own speed cannot make, out and back, is no fix** (`stats/smoothing/KinematicJumps`). At a signal
   loss the parked car's fixes went 59 m, then 110 and 177 m (after 7 s holes) away and back under readings of 11-16 m/s that
   matched them, so neither the reweighting nor `IsolatedFixes` caught them. A step over max(30 m, 3x accuracy) implying more
   than 3x both readings, followed within 5 fixes and 30 s by a fix back within half the jump: the excursion's fixes start at
   the smallest weight, and its readings (and the first fix back's) are dropped when they also read over 3x the speed before
   the jump. On the six field trips that gate fires once (seg 86). Bench: decision 0.9925 against step 3 (TUNING and HOLDOUT
   1.0000), signal-loss arrival distance +14.6 -> +0.6 %, still drawn 200 -> 9 m; the harsh 1 Hz car cell 1.022 (its
   multipath excursions now weigh less; distance error 0.12 -> 0.15 %). Rejected without a bench run: a reading within twice
   its accuracy as uncertain for resumes (item 4 of the analysis): after step 1 it changes no night (the garbage resume of
   10-27 is already gone) and delays the 10-15 walk departure by 75 s (its readings 1.3 m/s under 1.1).

5. **A short hole at a stop is no segment break** (`TrackPointProcessor.isStillHole`). A 15.2 s hole at a car park, just over
   the 15 s floor, opened a segment of five still network fixes (a phantom with a dashed join on each side). A gap of up to 60 s
   whose stored fix before and fix after both read a standstill (under 0.5 m/s, or within their own speed accuracy) and lie
   within the larger of their accuracies of each other continues the segment; never on the fix that resumes an auto-pause
   (`resumingFromPause`; forcing a break there instead split a held-out walk, HOLDOUT 1.0008, rejected). Bench: decision
   0.9999 against step 4, the car-park arrival 3 -> 2 segments; every real case identical.

Not changed: the request, priority and sensors, the composite score.

## Addendum (2026-11-01): final wave, departures released from where they began

Last pass before production (`improvement-loop.md`, "Final wave"; owner matrix `final-wave` against `develop-0.25.11` and
`develop-0.25.10`, bench `20261101T132514Z-final-wave` against `20261101T121235Z-base-0.25.11`).

1. **The 30 s confirmation gates the decision, not the trace** (`recording/DepartureStart`). Once a paused departure is
   confirmed, the release moves back to the stop's last still reading when the positions confirm the movement (chord at
   least half the Doppler integral and over twice the median accuracy: a frozen or jittering position under a moving
   Doppler draws none, which is what broke the earlier "every moving fix within the radius" variant), then over an earlier
   move separated from it by a wait shorter than the pause delay (three certain moving readings in a row, half its fixes
   moving, reach max(15 m, 2x median accuracy) at a median accuracy of 20 m or better). A move alone, under 30 s, still
   never resumes: at 1 Hz the night bursts read 5-12 m of accuracy and 10-38 m chords in 6-14 s; only their speed accuracy
   (0.38-0.95 m/s against 0.21-0.30 for the real short walks, one phone) separates them, too thin a margin. Owner matrix:
   six departure checks FAIL -> PASS (10-28 credited 0.42 -> 0.97, 10-28 at 3 levels, 10-13 at 3 s),
   no regression. Bench: decision 1.0006 (TUNING 0.9993), hard constraints OK; HOLDOUT 1.0004, accepted against the
   protocol's letter because the two held-out cases that moved now draw their departure from its true start (largest
   truth gap 11.8 -> 0.2 m on a 1 Hz drive, 14.0 -> 2.6 m on a 7 s walk; a synthetic walk's release now starts at the
   truth's own start, 640 s instead of 652 s), the composite scoring the start hook that comes with it.
2. **A walk the positions show re-anchors the auto-pause detector before a pause** (`RecentFixes.walksNow`, the
   `PositionWalks` test over the last 20 s). Walking into the venue under a 0.06-0.15 m/s Doppler, every drift path was
   vetoed, the detector paused 2 minutes after the walk began and purged the walk to the stop point. Owner matrix: the 10-13
   walk to the stop point stored at 3 s and ultra with auto-pause (0 -> 12 and 49 fixes); bench identical. At 7 s and 12 s the
   walk is 3-5 zigzagging fixes (chord / path 0.33-0.6): no position test sees it, a limit.
3. **Criterion** (`scripts/eval/owner_trip.py`): a gap inside a ground-truth still or unjudged window is exempt (the
   9-day trip's reference cell passes items 1-4); an out-and-back whose legs the receiver's readings cover (1.25x the
   faster speed over the interval plus the larger accuracy) is a turn, not a needle (rendered: the 60-149 m "needles" at
   7 s and 12 s were motorway loops whose tip the cadence samples once).

Rejected: moving time judged on the readings at 7 s and 12 s (a pair whose readings both read still and whose raw chord is
under 0.3 m/s counts nothing, a stop edge by readings counts half): 10-13 at 7 s / 12 s +3.0-4.4 -> -1.3 to +0.5 %, but
10-15, 10-21 day and 10-22 lost 2-4 points (-2.8 -> -6.7 % at 7 s), the cells' own Doppler references counting a stop edge
whole. Six fixes at least in a paused confirming streak: 12 s night 1 empty and the 10-21 departure credited, but two
real walk departures at 12 s lost (10-15, 10-27).

Not changed: the request, priority and sensors, the composite score, the 30 s confirmation.

## Addendum (2026-11-08): switching auto-pause during a recording

The owner's 0.26.0 preprod field logs (random settings mode, ADR 0007) switch auto-pause on and off every 20-60 minutes,
which no GPX export could show. Two defects of `FixPipeline` followed, both fixed in its `autoPauseEnabled` setter
(record `AGENTS/errors/recording/2026-11-08-autopause-switch-releases-held-fixes.md`):

1. **Off while paused records from now** (owner decision, final). It used to read as a departure: the whole held buffer
   (up to 600 fixes, 10-70 minutes of stillness) was released, phantom segments during a long indoor stay. The switch now drops the held
   fixes (their logged fate stays `held`), the next fix resumes with nothing released and opens the new segment.
2. **Every switch restarts the detector** (`AutoPauseDetector.reset`). Off, the detector is not fed; switched back on, it
   judged the next fix against an anchor hours old and paused at once (22 of 23 pauses on trip 14, one mid-walk), with
   that anchor as the purge's input. Detection now restarts from the next fix: a fresh anchor, pause delay and purge
   anchor, as at the start of a recording, so nothing before the switch is purged.

Field-log replay against the 0.26.0 app: trip 14 5.180 -> 3.391 km and 92.4 -> 60.2 min (stationary but for a 100 m walk),
trip 15 3.197 -> 3.110 km and 48.7 -> 46.5 min, trip 16 (no switch while paused) identical; switch-off releases 9 831 /
4 888 / 0 fixes -> 0, instant pauses after a switch-on 22 / 11 / 0 -> 0. Every divergence lies at a switch-off resume or
within 167 s after a switch-on. Costs, accepted: the 2 minutes after a switch-on are stored like a recording's first 2
minutes (a 12 s night jump of 160 m on trip 15 is kept, as it would be at a trip start); a departure not yet confirmed when
auto-pause is switched off loses its held start (at most the 30 s confirmation); a walk the detector reads as stillness
(trip 14, a walk back at about 0.25 m/s under a 0.4 m/s Doppler) still pauses 2 minutes after the switch.
Not changed: the detector's rules, the purge, `DepartureStart`, the restart seed (`resumeAfterRestart`: a switch after a
restart behaves as above; a switch before the first fix only decides whether the seed applies).

## Addendum (2026-11-09): a still phone at any cadence, and night jumps

Owner-confirmed on the 0.26.0 field logs (trips 14-16, random settings mode; private analysis, aggregates only): with
auto-pause off a phone lying still counted distance and moving time and drew 10-60 m loops (periods matrix, during a long indoor stay:
180 / 163 / 226 m and 3.2 / 2.9 / 3.7 min per hour at 3 / 7 / 12 s, 85 m and 1.3 min at 1 Hz), and during a stationary night the parked
position jumped 130-210 m for 15-136 s under exact-zero readings and came back (5 episodes in 80 h). Causes: the long
stillness needs every reading under 0.5 m/s and a drift under 30 m a minute, resting pairs need 1 Hz; during a long indoor stay the fused
provider reads exact zeros under a 1.8-6 m/s speed accuracy while its fixes sweep 30-200 m (GNSS bursts at 6-17 m
alternating with network fixes without speed every 20 s, each one cutting the run), or 0.2-0.3 m/s within its accuracy
while the fixes loop within 15 m. `KinematicJumps` (5 fixes, 30 s, readings matching the jump) never applied.

Decision (`stats/smoothing/StillStops`, read time only): a fix is in a **still stop** when it lies in a quiet window
(120 s or more of still readings, under 0.5 m/s or within their own accuracy, whose fixes stay within max(15 m, 2x median
accuracy) of their mean, lone fixes off excepted, one in ten at most) or an asserted stop (a run of 60 s or more of
uncertain zeros, exactly 0 under a speed accuracy of 1 m/s or more, fixes without speed passed over, half its readings
zeros, not travelling at 0.5 m/s or more), never in a position walk; a trailing (leading) part moving away from the stop's
median and followed (preceded) by a confident moving reading is cut off. Its fixes are a long stillness whatever their
Doppler window and drift, their position variance floored at the stop's median, and a gap of up to 60 s inside one stop
never cuts the run; the stops are decided on the window plus 120 s of context, which a live tail keeps. The night jumps
are fixed by the same rule (they lie inside asserted stops); no separate excursion rule was needed.

Rejected on the bench: exact zeros under a confident accuracy as asserted stops (the real walks' 1-3 minute GNSS stops:
TUNING walk distance error +13 / +37 % at 1 / 7 s, hard constraint); collapsing a stop to the median of its raw fixes
after smoothing, and its edge pairs to still neighbours as resting (walk-flp 3 s cell 1.065: the walk out of a stop
under uncertain zeros eaten); recentring a stop the smoother drew off its median (no gain over the variance floor).

Bench (`20261109T003947Z-sj-v11` against `20261108T230802Z-base-0.26.0-8481233`): decision 0.9997 (1 s and 7 s cells
0.9997), TUNING and HOLDOUT 1.0000 to four decimals, hard constraints OK; walk-flp 1 s 0.993, 3 s 0.996 (indoor stop
with a 40 m sweep cross p95 12.7 -> 4.9 m, drawn while still 40 -> 9 m; the 3 s indoor stop with uncertain zeros moving
time -0.8 -> -3.5 %, its walk out's first fixes now rest). Runtime per fix +14 % at 1 Hz (TUNING 473 -> 538 us).
Owner periods matrix, during a long indoor stay, auto-pause off (m per hour / moving min per hour): 3 s 180 -> 28 / 3.22 -> 0.50, 7 s
163 -> 28 / 2.88 -> 0.39, 12 s 226 -> 33 / 3.72 -> 0.50, 1 Hz 85 -> 29 / 1.34 -> 0.40; the short outing, the trip 15 walk
and the trip 16 drive within 10 % of before. A night window (trip 14 as recorded): drawn 136 m reaching
160 m from the stay point -> 0 m within 24 m, credited 124 m -> 0. Costs: what remains during a long indoor stay (about 30 m/h) is the stops' edges and
GNSS bursts between still runs; auto-pause on stays at 1-1.5 m/h.

Verified before merge (2026-11-09; private review, aggregates only). Every moving-time drop on the older field trips
(matrix `still-jumps` against `autopause-toggle-truth1108`, 14 of 51 cells flagged, all auto-pause off or the 0.26.0 stationary
trips) was traced pair by pair: the pairs that lost time with a confident moving reading at either end (0.5 m/s or more
and over its speed accuracy) away from the stay point total 0.20 min per cell at most; the rest carry no such reading and lie in
a long indoor stay (10-19 at 3-12 s: 2.5-3.4 min, the old recorder's false resumes, indoor readings of 1.2-2.4 m/s under a 4-5 m/s speed
accuracy that the Doppler reference counts; 10-22 nights: 4.4-13.8 min) or in stops away (indoor changing area 1.0-3.5 min,
a 4-minute indoor stop), so the flipped items (10-22 12 s -1.5 -> -4.7 %, 10-19 3 s +1.7 -> -5.7 %) are reference
artefacts. Periods matrix (`periods-still-jumps`, 161 of 902 cells flagged): 156 lie wholly outside the owner's travel
(truth: long indoor stays, nights, the trip 16 building, the trip 15 walk's 23-minute stay); over all cells the travel moving time
moves 277.97 -> 275.94 min (-0.7 %) and its distance 278.80 -> 278.71 km, against 726 min and 41.6 km removed where the
truth is still. Real cost, accepted: the walk leg that ends in a stop rests when its Doppler reads under 0.5 m/s and no
confident moving reading precedes it (the approach trim needs one): the 10-13 indoor walk-in to the stop point at 7 s / 12 s
(credited 4.4 -> 0 m of a 16 m leg, part 1 at 7 s 15.5 -> 9.4 of 31 m; those walk-in checks already failed, 3 s and 1 Hz
unchanged), 3-12 s at the start or end of a walk into a building or out of a parked car (t15 walk 3 s -0.31 min, t16
drive -0.17 to -0.40 min of 20, 7-18 m of 25.5 km). Rejected after a probe (not implemented): bridging two stops at most
5 minutes apart that the fixes return between (within max(15 m, 2x accuracy), readings under 0.5 m/s or within 1.5x their
speed accuracy, reach within max(30 m, 4x median accuracy)); it took the trip 15 indoor table loop and 13-25 % of the
stationary residual (3 / 7 / 12 s: 391 / 255 / 623 of 1 536 / 1 986 / 2 666 m) without touching travel, but a loop is known only
at its return while the live tail freezes pairs after 60 s (live would keep what stored drops, or the tail would need
5 minutes of context per fix), and its bounds were fitted on one episode.

## Addendum (2026-11-10): refused fixes, network stops and coarse fixes at 12 s

The owner's 0.27.1 preprod field log (trip 18, 23 h, random settings mode; private analysis, aggregates only) showed three
defects at a sparse cadence, all around fused fixes without a speed reading (network fixes) or past the 100 m ceiling.

1. **A fix refused at the ceiling is a delivery, not a hole** (`FixPipeline.departure`, record
   `AGENTS/errors/recording/2026-11-10-departure-cut-at-refused-fix.md`). A paused departure never releases across a hole
   (3x the interval, 36 s at 12 s); holes were measured on the held fixes only, so one refused fix between two held ones
   38 s apart cut a car's departure 800 m into the drive (`rel 1`). The refused fixes' times are now kept while paused and
   count as deliveries, and the released fixes continue one another across a gap of up to 60 s
   (`TrackPointProcessor.process(deliveredThroughout)`), so the release stays one segment. Trip 18: `rel` 1 -> 5, the
   departure window credited 1 172 -> 2 047 m and 1.64 -> 2.91 min. Not changed: a moving recorder's segment rule (a
   stored-to-stored gap past 3x the interval still breaks, refused fixes or not; the 60 s distance limit of TODO §8 stays).
2. **A side without a speed reading reads still at a stop hole** (`TrackPointProcessor.isStillHole`, record
   `.../2026-11-10-segments-shredded-at-network-stop.md`). The still-hole bridge (2026-11-01) required a still Doppler on
   both sides; network fixes have none, so with auto-pause off every 16-54 s hole at a stop broke the segment (13 breaks in
   40 minutes at the destination, 2-3 during a long indoor stay). The join within the larger accuracy and the 60 s limit are now the whole
   test on such a side; a side reading movement still breaks (the drive's breaks read 5.6-21 m/s). Trip 18: 29 -> 16
   segments, phantoms 11 -> 0; destination window 10 -> 2 segments, 543 -> 180 m, 7.42 -> 2.59 min.
3. **Coarse fixes** (`stats/smoothing/CoarseFixes`, read time only; record `.../2026-11-10-network-fix-needle-while-driving.md`):
   a fix without speed whose accuracy is at least 5x that of the nearest fix with a reading on each side (within 60 s, in
   its segment), both reading moving, gets the minimal position weight in every pass (its nominal variance divided by it:
   a starting weight alone is restored by the reweighting, which normalises by the nominal sigma), and in a run too short
   to smooth it is drawn between its nearest non-coarse neighbours (`IsolatedFixes`). At 12 s deliveries arrive 13-18 s
   apart, so the smoother's 15 s run cut often falls right beside such a fix: the neighbours are searched across run cuts.
   Never applied without moving GNSS fixes on both sides (indoors, network-only stretches, stops). Trip 18: a 100 m fix
   625 m off the road drawn raw (a 600 m spike on a ring road) is now on its neighbours' line, the needle window's
   distance 3 215 -> 2 503 m; the other one moved 64 m toward the road. The recorder ceiling is unchanged. The remaining
   criterion needle is a motorway interchange loop sampled at 12 s (looked at): GNSS fixes on the ramps.
4. **Criterion** (`scripts/eval/owner_trip.py`, `bench.md` "Field trips"): a segment opened by auto-pause switched off
   is exempt from item 1 (`phantom_exempt`); the moving-time reference no longer counts a reading within its own speed
   accuracy unless a confident moving reading lies within 30 s (trip 18: 30 minutes of reference movement during a long indoor stay,
   reference 64.93 -> 33.57 min; dropping every such reading also dropped 2.4 min of slow walks on a 12 s cell). Earlier
   labels were re-judged on copies before every comparison.

Trip 18 as replayed: 16.733 -> 16.514 km (Doppler integral 14.890), 41.40 -> 37.12 min (new reference 33.57), 29 -> 16
segments; trips 14-17 identical. Bench (`20261110T105331Z-wave-0272` against `20261110T095535Z-base-0.27.1-7cd5656`):
every cell 1.0000, hard constraints OK (no bench trace carries coarse fixes or refused fixes in a paused departure).
Owner matrix (`wave-0272` against `develop-0.27.1`, both judged with the new criterion): 54 cells, the 51 older cells
identical (and identical to `still-jumps` re-judged), the trip 18 GPX cells improved (`ref` 26 -> 16 segments, phantoms
9 -> 0, moving +13.0 -> +0.5 %, distance +9.5 -> +3.5 %; 12 s without auto-pause phantoms 10 -> 5); one flag, `ref` gaps
0 -> 1, the departure's 38 s refused pair (1). Ground truth 298 of 348 both. Periods matrix (`periods-wave-0272` against
`periods-develop-0.27.1` and `periods-still-jumps` re-judged): 902 cells, no regression; two stationary cells at trip 14 lose
their last 11-39 m. The criterion change alone (re-judging `still-jumps`) flags 5 of 51 cells and 42 of 902 periods
cells: moving-time errors moving with the reference (10-19 7 s / 12 s and 10-21 night 3 s / 7 s without auto-pause go
over +3 %: indoor readings the old reference counted), none a recorder change.

## Addendum (2026-11-11): a departure's start dragged to the road, and two trip 18 items left as they are

Owner review of trip 18 (0.27.1 field log; private analysis, aggregates only) named three defects; one is fixed, two were
not reproduced as defects once looked at.

1. **Start jump** (`stats/smoothing/StartJumps`, read time only; record
   `AGENTS/errors/recording/2026-11-11-departure-start-dragged-to-road.md`). A car pulling out at 1 Hz after 2 minutes
   parked delivered 14 fixes moving at 1.1-2 m/s, then a fix 43 m away 1 s later under a 2.2 m/s reading; smoothed as one
   run, the reweighting gave up the start for the drive's fixes and drew the departure from the road, 60 m off, without
   the car-park exit. The smoothing run is now cut at such a step: within 30 s of the first fix of a segment that starts
   within max(15 m, hypot of accuracies) of where the previous segment ended, after 5 or more fixes with a reading, both
   ends of the step reading a confident move, the step over 30 m and over the faster reading times the step plus the
   hypot of the two accuracies, the next fixes (2 or more, up to 5 within 30 s, in the run) staying farther than half the
   jump. Each side is smoothed alone and joined straight. Trip 18: the departure is drawn from where the car stood, the
   exit as a 43 m join (the window credited 192 -> 250 m, moving time unchanged); trip total 16.514 ->
   16.573 km. Rejected on the way: the cut at any segment or run start (a HOLDOUT 1 Hz walk's start drawn on the wrong
   side, still drawn 49 -> 123 m, rendered cross p95 13 -> 41 m; synthetic run-end jumps +0.2 / +1.0 % distance); without
   the readings requirement (field trip 14: segments during a long indoor stay opening on one or two network fixes 30-140 m off cut there,
   41 m and 60 m credited at night); a frozen still Doppler as a bound (the bench's FLP-like car driving away under zeros,
   moving time -1.74 -> -3.74 %). Demoting only the jump fix was not taken: the fixes after it agree with it.
2. **The indoor stay on network fixes** (trip 18, 3 s / 12 s, auto-pause off): not a defect of the current recorder. The 180 m
   and 2.6 minutes reported against wave 0.27.2 are the window from the indoor stay to the end of the GNSS stay, which holds the
   real 140 m walk between the two buildings; over the owner's still windows the replay credits 35 m and 0.65 min in the
   first stay (one GNSS burst whose readings say 1.0-1.3 m/s over a 0.2-0.6 m/s accuracy, which no still rule may override) and
   6 m and 0.14 min in the second stay, the network fixes already resting. No alternative quiet window was added.
3. **The arrival under exact zeros** (trip 18, 12 s, auto-pause on): not a defect either. The 230 m and 1.2 minutes kept
   by the purge after the window are the car's approach into the car park (looked at on the map), under readings of exactly 0 with a 2-3.3 m/s accuracy; the 12 m
   "real" figure was the Doppler integral of those zeros. Purging back to the detector's anchor across uncertain zeros
   would delete that approach. `StationaryPurgeAnchor` is unchanged; the ground truth marks that window unjudged.

Bench (`20261111T115330Z-sj4` against `20261111T104330Z-base-0.27.1-04d4ccc`): every cell 1.0000, hard constraints OK (no
bench trace has a segment resuming from a stop with such a jump). Owner replays of the five field-log archives: trips
14-17 identical; trip 18 as above, the one changed pair. Owner matrix (`sj4` against `wave-0272` re-judged with the new
trip 18 ground truth): 54 cells, no regression, only the trip 18 `ref` cell changes (15.270 -> 15.329 km); ground truth
327 of 390 both (the trip 18 failures are the same on both sides: a segment opened in the indoor stay after a 72 s hole with
auto-pause off, the walk from the parked car drawn up to 170 m off on network fixes, the walk back never resumed). Periods matrix (`periods-sj4` against `periods-wave-0272`): 902 cells identical.

## Addendum (2026-11-15): the owner's principle, short coherent walks under exact zeros, and a 1 Hz walk's shape

**Owner principle (final, 2026-11-15).** The app exists to follow every movement. A 20 m walk along a logical trajectory is
a real move; an abrupt 20 m jump from nowhere is not; points following a smooth, fluid trajectory are a real movement, and
the map must show the back-and-forths made at a place. Every read-time rule that rests fixes is judged against it, within
what the stored fields can tell apart.

1. **Short walks under exact zeros** (`stats/smoothing/CoherentWalks`, read time only; record
   `AGENTS/errors/recording/2026-11-15-short-walks-swallowed-by-asserted-stop.md`). Trip 22 (0.28.0 field log, ultra 1 Hz,
   auto-pause off), the window: a 20 m walk out to a car and back took place while the fused provider read
   exactly 0 under a 1.2-2.7 m/s speed accuracy (0.4-0.96 m/s within it on the way out) and 2-3.5 m fixes stepped 1.5-2 m a
   second. The window was one asserted stop (`StillStops`) and `PositionWalks` refuses exact zeros: drawn and credited 0 m.
   The positions alone cannot separate it from this phone's stationary nights: the provider walks its fixes indoors 15-50 m
   along straight 1-2 m steps at 1-2.4 m/s under the same exact zeros and 3-4 m accuracies. Measured on the field logs of
   trips 14-22: the `PositionWalks` position tests with exact zeros allowed mark 15 m per hour inside the owner's still
   windows (3-6 m per hour with a median accuracy cap of 3-3.5 m, which also halves the real walk), several hundred metres
   per hour over the unlabelled nights; step-heading autocorrelation, bearing agreement alone (1 100-2 100 agreeing readings
   per night trip) and vertical accuracy do not separate either. What the drift lacks is the provider's velocity seeing the
   move, mostly: a seed is a 10 s window (5 fixes or more) passing the position tests whose readings all read under 0.5 m/s
   or within their accuracy and half of which read 0.3 m/s or more under a speed accuracy of 2.5 m/s or better with a real
   bearing within 45 deg of the chord. Without the accuracy bound the periods matrix drew a 62-81 m walk on a
   stationary night (trip 14, readings of 1.4-1.5 m/s along the fixes' own path under a 2.9-3.3 m/s accuracy); the walk's
   agreeing readings read 1.8-2.7 m/s (2.3 at the median). A 20 s window passing
   the position tests under such readings (exact zeros allowed) joins when it follows a marked fix within 60 s, forward only
   (the live tail never revises a decision). Marked fixes are position-walk fixes (no stop, pairs never rest), but keep their
   readings as measurements: dropping them, as a position walk does, cost a held-out 1 Hz walk 1.2 deg of heading jitter.
   Trip 22 walk window: drawn and credited 0 -> 50 m, moving 0 -> 0.56 min (the walk out to the car and back;
   the moves around the door afterwards stay rested); trip 22 total 52.342 -> 52.393 km, 47.16 -> 47.75 min. Every other
   field-log replay identical (an evening walk, seeded at a 2.9-3.3 m/s accuracy, is left as it was). Limits
   (`TODO.md` §8): the accuracy bound separates one real walk from two drift bursts, a thin margin fitted on this phone;
   a walk wholly under exact zeros, with no confident-enough reading seeing it, still rests (the positions alone are the
   night drift's signature).
2. **The 1 Hz walk of 2026-11-12** (trip 21, not changed). The smoothed line runs 8-16 m beside the raw
   fixes (7-14 m accuracy) under confident 1.2-1.4 m/s readings (0.2 m/s accuracy) whose bearings follow the fixes' own
   heading. Over the walk the offset is a translation: mean 10.9 m, shape residual once it is removed 2.3 m RMS
   (5.0 m max); the smoothed shape is the Doppler's, the same as the fixes' (the provider integrates its velocity into its
   positions), placed by the stop before and the robust fit. That is the requested "keep the relative motion, correct the
   placement"; the smoother does not over-smooth there (raw path 56 m, smoothed 49 m, the difference the fixes' sub-second
   jitter). The owner's 2026-11-15 answer also rates the smoothed line the more representative. Weighting bearings by their
   accuracy (15-95 deg on that walk) needs the bearing accuracy, which the field log has and Room does not: a schema change,
   not made (`TODO.md` §8).

Bench (`20261115T183606Z-cm-v4` against `20261115T172133Z-cm-base`): decision 1.0000, TUNING 1.0000, SYNTHETIC 0.9998, hard
constraints OK; HOLDOUT 1.0003, accepted against the protocol's letter: the changed held-out cells are real walks (Hervanta
OnePlus 1 s: heading jitter 14.68 -> 15.17 deg on one, 7.38 -> 7.28 on another) whose marked windows are walking, every
other metric unchanged; the 3 s FLP-like indoor-stop walk out distance -7.52 -> -7.21 %.

Owner replays of the eight field-log archives (trips 14-18, 20-22): identical but trip 22 (+51 m, +0.59 min, the walk).
Stationary rates (pairs within 80 m of the stay point, per setting) unchanged outside that walk. Owner matrix (`cm-v4` against `cm-base`,
develop 270dcdf): 60 cells, no regression. Periods matrix (`periods-v4` against `periods-base`, trips 14-18, 21, 22): 1414
cells, 4 flagged: three are the trip 22 walk's own cells (moving time against a Doppler reference that cannot see it), one
a 3 s resample during a long indoor stay (trip 14) where the base already counted 60 m of a burst reading 1.2-1.75 m/s, +4.5 m.

## Addendum (2026-11-18): a departure drawn across a building, the placeholder bearing's drift

Owner's trip 25 (0.29.1 field log, 3 s, auto-pause on, ultra off; private analysis, aggregates only; record
`AGENTS/errors/recording/2026-11-18-departure-drawn-across-building-placeholder-bearing.md`). Leaving a car park, the car
drove about 80 m north, then turned (the owner drew the path); the drawn departure took the wrong first leg and
then went 28 m beside its fixes, across a building, 47 m off at worst. Distance and moving time were not at stake.

**Cause.** The first two moving fixes read 6 and 5.5 m/s (speed accuracy 0.25-0.29 m/s) at 90.3 and 95.3 deg, the
provider's heading filter starting from its east prior: the field log gives them bearing accuracies of 180 and 73.5 deg.
The fix after them (22.5 m) was pulled east by the same velocity, the Doppler vectors drew 30 m of eastward travel, and
the reweighting gave up the two correct fixes on the west side. `FakeBearing` only knew exactly 90.0 carried back to a fix
without speed; this chain opened after a fix with a speed but no bearing, at 90.26. Neither `StartJumps` (the 58 m step
was real, the fixes before it wrong) nor `CoarseFixes` (every fix had a speed) applies.

**Decision** (`stats/smoothing/FakeBearing`). A bearing chain opens on a fix without speed, a segment's first fix after
another, or the first bearing after a fix without speed or bearing. An opener within 0.5 deg of 90, and the chain's next
bearings while they stay within 10 deg of 90, are the placeholder, for 30 s at most: speed-only readings. Evidence, field
logs of trips 14-25 (one phone): 633 such openers, bearing accuracy 180 deg at the 10th percentile; the chain's second
bearing within 10 deg, 180 at the median and 96 at the 10th percentile. Of the 265 chain bearings after an opener, 18 carry
an accuracy under 30 deg: readings under 1 m/s (bearing unused), one 25 m/s motorway chain of integer bearings 92-99 (its
2 m fixes carry the direction) and one 3.6 m/s reading. A real heading near east that opens a chain loses its direction
for at most 30 s and keeps its speed. Rejected: dropping the opener alone (47 -> 34 m, still
across the building); a chord test at departures (the next fix was biased the same way; weighting the bearing by its
accuracy needs a Room field, `TODO.md` §8).

Trip 25 as replayed: departure drawn within 10 m of the owner's path (20 m before; no line vertex left inside the
building, 10 before), trip 9.181 -> 9.183 km, 10.51 -> 10.45 min (a parked pair before the departure no longer counted moving). Every
other field-log replay (trips 14-18, 20-22, 24) identical in totals but trip 24 (-1 m); drawn lines moved 1.4 m at most
elsewhere (trip 24 during a drive, trip 22 on a motorway) and are unchanged at the earlier departure cases (11-09 car-park
exit, 11-12 1 Hz walk, 11-15 walks, looked at). Bench
(`20261117T234940Z-cpx-base` against the candidate): decision 1.0000, TUNING and HOLDOUT 1.0000, SYNTHETIC 1.0001 (the
FLP-like indoor-stop walk at 3 s, corner mean 5.25 -> 5.45 m; the eastward placeholder guards slightly better), hard
constraints OK. Owner matrix (`cpx-v1` against `cpx-base`, develop e50c484): 70 cells, ground truth 327 of 390 both, 6
better (10-21 night 12 s moving time FAIL -> PASS), one flag: trip 25 at 7 s, moving -0.29 -> -1.70 % (still a pass; the
parked pair above). Periods matrix (`cpx-periods-v1` against `cpx-periods-base`, trips 14-18, 21, 22, 24, 25): 1478 cells, 5
flagged, all explained: the same trip 25 parked pair at 7 s (2), a phantom burst during a long indoor stay on trip 15 whose
readings were the placeholder chain 90.00-90.89 under a 180 deg accuracy (now resting, -3 s, -2 m), and two 7 s resamples
of trip 18 periods where an exact 90.00 reading after a fix without bearing is no longer a direction (+7 m on a stationary
drift excursion; -6 s and -5 m at the start of a walk on network-grade fixes, its reference cell unchanged).

## Addendum (2026-11-18): a hole crossed while moving counts its chord

**Owner decision (final, 2026-11-18).** When the GNSS signal is lost in the middle of a move, without the app pausing,
the straight line between the last point before the hole and the first point after it counts as distance; the join stays
dashed (`DashedJoins`, 60 s / 300 m, unchanged) to show the path there is unknown. This reverses the 2026-10-12 and
2026-11-10 choices that kept a hole over 60 s at zero (TODO §8 "A hole over 60 s drops its straight-line distance even
when the app never stopped", closed). Motivating case: the field trip 24 (mid-November, 12 s, auto-pause off): the
fused provider froze its position for minutes while the car drove on, the fixes in between refused at the ceiling or
frozen; about 4.7 km of road between the stored fixes was credited 0 km.

**Rule** (`stats/smoothing/HoleChords`, read time; one per-pair rule for the stored and the live totals,
`SmoothedTotals.pairTotals`). A pair is a candidate when it crosses a one-step segment change more than 60 s apart, or
leaves a frozen run begun more than 60 s before. It counts its chord (smoothed ends, `Geo.plausibleDistanceMeters`) as
distance and its span as moving time when:
- the chord over the span implies 0.5 m/s or more: an auto-pause join is a few metres (the departure is stored from the
  stop, within the 15 m drift radius) over two minutes or more, 0.1-0.25 m/s; the synthetic winding walk crosses its
  3 minute silence at 0.77-0.82 m/s of chord;
- the chord exceeds twice the hypot of the two accuracies, and the span lasts 30 minutes at most;
- one side shows the move: a confident moving reading (0.5 m/s or more, above its speed accuracy) within 30 s before the
  hole or after it in the same segment, or a frozen run before it. A stop with a gap in it (still on both sides) counts
  nothing, whatever lies after it.

**Interruptions are marked, not inferred.** The stored points did not say why a segment broke. A resume of a completed
trip, a service restart on a trip already recording (`TrackPointProcessor.seed(interrupted)`, from
`RecordingService.beginRecording` whenever the trip already has points) and a merge join (`TripOperations.mergeTrips`)
now step the segment by two (`core/TrackSegments.kt` `INTERRUPTION_SEGMENT_STEP`); a hole or an auto-pause steps it by
one. Every other use of `segment` compares numbers for equality (drawing, GPX `trkseg`, smoother runs, Stats pairs), so
the gap in the numbering changes nothing else. Limits: trips recorded before, a GPX import (one step per `trkseg`) and the
owner-trip GPX replays carry no marker, so there a resume whose two sides pass the rule would be credited; an auto-pause
is not marked either and relies on the chord speed (its join is the stop itself).

**Frozen runs.** On trip 24 the provider delivered a fix reading 20.5 m/s (speed accuracy 3.4 m/s), then four minutes of
fixes at the same position under exact zeros with claimed accuracies of 1.2-11.6 m. A car cannot stop there: from v (less
its speed accuracy) it needs v^2 / (2 x 8 m/s^2), and the still fix lies closer than that less the two accuracies. Such a
pair opens a run when the opener's reading is confirmed by the pair into it (its chord implies half the reading, or the
fix before reads as fast); still or speedless fixes within max(15 m, twice the hypot of the accuracies) of the opener
continue it, for 30 minutes at most. Its pairs rest, and a hole chord leaving it is measured from the opener, so the
frozen minutes count as moving time. A real stop is never a run (a braking car moves at least the stopping distance; a
walker's stopping distance is centimetres). The run is forward-only (`HoleChords.Context`, kept by `LiveSmoothedTotals`
alongside its buffer), and the after-side evidence looks 30 s ahead, under the 60 s live freeze horizon: live and stored
totals agree (`HoleChordsTest`).

**Moving time.** A credited hole counts its span, at most twice its chord over the fastest confident reading within 30 s
on either side of it (`TRAVEL_CHORD_FACTOR`; the fastest, not the last: a car braking into the hole reads slow last): on
the field trip 18 a car drove the last 270 m into a car park and parked inside a 5 minute
hole; the span alone counted 5.25 minutes of moving time where the car moved about a minute (now 45 s at its 12 m/s
approach). Twice leaves a winding walk its time (the synthetic walk's chord is 0.63 of its readings across its silence).
After a frozen run the whole span counts, from the run's opener: the frozen minutes were a drive (a stop there is
physically impossible), and the readings beside it are the frozen zeros.

**Verified before merge.** Unit tests: `HoleChordsTest` (a moving hole credited with its chord and span; a stop with a
gap, an auto-pause join, chords under 0.5 m/s or past 70 m/s not credited; the same hole across a resume or restart
counts nothing; a frozen stretch inside a hole credited from its opener, a real braking stop never frozen; a stop inside
a hole bounded to the travel time; live equals stored), `TrackPointProcessorTest` (resume and restart step the segment
by two, a continuation clears the mark), `TripOperationsTest` (merge join steps by two), `TraceContinuityTest` (3 minute
silence walk -14.2 -> -4.9 % at 7 s, -4.5 % at 1 s). Bench (`20261118T064828Z-hc-cand` against
`20261118T064252Z-hc-base-0.29.2`, develop fa6ba70): every quality metric of every cell identical (no bench trace has a
hole over 60 s), composite 1.0000 in every set, hard constraints OK. Owner field-log replays (trips 14-18, 20-22, 24,
25): identical but trip 18 (one hole, a motorway gap of 62 s and 933 m at 15 m/s read 19-21 m/s on both sides: 16.573 ->
17.507 km, 37.12 -> 38.15 min) and trip 24 (7.705 -> 12.373 km, 14.10 -> 20.87 min: 2 402 m in 69 s after the parked
fixes, then 2 267 m over 337 s from the 20.5 m/s fix through the frozen run to the arrival); every credited hole looked
at on the map. Owner matrix (`hc-v3` against `cpx-v1`): 70 common cells, no regression, ground truth 327 of 390 both;
changed cells: trip 24 (`ref`, 12 s without auto-pause), trip 18 (the motorway hole, and at 12 s / `ref` a car parking
inside a 5 minute hole: 269 m credited, about 46 s of moving time), 10-22 (a 68 m walk to the car over 118 s, the seven
cells +65-73 m, +1.6-1.8 min). Periods matrix (`hc-periods-v3` against `cpx-periods-v1`): 1478 cells, no regression,
5 changed, all trip 18's motorway hole and trip 24's drive.
