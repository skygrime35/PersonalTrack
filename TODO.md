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

_(empty)_

## §3 Recording

_(empty)_

## §4 Data

_(empty)_

## §5 Tooling

- [ ] **Anti-monolith allowlist to drain** (introduced 2026-09-01 with the pre-commit gate):
  `scripts/check_file_size.py` enforces 400 LOC per file and 75 LOC per function.
  `scripts/monolith_allowlist.txt` grants a 600 LOC tolerance (warning beyond) and a full
  exemption from the function-LOC check to the **21 files already over threshold** when the gate
  landed, so it started green with zero refactor. Every entry there is debt, not an endorsement.
  Read the list — it records each file's measured LOC and its biggest function — before working
  in a listed file, and split it in the same commit whenever the change already touches its
  structure. Worst first (file LOC / biggest function): `ui/record/RecordScreen.kt` 1067 /
  `RecordingContent()` 584 · `ui/map/GlobalMapScreen.kt` 961 / `GlobalMapScreen()` 625 ·
  `ui/settings/SettingsScreen.kt` 648 · `ui/common/WaypointRelocate.kt` 617 /
  `RelocateContent()` 460 · `ui/common/WaypointDetailSheet.kt` 558 / `WaypointDetailSheet()` 386
  · `ui/history/TripDetailScreen.kt` 520 / `TripDetailScreen()` 369. Target: zero active entry.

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

- [ ] **`StillnessDetector` thresholds measured on synthetic signals, not on real devices** (retuned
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

- [x] **The accelerometer veto over Doppler resume evidence** (found and fixed 2026-09-12): a
  stillness reading vetoed both of `AutoPauseDetector`'s gradual resume paths, so a slow walk stayed
  in the candidate-stationary state — nothing stored — until drift crossed the 30-60 m band, then
  escaped with a fabricated segment break. Now: `imuStill` vetoes only the ambiguous drift band, the
  escape hatch stands down for a fix above `DOPPLER_RESUME_MPS`, and `TrackPointProcessor.noteSkipped`
  keeps caller-side skips from fabricating breaks. Same record as above.

- [x] **`StillnessDetector`'s window-full test was device-dependent** (found and fixed 2026-09-12):
  it required a retained sample exactly `windowMillis` old, which only happens when the sample period
  divides 2 s — satisfied on 97 % of samples at 20.000 ms but 0.2 % at 19.99 ms and never at 66.5 ms,
  so on some devices `isStill` could never assert at all. Measured from the feed's own start now,
  with a minimum sample count and a history restart after a window-long gap. Same record as above.

- [x] **GNSS quality gate was rejecting ordinary driving fixes** (found and fixed 2026-09-11):
  `GnssQualityScorer` fabricated `meanCn0DbHz = 0f` on an empty used-set, so one out-of-phase
  `GnssStatus` snapshot failed both halves of `FixGates`' gate at once, and the 20 dB-Hz floor sat
  mid-distribution behind an athermic windscreen. Now: nullable mean C/N0, `satellitesUsed == 0`
  read as unknown, `MIN_MEAN_CN0_DB_HZ = 15f`, and the gate split into
  `passesSatelliteCount()`/`passesCn0()` so each rejection is counted separately. Record:
  `AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md`.

- [ ] **GNSS quality gate on `FUSED` default to watch**: `recording/FixGates.passesSatelliteCount()`
  / `passesCn0()` (>= `MIN_SATELLITES_USED = 4` when the count is non-zero, mean C/N0 >=
  `MIN_MEAN_CN0_DB_HZ = 15f`) read satellite status regardless of `LocationSource`. The fused
  provider can blend in a network/Wi-Fi-derived fix that reports no satellite status at all — the
  gate passes it on missing evidence by design (see `FixGates`'s own KDoc) — so its practical bite
  is mostly on `RAW_GPS`. Watch whether the default `FUSED` path ever needs its own signal instead
  of silently passing through. The notification's diagnostics line now measures this directly.

- [x] **Ultra-precision accuracy caps made ultra the hole-ridden mode** (found and fixed
  2026-09-11): the 30/25/15 m `ULTRA_*` set rejected roughly four times more 3 s-plus runs than the
  standard set on an identical stream, because raw GPS accuracy in a moving vehicle is routinely
  25-35 m. The set and `PrecisionMode` are gone — ultra-precision is 1 Hz plus the barometer and
  nothing else. Same record as above.

- [x] **A run of rejections fabricated segment breaks** (found and fixed 2026-09-11): only the
  minimum-displacement gate advanced `lastConsidered`, so three consecutive rejections at the user's
  own cadence produced a phantom tunnel — losing the transition's distance and moving time with it.
  `lastConsidered` now advances for every fix past the absolute ceiling, with
  `SEGMENT_BREAK_NO_ACCEPT_MILLIS = 60_000L` added so a real blackout still breaks the trace. The
  bearing gate's self-amplification against a frozen anchor, and the outlier-recovery path skipping
  the accuracy cap, were fixed in the same batch. Same record as above.

- [ ] **Barometer 1 hPa/s spike guard vs cable cars**: `recording/BarometricAltimeter.MAX_PRESSURE_RATE_HPA_PER_SECOND = 0.2`
  (about 1 hPa over the nominal 5 s sample period) rejects a pressure jump that fast as an
  enclosure artifact (pocket, car door, air conditioning). A genuine climb faster than ~1.7 m/s —
  a cable car, a fast lift — is indistinguishable from that and gets absorbed the same way, walked
  back only slowly by `recalibrate()`. No field data yet on how often PersonalTrack's actual usage
  (foot, bike, vehicle) hits that ceiling for real.

- [ ] **`AscentDescent` 2 m threshold on steep terrain**: `stats/elevation/AscentDescent.BAROMETRIC_THRESHOLD_METERS = 2.0`
  is applied to DEM-sourced altitude as well as barometer, but `TerrariumSampler`'s own RMSE
  (~3-6 m against the source data) can exceed that hysteresis band on steep terrain, where
  consecutive DEM samples can legitimately differ by more than a flat 2 m even at a fixed
  sampling rate — untested against a real steep-terrain trip.

- [ ] **Chi-square innovation gate drops ~1 % of clean fixes**: `TrackPointProcessor.INNOVATION_CHI_SQUARE_GATE = 9.21`
  is the 99 % chi-square quantile by design (see `TrackKalmanFilter`'s own KDoc) — on clean
  Gaussian noise alone, about one fix in a hundred is expected to fail it and be silently dropped.
  Accepted as the intended cost (a skipped point on an over-sampled trace vs. a visible spike), but
  never measured against a real trace to confirm the actual rejection rate matches the theoretical
  one. The notification's `jump` counter now makes that measurable in the field.

- [ ] **Stage-1 diagnostics are notification-only**: `RecordingDiagnostics` is published live in
  `RecordingSnapshot` and rendered as the ongoing notification's second line, but never persisted —
  closing a trip discards the tally, so a hole noticed on the map afterwards can no longer be
  attributed. Deliberate for stage 1 (no Room migration, no UI surface). A stage 2 would persist a
  per-trip summary row and surface it on the trip detail screen.

- [ ] **`SEGMENT_BREAK_NO_ACCEPT_MILLIS = 60_000L` assumes short polling intervals**: the second
  segment-break criterion is interval-independent, which is safe only while
  `SettingsRepository.INTERVAL_CHOICES` tops out at 12 s (so the interval-scaled criterion stays
  under 36 s). Adding a 30 s or 60 s choice without revisiting this constant would break a segment
  on almost every stored point.

- [ ] **GPX export omits the new per-point columns**: `data/gpx/GpxWriter` still writes only
  `lat`/`lon`/`ele`/`time` per trackpoint; `verticalAccuracyMeters`, `speedAccuracyMps`, `bearingDeg`,
  `pressureHpa` and `provider` (Room v7) have no GPX 1.1 `<extensions>` mapping, so they do not
  round-trip through export/import.

- [ ] **R8 keep check for the bundled geoid resource**: `res/raw/egm96_15min.bin`, read via
  `R.raw.egm96_15min` by `stats/elevation/GeoidFactory`, has not yet been exercised by an actual
  `assembleRelease`/`assemblePreprod` (R8-minified) build since this branch landed. `res/raw` assets
  reached only through a generated `R` reference are not normally stripped, but this has not been
  verified end-to-end on a minified build.
