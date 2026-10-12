---
symptom: "empty space between two parts of a trace although the recording was never stopped; trace restarts away from where an auto-pause ended"
domain: recording
status: fixed
first_seen: 2026-10-12
last_seen: 2026-10-12
---
# Empty space between two parts of a trip's trace

## Symptom

Owner report on preprod 0.21.0, otherwise judged good: "sometimes there is empty space between two
traces, which is not normal because in the meantime I did not stop the app". Seen on the Record
screen, the trip detail and the global map; no error anywhere. Off-route offsets while hiking off
track were fine; only the gaps were wrong.

## Location

- `app/src/main/kotlin/com/personaltrack/map/TrackGeometry.kt` (`multiLineStringOf`, now
  `continuousLineOf`), used by `TrackRenderer` for the trip line, the global-map overlay and the
  merge preview
- `app/src/main/kotlin/com/personaltrack/map/SpeedTrackCalculator.kt`,
  `AltitudeTrackCalculator.kt` (skipped every cross-segment pair)
- `app/src/main/kotlin/com/personaltrack/recording/FixPipeline.kt`,
  `AutoPauseDetector.kt` (nothing stored while paused, resume confirmed late)
- `app/src/main/kotlin/com/personaltrack/recording/RecordingService.kt` (`handleFix`, insert queue)

## Why it matters

The trace is the product, and a gap reads as the app having stopped recording. Two independent
causes, both found by replay (`recording/TraceContinuityTest`), not by reading:

1. **Rendering: one line per `segment`.** `TrackPointProcessor` starts a segment on a stored-to-stored
   gap past 3x the effective interval (3 s in ultra-precision, 21 s at the default 7 s): a tunnel, the
   provider simply delivering nothing for a while, a run of fixes past the 100 m ceiling, every
   auto-pause. Each renderer drew each segment as its own `LineString` of a `MultiLineString`, and the
   SPEED/ALTITUDE calculators skipped the cross-segment pair, so every break was empty space. The
   segment rule itself is right (distance, smoother runs, GPX); only the drawing was wrong. In ultra
   precision a 4 s delivery hiccup was enough.
2. **Auto-pause: the departure was never stored.** `FixPipeline` stored nothing while paused, and
   `AutoPauseDetector` resumes only on confirmation (two fixes above 1 m/s Doppler, or a drift past
   twice the 15 m-or-more radius). The trace therefore restarted at the confirming fix: 93 m from the
   stop for a car pulling away at 7 s, 16 m on foot (replay). Even drawn joined, that is a straight
   chord over road actually travelled, and its distance was lost (the join spans the pause, over 60 s).

## Attempts

- **2026-10-12 — replay before changing anything.** Five scenarios at 1 s and 7 s (walk and car with
  an auto-pause, a 30 s car tunnel, a 3 min provider silence on foot, 60 s of fixes past the
  ceiling) through the production `FixPipeline` and `TrackPresenter`, against a 0.21.0 emulation:
  every scenario had two segments, so one empty space each; the pause joins hid 14 m (walk) and 104 m
  (car) of real travel at 7 s.
- **Ruled out by reading and replay**: the smoother's run split at a segment change or a gap over
  15 s and its raw copy of runs under 3 points (same `LineString`: a seam, never a gap); the live
  presenter's frozen-prefix junction (one list, at most 0.4 m of seam); `TrackDownsampler`/
  `SegmentThinning` (they keep each segment's endpoints); the stationary purge (deletes only the
  trailing stationary run, so it moves the pause join by jitter at most).
- **Rejected: draw the joins dashed.** Shows where no fix was recorded, but needs a second line layer
  (or a data-driven dash, not verified on the MapLibre Native version in use) in four renderers,
  none JVM-testable; kept as an idea in `DOCS/IDEAS.md`.
- **Rejected: stop breaking segments on provider silence.** Would fix the drawing only for new trips
  (existing trips keep their segments), and segments carry the distance rule and the smoother runs.
  Joining at draw time fixes every trip already recorded.
- **Rejected: keep a gap where the user did stop (resume of a completed trip, merge join).** No
  column records why a segment broke, and the owner's rule is no empty space inside a trip.
- **Not changed: the 100 m ceiling.** Past it a fix is a network fallback (cell grade) with no trace
  shape; the join now covers such a run, and adding or relaxing a record-time decision is what
  `2026-09-11-quality-gates-shred-trace-into-holes.md` warns against.

## Fix

Branch `fix/live-gaps`:

- `map/TrackGeometry.kt`: `continuousLineOf` draws one trip as one `LineString` through every point,
  a straight join across each segment break (single point: a degenerate two-point line, as before).
  `TrackRenderer` uses it for the trip line, the overlay and the coloured merge preview; different
  trips stay different features.
- `SpeedTrackCalculator` and `AltitudeTrackCalculator` keep the cross-segment pair (speed still goes
  through `SpeedEngine.plausibleSpeedBetween`, so a teleport-like join is still dropped).
- `FixPipeline` holds back the last `MAX_HELD_FIXES = 120` paused fixes, each flagged with
  `AutoPauseDetector.isWithinDriftRadius`, and on resume stores those from the last one still at the
  stop before the resuming fix; `Outcome.stored` is a list. `RawFix` carries `verticalAccuracyMeters`
  and `provider` so a held fix is stored with its own raw extras.
- Replay (`TraceContinuityTest`): one drawn line in all 10 scenarios; pause joins hide 0.7-4.6 m of
  travel on foot and 0.7 / 18 m in the car (1 s / 7 s) instead of 2.0-13.7 m and 2.8 / 104 m; every
  hole is bridged from the last fix before it to the first after it. `PipelineEvaluationTest`
  unchanged except "walk + 4 min stop" (distance error 0.6 % to 1.1 % at 7 s: the departure now counts).

## Recurrences

(none)

## Links

- ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md`, addendum 2026-10-12
- `AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md` (the record-time
  holes 0.21.0 fixed; this one is what remained visible once nothing was rejected)
- `TODO.md` §8: a hole over 60 s still counts no distance (owner decision)
- `DOCS/IDEAS.md`, "Dashed joins across recording holes"
