---
symptom: "frequent multi-second holes in recorded traces, straight lines across real movement, phantom segment breaks, small jumps in the trace while walking slowly"
domain: recording
status: fixed
first_seen: 2026-09-11
last_seen: 2026-09-23
---
# Trace-fidelity gates shredded the trace they were added to protect

## Symptom

Recorded traces carry frequent holes of several seconds — a straight chord where a curve was
driven, sometimes a real segment break (the renderer stops joining, and the distance and moving
time of the transition are dropped). Reported with ultra-precision ON (1 Hz + barometer),
`LocationSource = RAW_GPS`, smoothed display ON, phone on a dashboard mount, car at constant speed
on an ordinary road — no tunnel, no canyon, nothing that should cost a fix.

Nothing in the app reports an error: every hole is a gate quietly returning null. A replay of the
shipped pipeline over a simulated windscreen stream (ultra thresholds, accuracy 18 +/- 10 m, C/N0
24 +/- 6 dB-Hz, 1800 fixes over 30 minutes) reproduced it: 1199 points stored, 32 holes of 3 s or
more, longest 6 s.

## Location

- `app/src/main/kotlin/com/personaltrack/recording/TrackPointProcessor.kt` (gate chain, segment
  breaks, `lastConsidered`)
- `app/src/main/kotlin/com/personaltrack/recording/FixGates.kt` (GNSS and bearing predicates)
- `app/src/main/kotlin/com/personaltrack/recording/sensors/GnssQualityScorer.kt` (C/N0 mean)
- `app/src/main/kotlin/com/personaltrack/recording/RecordingService.kt` (ultra-precision wiring,
  notification)
- `app/src/main/kotlin/com/personaltrack/recording/AutoPauseDetector.kt` (stationary state, resume
  paths, escape hatch) and `recording/sensors/StillnessDetector.kt` (the accelerometer verdict that
  drives them) — the 2026-09-12 recurrence

Introduced by the tracking-precision programme (commit `3bec478`, ADR
`AGENTS/adr/0005-tracking-precision-pipeline.md`), fixed in the 0.18.1 batch, **reverted in
0.20.0** together with the code it fixed: `FixGates.kt`, `recording/sensors/`, the Kalman filter and
the diagnostics no longer exist (see "Attempts", 2026-09-23). **0.21.0** removed the gates
themselves (ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md`): `recording/FixPipeline.kt`
and `TrackPointProcessor` store every fix the fused provider delivers, `StationaryPurgeAnchor`
bounds the auto-pause purge, and `stats/smoothing/` does the rest at read time.

## Why it matters

The trace is the product. A hole is not cosmetic: a segment break also drops the distance and the
moving time of the transition it spans, so the numbers the app reports are wrong by however much
real travel the hole covered — silently, with no way for the owner to tell a GPS problem from an
app problem.

Five independent causes, each individually defensible, compounding:

1. **A run of rejections fabricated a segment break.** Only the minimum-displacement gate advanced
   `lastConsidered`; every quality gate returned before it. N consecutive rejections therefore
   fabricated `gapSinceLastConsidered = (N+1) * cadence`, and past `3 * segmentInterval` that read
   as a tunnel. At the user's own cadence, three rejections in a row sufficed — at any interval.
2. **The GNSS gate charged one piece of evidence twice, then charged the wrong thing.**
   `GnssQualityScorer` fabricated `meanCn0DbHz = 0f` when no satellite was marked used, so a single
   out-of-phase `GnssStatus` snapshot (the callback is sampled independently of the fix stream)
   failed both halves of the gate at once: `satellitesUsed < 4` *and* `meanCn0 < 20`. Rejecting a
   fix on `satellitesUsed == 0` is self-contradictory to begin with — the platform had just
   delivered a fix, so a solution existed. And a 20 dB-Hz floor sits mid-distribution behind an
   athermic windscreen (20-28 dB-Hz), which is a whole category of ordinary driving, not the
   indoor/deep-canyon regime the gate was written for.
3. **Ultra-precision tightened the accuracy caps** to 30/25/15 m while raw GPS accuracy in a moving
   vehicle is routinely 25-35 m. On an identical stream, ultra rejected about four times more runs
   of 3 s or longer than standard: the mode sold as "the finest trace" produced the most holes.
4. **The bearing gate measured from the frozen anchor**, so it fed itself: every rejection kept the
   anchor in place, which widened the next fix's implied direction, which made the next rejection
   likelier (39 bearing rejections per 900 fixes at 4 m/s in a city crawl). Over a 7 s anchor gap
   the implied direction is not even the right question — the path has turns in it.
5. **Outlier recovery skipped the accuracy cap**, accepting on relocation confirmation alone a fix
   its neighbours would have been refused.
6. **(2026-09-12) The same defect one layer above the gates: a run of fixes the service never
   submitted.** `AutoPauseDetector`'s candidate-stationary state makes `RecordingService.handleFix`
   skip storage entirely (`isWithinStationaryEscapeHatch`, radius `2 * max(15 m, 1.5 * accuracy)` =
   30-60 m), and `process()` is never called for those fixes — so cause 1's repair, which advances
   `lastConsidered` *inside* `process()`, could not help: nothing advanced at all. Three things had to
   line up, and did: (a) `StillnessDetector`'s variance threshold (0.05 m^2/s^4, an unvalidated
   estimate) sat *above* the measured variance of a hand-steady slow walk, so the accelerometer
   reported "motionless" while the owner walked; (b) that reading vetoed **both** gradual resume paths
   of `AutoPauseDetector.onFix` — the ambiguous drift-band streak *and* the Doppler high-speed streak
   — leaving only `obviousMovement` (drift past the band's 30-60 m upper bound) to end the state, i.e.
   25-50 s of walking at 1.2 m/s with nothing stored; (c) the fix that finally escaped measured
   `gapSinceLastConsidered` over that whole window and fabricated a segment break, so the escape was
   not merely a jump but a hole with its distance and moving time dropped. Version archaeology
   confirms the regression window: at tag `v0.18.0` (the owner's production) `recording/sensors/`
   does not exist and `AutoPauseDetector` has no `imuStill` parameter, so the Doppler streak resumed
   within two fixes and the hatch closed almost immediately at a walking pace.

## Attempts

- **2026-09-11 — diagnosis by replay, not by reading.** Reading the gate chain suggested each gate
  was individually reasonable; only replaying the shipped pipeline over simulated fix streams
  (windscreen, city crawl, ultra vs standard on the same stream) ranked the causes and produced
  the numbers above. Worth repeating before retuning any of these thresholds.
- **2026-09-11 — rejected: relax the thresholds and stop there.** Would have hidden cause 1: the
  segment-break check measured gate activity rather than fix arrival, so *any* future gate, at any
  threshold, could fabricate a break again. Fixed at the source instead, with a second, honest
  break criterion added so a real blackout is still detected.
- **2026-09-11 — rejected: drop the GNSS gate entirely.** It does catch genuinely under-determined
  solutions. The defect was fabricating evidence (a `0f` mean) and reading an empty reading as a
  failure, not the gate's existence.
- **2026-09-12 — the stillness threshold, measured instead of estimated.** Synthetic accelerometer
  magnitude signals at 16 Hz (`StillnessSensor`'s rate) over the detector's 2 s windows, seeded and
  reproducible (`StillnessDetectorTest`): a slow hand-steady walk (0.4 m/s^2 gait at 1.6 Hz on a
  0.1 m/s^2 noise floor) measures variance 0.052-0.109 and peak-to-peak 0.739-1.169; a gentler
  0.25 m/s^2 gait measures 0.019-0.052 (mean 0.039) — **mostly under the shipped 0.05 threshold**, and
  even the 0.4 m/s^2 gait's quietest window cleared it by only 5 %. The reference quiet cases: phone
  flat on a table (0.03 m/s^2 noise) 0.0004-0.0015, phone idling in a car at a red light (0.1 m/s^2
  noise) 0.0047-0.0164 with peak-to-peak 0.28-0.57. Hence 0.02 plus a peak-to-peak bound of 0.65,
  which catches the gait excursion a whole window's variance dilutes.
- **2026-09-12 — found while retuning: the window-full test was device-dependent.** The detector
  asked for a *retained* sample at least `windowMillis` old, which eviction only ever produces when
  the sample period divides 2 s exactly. Measured over truncated-millisecond timestamps: satisfied on
  97 % of samples at a 20.000 ms period and 99.5 % at 66.667 ms, but 0.2 % at 19.99 ms and **never**
  at 66.5 ms — so on a device whose real period is not a divisor of 2 s, `isStill` could never assert
  and the whole accelerometer signal was silently dead. Which side of that coin the owner's device
  fell on is not known from the report; the diagnostics line now answers it directly (see "How to
  recognise it next time").
- **2026-09-12 — rejected: keep the accelerometer veto and only retune the threshold.** A threshold
  is a guess about a noise floor that varies by chipset; the veto over *positive* Doppler evidence is
  wrong at any threshold. An accelerometer reports the absence of motion, a carrier-frequency shift
  sustained over two fixes reports its presence, and the second outranks the first. The veto now
  survives only for the ambiguous drift band, which is genuinely GPS jitter.
- **2026-09-12 — rejected: shrink the escape-hatch radius at walking pace.** Any radius is still a
  radius: with a false stillness reading holding the state, a slow enough walk stays inside whatever
  number is chosen. The hatch now *stands down entirely* for a fix whose own Doppler speed exceeds
  the resume threshold, and skipped fixes are reported to the processor so they can no longer
  fabricate a break.
- **2026-09-23 — the fixes did not converge; reverted instead (0.20.0).** The owner's field verdict
  on 0.19.2: more battery, less precise, small jumps — everything worse than production 0.18.0
  except the display smoothing. A second replay audit
  (`DOCS/research/tracking-precision-2/regression-audit.md`, 0.18.0 and 0.19.2 run on the same
  simulated streams) found that the 0.19.1/0.19.2 fixes had traded holes for other defects: every
  rejection run shorter than 21-60 s was drawn as one straight chord (up to 99 m in a car with
  poor-accuracy episodes, 21 m on a slow walk); the GNSS gate and the innovation-gate re-seed froze
  then leapt the Kalman-filtered live dot (36 jumps and 29.8 m of error in a car, 6 leaps over 8 m
  in an urban canyon); removing the ultra caps stored more poor fixes (43 points over 10 m off the
  path vs 16); and the escape-hatch bypass doubled the stored points in a car. The "small jumps"
  were mostly not recording at all: the live screens re-smoothed the whole growing trip every
  second, moving already-drawn points by up to 21 m per tick. Rejected: a third round of threshold
  fixes, since every gate added so far had moved the failure elsewhere. Done instead: the recording
  path went back to `v0.18.0` byte for byte (only the Room v7 extra columns are still written), the
  live trip is presented incrementally with a frozen prefix, and the 0.18.0 behaviours this brings
  back — holes rather than chords in poor accuracy, a slow walk shredded into single-point segments
  in ultra-precision — are open in `TODO.md` §8 for the owner to decide one by one.
- **2026-09-23 — the root cause, not another gate (0.21.0).** Every cause above is the same thing: a
  one-shot, irreversible decision taken from the past alone, which turns into a hole (the decision
  deletes), a chord (something bridges the deletion) or a frozen dot (the decision returns early).
  The research round (`DOCS/research/tracking-precision-2/state-of-the-art.md`,
  `apps-in-practice.md`) found no well-regarded recorder that filters destructively at record time.
  Done: store every fused fix (a 100 m sanity ceiling, duplicates and an unconfirmed teleport aside),
  no escape hatch, the live dot updated before any decision; a robust read-time smoother (Doppler-
  aided RTS, IRLS with Huber then Cauchy weights, zero-velocity update) draws the trace and defines
  distance and moving time, live and stored alike. Replayed against 0.20.0 on 7 scenarios at 1 s and
  7 s (`DOCS/research/tracking-precision-2/pipeline-0.21-evaluation.md`): the drawn trace closer to
  the truth in all 14, distance within 2.2 % (0.20.0: -58 % to +99 %), one segment per real hole
  (0.20.0: up to 74 on a slow walk), the poor-accuracy car's dot error 104 m instead of 801 m.
  Rejected on the way: keeping the 0.18.0 per-fix anchor resync of the auto-pause detector (with every
  fix stored it would have disabled auto-pause after the first hole; the purge now protects real
  movement from the smoothed geometry instead), and moving time from gaps only (every short stop is
  now stored).

## Fix

Batch 0.18.1, branch `fix/track-gaps`:

- `lastConsidered` now advances for **every** fix past the absolute accuracy ceiling, whatever any
  later gate decides — segment breaks are measured on fixes *arriving*, as the KDoc always claimed.
  The ceiling is deliberately kept as the one exception (a 60 m fix is indistinguishable from no
  fix). Mitigation so a real blackout still breaks the segment: a second, interval-independent
  criterion on the time since the last **stored** point, `SEGMENT_BREAK_NO_ACCEPT_MILLIS = 60_000L`.
- `GnssQuality.meanCn0DbHz` is nullable and null when no satellite is used; `satellitesUsed == 0`
  is unknown, not a failure; `MIN_MEAN_CN0_DB_HZ` 20 -> 15. The absence-of-evidence rule is written
  down in `FixGates`'s class doc.
- The ultra accuracy set (`ULTRA_MAX/MOVING/STATIONARY`) and `PrecisionMode` are deleted:
  ultra-precision is a sampling mode (1 Hz + barometer, driven by `RecordingService`), never a
  filtering one.
- The bearing gate measures from the previously examined fix and stands down once that reference is
  older than `FixGates.BEARING_GATE_MAX_REFERENCE_AGE_MILLIS = 3_000L`.
- A recovered outlier runs the dynamic accuracy cap before the filter is re-seeded on it.
- Stage-1 diagnostics: `RecordingDiagnostics` / `RejectionCounters` / `DiagnosticsFormatter`,
  published in `RecordingSnapshot.diagnostics`.

Batch 0.19.2, branch `fix/walk-jumps` (the 2026-09-12 recurrence, cause 6):

- `AutoPauseDetector.onFix`: `imuStill == true` no longer vetoes the Doppler resume streak
  (`highSpeedStreak`), only the ambiguous drift band. Two consecutive fixes above
  `DOPPLER_RESUME_MPS` now end the stationary state whatever the accelerometer says.
- `AutoPauseDetector.isWithinStationaryEscapeHatch` takes the fix's own `speedMps` and returns false
  outright above `DOPPLER_RESUME_MPS`: a moving fix is never "obvious stationary jitter".
- `TrackPointProcessor.noteSkipped(fix)`, called by `handleFix` on the paused and escape-hatch
  branches: advances `lastConsidered` (and nothing else) for a fix the caller deliberately did not
  submit, so a skip run cannot fabricate a break. A real auto-pause still breaks the segment through
  `SEGMENT_BREAK_NO_ACCEPT_MILLIS`, since it engages 120 s after its own anchor.
- `StillnessDetector`: variance threshold 0.05 -> 0.02 plus `MAX_PEAK_TO_PEAK_MPS2 = 0.65`, assert
  delay 3 s -> 5 s, and clearing on a single non-quiet window (a false "still" loses trace, a false
  "moving" is inert — the asymmetry is written down in the class doc). The window-full test is now
  measured from the feed's own start with a minimum sample count, and a gap as long as the window
  restarts the history.
- `DiagnosticsFormatter`: a `still` group, shown only when non-zero, carrying
  `pausedSkips + escapeHatchSkips` — the fixes no gate ever saw.

**Both batches were reverted in 0.20.0** (branch `fix/revert-recording-0-18`), along with the 0.19
pipeline they patched: the recorder was 0.18.0's again, and the record stayed `open` on the 0.18.0
defects that came back with it.

Batch 0.21.0, branch `feat/robust-smoother` (ADR 0006) — the fix:

- `recording/TrackPointProcessor`: every fix stored except accuracy past
  `MAX_ACCURACY_METERS = 100f`, a duplicate or out-of-order timestamp, and a teleport (over 300 m and
  70 m/s from the last stored point) the next fix does not confirm. No dynamic or ultra caps, no
  warm-up cap, no minimum-displacement gate. Segment break on a stored-to-stored gap over 3x the
  effective interval, or the resume of a completed trip.
- `recording/FixPipeline` (new, pure): live dot first, then the ceiling, auto-pause, store. The
  stationary escape hatch and the per-fix anchor resync are gone.
- `recording/StationaryPurgeAnchor`: the purge never deletes past the last point the smoothed
  geometry shows moving.
- `stats/smoothing/SmoothedTotals` and `LiveSmoothedTotals`: distance and moving time from the
  smoothed geometry, live in the processor and stored by `TripFinalizer`/`TripMetrics`; a hole of at
  most 60 s keeps its straight-line distance.
- Regression tests: `recording/Recording018DefectsTest` (each 0.18.0 defect replayed against
  0.20.0 and 0.21), `recording/PipelineEvaluationTest` (the end-to-end table).

## Recurrences

- **2026-09-12** — same symptom class (jumps, phantom segment breaks), new regime (slow walking, on
  foot, ultra + `RAW_GPS`) and a cause one layer above the gate chain: fixes the service never
  submitted to `process()` at all. See cause 6 in "Why it matters", the four 2026-09-12 entries in
  "Attempts", and the 0.19.2 batch in "Fix". Recorded here rather than as a new record because it is
  cause 1 reappearing through an uncovered path: "a run of non-stores must not read as a loss of
  signal" was fixed inside `process()`, and the fixes at issue never got there.
- **2026-09-23** — after 0.19.2, still "small jumps in several places", on foot and in a car, plus
  less precision and more battery than 0.18.0. See the 2026-09-23 attempt: resolved by reverting
  the recording path to 0.18.0 rather than by a further fix; then fixed at the root in 0.21.0 (the
  second 2026-09-23 attempt).

## How to recognise it next time

Since the fix after 0.21.0 a trip is drawn continuous: empty space inside one trip's trace is a
rendering regression, see `2026-10-12-empty-space-between-trace-parts.md`. A straight join is where
the following applies.

Since 0.21 the recorder rejects almost nothing, so a hole is one of three things: accuracy past
100 m (a cell-grade fallback), fixes that stopped arriving for more than 3x the effective interval
(1 s in ultra-precision), or an auto-pause (and its purge). None of them is a gate's decision on an
ordinary fix. If a trace shows holes or chords again, first check whether a record-time rejection
crept back in (`TrackPointProcessor.process`, `FixPipeline.onFix`); anything that deletes or skips a
fix belongs on the read side, as a weight. A line that moves after it was drawn is display
smoothing, not recording: past 60 s it must not move at all (`stats/LiveTrackPresenter`'s frozen
prefix); if it does, that contract broke. Before adding any gate, replay it with
`PipelineEvaluationTest` first — this record is what happens otherwise.

## Links

- ADR `AGENTS/adr/0005-tracking-precision-pipeline.md` (the pipeline this regressed; its
  "Superseded in part (0.20.0)" section records the revert)
- ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md` (the 0.21.0 fix)
- `TODO.md` §8, the closed "0.18.0 recording defects brought back by the 0.20.0 revert" item, and the
  open items on the 0.21 constants still to validate in the field
- `DOCS/research/tracking-precision-2/pipeline-0.21-evaluation.md` (the 0.21 vs 0.20.0 replay)
- `DOCS/research/tracking-precision-2/regression-audit.md` (the 0.19.2 vs 0.18.0 replay audit)
