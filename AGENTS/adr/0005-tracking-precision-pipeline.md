# ADR 0005 — Tracking precision: raw-authoritative storage, read-time presentation, offline-only signal fusion

Date: 2026-09-09 · Status: accepted, superseded in part (0.20.0, see the last sections; 0.21.0 by ADR 0006)

## Context

Standalone on-device GNSS on a phone is physically capped at about 2-5 m open sky (10-50 m urban
canyon); nothing in the app can beat the chipset's own fix. The absolute no-network guardrail
(`AGENTS.md`) rules out every correction technique that needs a live source: PPP/RTK correction
streams, cloud map matching, server-side smoothing. `research-*.md` (`DOCS/research/tracking-precision/`,
2026-09-09) surveyed what is achievable within that constraint across six angles (Android APIs,
filtering, elevation, sensor fusion, map matching, reference apps) and `README.md` in that folder
ranks the findings into a phased plan. This ADR records the decisions actually implemented from
that plan.

Before this work, the recorded trace already applied an accuracy ceiling, a flat implied-speed
cap and an anchored minimum-displacement gate (`TrackPointProcessor`), and altitude was raw
`Location.altitude` (WGS84 ellipsoid) with a flat 3 m hysteresis for ascent/descent — no geoid, no
DEM, no barometer, no Kalman filtering, no GNSS quality signal.

## Decision

**Raw fixes stay authoritative; every correction is a read-time presentation.** `TrackPointEntity`
(Room v7, `MIGRATION_6_7`, purely additive) gained `verticalAccuracyMeters`, `speedAccuracyMps`,
`bearingDeg`, `pressureHpa` and `provider`, but what is written to `track_points` is still exactly
the fix the chip reported, gated the same way as before. `TrackPresenter` (`stats/`) is the single
read-side choke point every consumer goes through — `HistoryViewModel` (trip detail, merge
preview, GPX export), `GlobalMapViewModel` (historical snapshot and the active trip), `RecordViewModel`
(live points) and `StatsViewModel` (session summary only) — so a display preference can never
diverge between two screens showing the same trip, and improving the presentation engines improves
trips recorded before this ADR. `SettingsRepository.smoothedTracksEnabled` (default `true`) is the
one user-facing toggle: off shows raw geometry plus geoid-corrected altitude only (a bias fix, not
a smoothing choice, so it applies either way); on runs `TrackSmoother` (geometry) and the full
`ElevationPipeline` (altitude). Distance and moving time are never touched by the toggle — they stay
the recording pipeline's own stored/live numbers (`TripMetrics`, `TripFinalizer`, `TrackPointProcessor`).

**User-selectable location source.** `LocationSource { FUSED, RAW_GPS }` (`data/settings/`,
default `FUSED`) picks between `FusedLocationSource` (existing behaviour) and `RawGpsLocationSource`
(bare `LocationManager.GPS_PROVIDER`, no fusion smoothing), both behind the `RecordingSensors`
abstraction so `RecordingService` does not branch on the concrete provider.

**Ultra-precision samples at 1 Hz and adds a barometer, decoupled from the segment interval.**
`RecordingService.ULTRA_INTERVAL_MILLIS = 1_000L` overrides the request interval while ultra mode
is on; `TrackPointProcessor`'s segment-break interval (`segmentIntervalMillis`) deliberately stays
the user's own setting, so 1 Hz polling cannot shred a trace into phantom segments on an ordinary
3 s gap. `RecordingSensors` starts `PressureSensor` (`TYPE_PRESSURE`, 5 s sampling) only in ultra
mode; `GnssQualityMonitor` (satellite count and mean C/N0) and `StillnessSensor` (accelerometer
ZUPT) run for the whole session regardless of mode, since both are cheap and both feed gates that
matter at any cadence.

**Fix-quality gates, in `TrackPointProcessor`'s pipeline order:** accuracy ceiling, GNSS quality
(`FixGates.passesGnssQuality`: at least 4 satellites used, mean C/N0 >= 20 dB-Hz), warm-up cap,
bearing-consistency (`FixGates.bearingConsistent`, catches a multipath sidestep a speed/accuracy
gate would wave through), then the implausible-jump test — now two mechanisms sharing one
outlier-streak recovery path: the pre-existing flat speed backstop, and a **Kalman innovation
gate** (`TrackKalmanFilter.innovationChiSquare`, 2-DOF Mahalanobis distance against a
constant-velocity filter, rejected past `INNOVATION_CHI_SQUARE_GATE = 9.21`, the 99 % chi-square
quantile). The same filter also drives the live HUD/map cursor (`TrackPointProcessor.filteredPosition`)
and, offline, `stats/TrackSmoother` re-derives a lag-free trace with a forward-backward
(Rauch-Tung-Striebel) pass over the same constant-velocity model. Distance credited per stored
point prefers `DopplerDistanceAccumulator`'s trapezoidal integral of chip-reported speed over the
anchor-to-fix haversine distance whenever every hop since the anchor carried a usable speed
accuracy (< `FixGates.DOPPLER_MAX_SPEED_ACCURACY_MPS = 1.5`) and the integral lands inside a
0.5x-1.5x sanity band around the haversine value — Doppler speed carries none of the random-walk
noise that summing noisy positions does.

**Elevation is a four-signal pipeline (`stats/elevation/ElevationPipeline`), always geoid-corrected,
DEM where credible, barometer where sampled.** `Geoid` (EGM96 15-arc-minute grid, bundled as
`res/raw/egm96_15min.bin`, ~2 MB, generated by `scripts/gen_egm96_grid.py`) converts the ellipsoid
height Android reports to mean sea level — applied in both toggle states, since it is a bias fix
(about +45 m over France), not a smoothing choice. `TerrariumSampler` (`map/dem/`) reads the same
offline Terrarium tiles already downloaded for the 3D hillshade (min zoom 10, bilinear over the
2x2 texel neighbourhood) and is preferred over the geoid-corrected GPS altitude unless the two
disagree by more than `ElevationPipeline.BRIDGE_CANOPY_GUARD_METERS = 40.0` (a viaduct, a tunnel
roof or dense canopy). `BarometricAltimeter` (`recording/`, OpenTracks' pattern: exponential
smoothing at alpha 0.3, a 3 m clamped hysteresis dead-band, a 0.2 hPa/s spike guard) owns the fine
vertical shape whenever at least 3 pressure samples exist on the trip, slowly re-anchored onto the
DEM/GPS level so weather drift cannot accumulate. Ascent/descent (`stats/elevation/AscentDescent`,
shared by `TripSummaryCalculator` and `TrackPresenter`) uses a per-step hysteresis threshold that
follows the noisier of the two sources being compared: 2 m for barometer/DEM, 8 m for geoid-corrected
GPS.

## Alternatives considered

- **Full HMM map matching against an offline road graph** — rejected: a usable offline graph is
  200-500 MB, and snapping to it actively hurts off-road recording (hiking, cross-country), which
  this app must support as well as roads.
- **Raw-measurement PPP/RTK correction** — rejected outright: needs a live correction stream,
  which the no-network guardrail forbids.
- **Vehicle inertial dead reckoning** — rejected: PersonalTrack records on foot, bike and vehicle
  alike; a vehicle-tuned inertial model would degrade the other two.
- **Douglas-Peucker (or any point-reduction simplification) before distance accumulation** —
  rejected: the research is unanimous that simplifying geometry before summing distance biases the
  result low by cutting corners the raw fixes actually traced.
- **Activity Recognition to pick filter parameters per activity, and an offline road/path
  plausibility prior from the vector tiles** — left for later, not built now: both are optional
  refinements on top of what this ADR already ships, not required to reach it.

## Consequences

- `PersonalTrackDatabase` moved to version 7 (`app/schemas/.../7.json`); every pre-existing row
  reads back `null` for the five new columns, matching the entity defaults — no backfill needed.
- `res/raw/egm96_15min.bin` (~2 MB) ships in every APK variant permanently; regenerating it needs
  `scripts/gen_egm96_grid.py` to be re-run only if the source grid or format changes (developer-time
  tool, output committed — see `AGENTS/COMMANDS.md`). R8 must keep this raw resource on release
  builds like any other `res/raw` asset reachable via `R.raw.*` — not yet exercised by a release
  build since this branch landed (tracked in `TODO.md`).
- `TrackPresenter` re-runs `TrackSmoother` and `ElevationPipeline` on every read when the toggle is
  on: O(n) and allocation-light by design, but still real work the global map's tens-of-thousands-
  of-points read must do off the main thread (`Dispatchers.Default`), on every recomposition-driving
  emission.
- Ultra-precision now also holds a partial wake lock and drives `PressureSensor`, on top of the
  existing 1 Hz-adjacent battery cost — an already-understood, user-opted-in tradeoff (§ ultra mode
  predates this ADR), not a new one.
- Several thresholds introduced here are principled starting estimates rather than field-validated
  constants (`StillnessDetector`'s variance threshold, the GNSS quality floor applied to `FUSED`
  fixes, the barometer spike guard against a cable car's real climb rate, the DEM disagreement
  threshold on very steep terrain, the ~1 % of clean fixes the chi-square gate is expected to
  reject) — see `TODO.md` § 8 for the full list.

## Registered

`AGENTS/adr/README.md`'s ADR table.

## Amendment (2026-09-11, 0.19.1)

Field use showed the quality gates shredding traces into holes (see
`AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md`). Thresholds above
that changed: every fix past the absolute ceiling now advances the considered-fix clock (a run of
rejections no longer fabricates a segment break; a 60 s no-accept gap is the second break
criterion), the GNSS gate treats missing satellite data as unknown and uses a 15 dB-Hz floor,
the ultra-specific accuracy caps were removed (ultra means 1 Hz plus barometer only), and the
bearing gate references the last considered fix. Rejection counters are shown in the recording
notification.

## Superseded in part (0.20.0)

Date: 2026-09-23. **Why.** The owner's field verdict on 0.19.x against production 0.18.0: more
battery, less precise, small jumps in several places, on foot and in a car — everything worse
except the display smoothing of traces, which he keeps. A replay audit then ran 0.18.0's and
0.19.2's real classes over the same simulated streams (seeded; walk, slow walk, urban walk, urban
canyon, car, car with 25-45 m accuracy episodes, stop-and-go):
`DOCS/research/tracking-precision-2/regression-audit.md`. Its numbers:

- **Jumps were mostly display, not recording.** Every live screen re-smoothed the whole growing trip
  every second (three consumers, the global map's twice), and RTS revises the recent past on each
  new point: already-drawn points moved by p95 1.0-6.1 m and up to 21 m per tick, while points older
  than 60 s moved by at most 0.3 m.
- **The Kalman live dot inherited every gate's freeze.** A fix rejected by the GNSS gate froze the
  dot, which then leapt: 36 jumps and 29.8 m of error in a car (3 and 13.4 m without the gate); the
  innovation gate's re-seed made 6 leaps over 8 m in an urban canyon (0 without it).
- **Chords replaced holes.** The 0.19.1 segment semantics (user interval in ultra, `lastConsidered`
  advanced on every rejection, a 60 s no-accept criterion, `noteSkipped`) drew every rejection run
  shorter than 21-60 s as one straight line: 99 m in the poor-accuracy car scenario, where 0.18.0
  left 45 separate segments and no chord. The owner prefers the holes.
- **Less precise in poor accuracy.** Without the ultra caps, 43 stored points lay more than 10 m off
  the path vs 16 for 0.18.0 (line deviation p95 11.0 vs 8.5 m). Restoring the caps alone, with 0.19's
  segment semantics, produced 421 m chords: the caps and the 1 s ultra segment interval only work
  together.
- **Distance disagreed with itself.** The live total preferred the Doppler integral, the finalized
  one recomputed haversine: walk +9.2 % live vs +15.4 % final, urban walk +109 % vs +126 %.
- **Battery.** The cost was mostly the UI layer: full-trip presentation (smoother, geoid, DEM tile
  decodes, elevation smoothing) once per second per consumer, about 6 ms per call at 10.8k points on
  a server JVM before the phone's 5-15x, and the global map's copy kept running from the back stack
  with the display off. The escape-hatch Doppler bypass doubled stored points in a car (868 vs 450
  in 15 min). The sensors themselves were minor: a GNSS status wakeup about once per second in every
  mode, the accelerometer for the whole session, the barometer every 5 s in ultra.
- **Correction to "Consequences" above:** the ultra-precision partial wake lock is not new in this
  ADR — `RecordingService` already held it at `v0.18.0`.

**Reverted — the recording path is `v0.18.0`'s again:** the location-source choice (`RAW_GPS`,
`RecordingSensors`, the settings radio group), the GNSS quality and bearing gates, the Kalman filter
(innovation gate and live `filteredPosition`), the Doppler distance, the rejection diagnostics, the
accelerometer stillness veto and the escape-hatch Doppler bypass, the barometer, the 0.19.1 segment
semantics, and the removal of the ultra caps (30/25/15 m are back). The live dot is the raw fix
through `DisplayPositionGate`. On the elevation side, the DEM correction (`TerrariumSampler`),
`ElevationSmoothing` and the source-aware `AscentDescent` (2 m / 8 m) are gone: ascent/descent is
0.18.0's flat 3 m hysteresis again.

**Kept:** Room v7 and `MIGRATION_6_7` (preprod databases are already at v7; a schema never
downgrades) — `verticalAccuracyMeters`, `speedAccuracyMps`, `bearingDeg` and `provider` are still
written, `pressureHpa` stays null; `distinctUntilChanged` on every settings flow (a real 0.18.0 bug:
any preference write re-requested location updates mid-recording); `TrackSmoother` and the
"Smoothed tracks" toggle; the geoid correction, applied in both toggle states; `map/TrackGeometry`
drawing a single-point segment as a dot.

**Reworked:** `TrackPresenter` is now two transformations, `mslCorrected` (geoid only: what every
figure and the GPX export read, so the toggle never moves a number and an export carries the
recorded geometry) and `TrackSmoother` on top for what a map draws. The trip being recorded is
presented once for every live screen (`AppContainer.liveTrack`, `data/trips/LiveTrackFeed`, stopped
when no screen observes it) and incrementally (`stats/LiveTrackPresenter`): points older than 60 s
are frozen and never recomputed, only the tail is re-smoothed, with a 30-point overlap and at most
once per 5 s.

**Brought back with 0.18.0** (audit finding 12, open in `TODO.md` §8): a slow walk in
ultra-precision shredded into single-point segments, distance lost at segment breaks in
poor-accuracy driving, and a live dot that freezes past the accuracy ceiling.

## Superseded in part by ADR 0006 (0.21.0)

Date: 2026-09-23. The recorder no longer gates what it stores: every fix the fused provider
delivers is kept (100 m sanity ceiling, duplicates and unconfirmed teleports aside), the escape
hatch is gone, and the ultra caps with it. `TrackSmoother` is replaced by the robust
`stats/smoothing/RobustTrackSmoother`, and distance and moving time are no longer raw fix-to-fix
sums but those of the smoothed geometry, live and stored alike. What stays from this ADR: raw fixes
authoritative in Room, every correction read-time, the geoid correction, the Room v7 columns (now
read: `speedAccuracyMps` and `bearingDeg` feed the smoother's Doppler measurement). See
`0006-record-everything-robust-smoothing.md`.

## Addendum 2026-11-12 -- recommended tracking settings

The preprod random settings mode (ADR 0007) gave about 120 h of field data across interval 3/7/12 s, auto-pause and ultra
precision. Findings: 12 s is the worst interval; 3 s passes the cases that 7 s and 12 s leave open (an opened or cut
trace); no measurable battery difference across 3, 7 and 12 s; ultra precision records three times the points of 3 s
(memory, storage) without a gain that pays for it. The owner therefore fixed the recommended settings at **3 s, auto-pause
on, ultra precision off**, defined once in `data/settings/RecommendedTrackingSettings` and used by both the defaults of a
fresh install (interval was 7 s) and the Settings > Recording "Restore recommended settings" button. Stored values are
not migrated: an existing install keeps its choice until the button is pressed. In the field lab the button also switches
the random mode off; the write is logged as a `user` settings change. The eval and bench code is unaffected: it passes its
intervals explicitly (`BENCH_INTERVALS`, `OwnerTripSchedule`, `OwnerTripVariants`), never the app default.
