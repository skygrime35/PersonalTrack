# Architecture — living map

> Companion to `AGENTS.md`. This file describes *what we work on* (the real architecture), not
> *how we work* (that is `AGENTS.md`). Updated in the same commit as the code that changes it.

## Documentation map (`AGENTS/`)

| File | Load when |
|---|---|
| `AGENTS.md` (root) | Always — behaviour, guardrails, conventions, branches, vital commands |
| `AGENTS/ARCHITECTURE.md` | This file — packages, build variants, data flow, offline maps, 3D |
| `AGENTS/COMMANDS.md` | You need the exact command: Gradle, scripts, pre-commit, containers, git |
| `AGENTS/DEPLOYMENT.md` | Touching the pipeline, the host, `deploy/**`, or installing preprod on the phone |
| `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md` | Promoting `develop` to `main` — every time, in full |
| `AGENTS/GLOSSARY.md` | Naming anything, or meeting an unfamiliar domain term |
| `AGENTS/errors/README.md` | Before debugging (search it) and after fixing (write the record) |
| `AGENTS/adr/README.md` | Making or revisiting a structural decision |
| `AGENTS/terrain3d-parked.md` | Anything about true 3D, corridor prefetch, or tag `terrain3d-v0.4.0` |
| `DOCS/research/tracking-precision/` | Reviewing the research behind ADR 0005 (dated snapshot from 2026-09-09, not maintained doc — `README.md` there is the synthesis, `research-*.md` the six source reports) |
| `TODO.md`, `DOCS/IDEAS.md` (root) | Leaving debt behind, or recording a product idea |

## Packages (app/src/main/kotlin/com/personaltrack/)

| Package | Role | Key entry points |
|---|---|---|
| `recording/` | Foreground GPS service, Quick Settings tile, auto-pause, fix-quality gating, live Kalman filter | `RecordingService`, `TrackingTileService`, `RecordingControllerImpl`, `TrackPointProcessor`, `TrackKalmanFilter` |
| `recording/sensors/` | Hardware feeds behind `RecordingSensors` (see § Tracking precision below) | `FusedLocationSource`, `RawGpsLocationSource`, `GnssQualityMonitor`, `StillnessSensor`, `PressureSensor` |
| `data/db/` | Room schema: trips, track_points, waypoints, waypoint_media, offline_areas | `PersonalTrackDatabase`, `Daos.kt` |
| `data/gpx/`, `data/trips/`, `data/backup/` | GPX I/O, split/crop/rename ops, full backup zip (db + photos + videos) | `GpxWriter/Parser`, `TripOperations`, `BackupManager` |
| `map/` | MapLibre bootstrap, track rendering (traces/heatmap), offline areas | `TrackMap`, `TrackRenderer`, `OfflineAreaManager`, `PredefinedPacks` |
| `map/` (3D), `map/dem/` | Pitched camera + Terrarium DEM hillshade relief, toggled on GlobalMap and TripDetail; `TerrariumSampler` also feeds the elevation pipeline below | `Map3dSpec`, `HillshadeRenderer`, `TerrariumSampler` |
| `stats/` | Pure engines: periods, records, rhythms, exploration grid, HUD aggregation, read-time track presentation | `StatsEngine`, `ExplorationEngine`, `HudAggregationCalculator`, `TrackPresenter`, `TrackSmoother` |
| `stats/elevation/` | Pure elevation engines behind `TrackPresenter` (see § Tracking precision below) | `ElevationPipeline`, `Geoid`, `AscentDescent` |
| `ui/<screen>/` | One package per bottom-nav tab, each exporting `<Name>Screen(container)` | wired in `MainActivity` |

Single Gradle module `:app`. `PersonalTrackApp.onCreate` runs `MapLibreInit.ensure` **before**
constructing `AppContainer` (`data/AppContainer.kt`, manual DI: database, settings, DAOs,
recording controller, offline managers, DEM store, metrics-heal job) — MapLibre must be
bootstrapped before any map or `OfflineManager` use.

## Build variants

Three build types, no product flavors. All three are built from the same source set.

| Build type | `applicationId` | Name on the phone | `versionName` | Signing | Output |
|---|---|---|---|---|---|
| `release` | `com.personaltrack` | PersonalTrack | `X.Y.Z` | release keystore | `app/build/outputs/apk/release/app-release.apk` |
| `preprod` | `com.personaltrack.preprod` | PersonalTrack Preprod | `X.Y.Z-preprod` | release keystore | `app/build/outputs/apk/preprod/app-preprod.apk` |
| `debug` | `com.personaltrack` | PersonalTrack | `X.Y.Z` | debug keystore | `app/build/outputs/apk/debug/app-debug.apk` |

`preprod` is declared with `initWith(release)` plus `applicationIdSuffix = ".preprod"` and
`versionNameSuffix = "-preprod"`, so it carries the same minification, resource shrinking and
signing as production and therefore exercises exactly what will ship. The release signing config
is attached only when `keystore.properties` exists at the project root (gitignored, never
committed); without it, `assembleRelease` and `assemblePreprod` produce unsigned output.

The `preprod` source set (`app/src/preprod/res/values/`) overrides three resources so the two
apps are never confused on the device: `app_name` and `tile_label` become "PersonalTrack Preprod"
(both `translatable="false"`, so no `values-fr/es/de` duplication and no `MissingTranslation`
risk), and `ic_launcher_background` becomes `#C2410C` for a visibly different launcher icon.

`BuildConfig.GIT_SHA` carries the short commit SHA, injected by `scripts/deploy.sh` through
`-PgitSha=...` and defaulting to `"unknown"` for local and IDE builds. It is not surfaced in the
UI — it exists for crash triage, and it is what `version.json` reports.

**`preprod` is what makes the pipeline safe**: a different `applicationId` means Android treats
it as a separate app, so it installs *beside* production with its own empty database. A preprod
test — including a Room migration rehearsal on restored real data — can never damage the
production database, which is the only copy of the user's history.

**`debug` shares production's `applicationId`**: installing a debug build replaces the production
app on the device and its data will be seen by whatever schema that build carries. Use `preprod`,
not `debug`, for anything installed on the real phone.

Version source of truth: `versionCode` / `versionName` in `app/build.gradle.kts`, moved only by
`scripts/bump.sh` (see `AGENTS/DEPLOYMENT.md`).

## Data flow

Tile tap → `RecordingControllerImpl.start()` → inserts a `RECORDING` trip → starts
`RecordingService` (foreground, type location) → fused-location fixes pass through
`TrackPointProcessor` (accuracy filter, segment increments on gaps) and
`AutoPauseDetector` → points land in Room. UI screens observe DAO Flows; nothing
polls. `stop()` finalizes via `TripFinalizer` (distance, moving time, `COMPLETED`).

`segment` on each point increments after every auto-pause or GPS gap: renderers draw a
MultiLineString per segment and never a straight line across a hole.

`StatsHud` (top-start on both RecordScreen and GlobalMapScreen) shows the owner's
`SettingsRepository.hudMetrics` pick, but the two screens feed it different numbers:
RecordScreen's is `GlobalMapViewModel.liveSummary` (the current recording only), while
GlobalMapScreen's is `GlobalMapViewModel.mapHudSummary` — `HudAggregationCalculator.aggregate`
over every completed trip's own fixes currently in the display filter (grouped per trip so a
Period filter's partial-trip inclusion never invents a fake elevation jump at a trip boundary),
`merge`d with the active trip's live summary, always regardless of the filter (same convention
`tracksByTrip`/`allPoints` already follow). The recording/auto-paused dot the HUD frame carries
(`RecordingIndicatorDot`, shared with `RecordScreen`'s `TripNameButton`) is the sole *visible*
carrier of that state — no text label.

## Tracking precision

ADR `0005-tracking-precision-pipeline.md` is the decision record; this section is the living map
of what it put in place. Full research behind it: `DOCS/research/tracking-precision/`.

**Raw fixes stay authoritative; every correction is read-time.** `RecordingService.handleFix` still
writes exactly the (gated) fix to `track_points` — Room v7 only widened the row
(`verticalAccuracyMeters`, `speedAccuracyMps`, `bearingDeg`, `pressureHpa`, `provider`, all
nullable, `MIGRATION_6_7`). Nothing pulls a corrected value back into storage. Reading a trip back
out always goes through `TrackPresenter` (`stats/`), the single choke point behind `HistoryViewModel`
(trip detail, merge preview, GPX export), `GlobalMapViewModel` (historical snapshot and the active
trip), `RecordViewModel` (live points) and `StatsViewModel` (session summary only — the period/
records/exploration engines stay on raw points, see `StatsViewModel`'s own KDoc). `AppContainer.trackPresenter`
is the lazily-built, process-wide instance every screen shares. `SettingsRepository.smoothedTracksEnabled`
(default `true`) is the toggle: off applies only the geoid altitude correction (a bias fix, not a
smoothing choice) over raw geometry; on runs `TrackSmoother` (geometry) and `ElevationPipeline`
(altitude) as well. Distance and moving time are never re-derived from a presented track — they stay
the stored/live numbers `TripMetrics`/`TripFinalizer`/`TrackPointProcessor` already compute.

**Fix-quality pipeline** (`TrackPointProcessor`, full gate order in its own KDoc): accuracy ceiling,
GNSS quality (`FixGates.passesSatelliteCount` / `FixGates.passesCn0`, both reading an empty value as
unknown rather than as a failure), warm-up cap, bearing-consistency (`FixGates.bearingConsistent`,
measured from the previously examined fix and only while that reference is under 3 s old),
then the jump test — a flat speed backstop plus the **innovation gate**
(`TrackKalmanFilter.innovationChiSquare`, a 2-DOF Mahalanobis distance rejected past the 99 %
chi-square quantile, `INNOVATION_CHI_SQUARE_GATE = 9.21`) — and finally the anchored
minimum-displacement gate. Every branch books a reason into `RecordingDiagnostics`, published live in
`RecordingSnapshot.diagnostics` and rendered by `DiagnosticsFormatter` as the recording notification's
second line, so a hole in a trace names the gate that made it. A segment break is measured on fixes
*arriving* (`lastConsidered`, advanced by every fix past the absolute ceiling whatever any later gate
decides) plus a second criterion on the time since the last stored point
(`SEGMENT_BREAK_NO_ACCEPT_MILLIS = 60_000L`) — a run of rejections must not render as a tunnel, a real
tunnel must still break the trace. The same `TrackKalmanFilter` (constant-velocity, `LocalPlane`-projected)
drives `TrackPointProcessor.filteredPosition` for the live HUD/map cursor; `TrackSmoother` re-derives
a lag-free trace offline with a forward-backward (RTS) pass over the same model, per run (cut on a
segment change or a gap past `TrackSmoother.MAX_GAP_MILLIS`). Distance credited per stored point
prefers `DopplerDistanceAccumulator`'s speed-integral over the anchor-to-fix haversine distance
whenever the chip vouched for its speed on every hop since the anchor and the integral lands in a
sanity band around the haversine value.

**Sensors** (`recording/sensors/`, orchestrated by `RecordingSensors`, held by `RecordingService`):
`FusedLocationSource`/`RawGpsLocationSource` behind `SettingsRepository.locationSource`
(`LocationSource { FUSED, RAW_GPS }`, default `FUSED`); `GnssQualityMonitor` (satellite-used count,
mean C/N0) and `StillnessSensor` (accelerometer ZUPT feeding `AutoPauseDetector.onFix`'s `imuStill`)
run for the whole recording session in every mode; `PressureSensor` (`TYPE_PRESSURE`, 5 s sampling)
runs only while ultra-precision is on. Ultra-precision requests fixes at `RecordingService.ULTRA_INTERVAL_MILLIS`
(1 Hz) regardless of the user's interval setting, but `TrackPointProcessor`'s segment-break interval
(`segmentIntervalMillis`) deliberately stays that user setting — see `RecordingService`'s own KDoc
for why conflating the two would shred an ultra trace into phantom segments.

**Elevation pipeline** (`stats/elevation/ElevationPipeline`, called from `TrackPresenter` when
smoothing is on): geoid correction (`Geoid`, EGM96 15-arc-minute grid parsed from
`res/raw/egm96_15min.bin` by `GeoidFactory`) always applied first — ellipsoid height to mean sea
level, about +45 m over France; DEM (`TerrariumSampler`, `map/dem/`, the same offline Terrarium
tiles the 3D hillshade uses, min zoom 10, bilinear) preferred over the geoid-corrected GPS altitude
unless the two disagree by more than `ElevationPipeline.BRIDGE_CANOPY_GUARD_METERS`; barometer
(`BarometricAltimeter`, `recording/`) drives the fine shape whenever the trip carries at least
`ElevationPipeline.MIN_PRESSURE_SAMPLES` pressure readings, slowly re-anchored onto the DEM/GPS
level. `AscentDescent` (shared by `ElevationPipeline`'s consumer `TrackPresenter` and by
`TripSummaryCalculator`, which always uses the raw-GPS threshold since it only ever sees bare
fixes) applies a per-step hysteresis that follows the noisier of the two sources being compared.

## Process-death model

If the app process dies mid-recording, the trip stays `RECORDING` in Room with all
points already persisted. On next `AppContainer` init, `recoverOrphanTripIfAny()`
finalizes it from disk (validated live in the emulator proof session). Corollary: a
process death *ends* the session — recording does not resume by itself.

## Offline maps

An offline area has two independent contents, each with its own state column on
`OfflineAreaEntity` (`state`/`sizeBytes` for the base map, `terrainState`/`terrainSizeBytes` for
DEM, both gated by `includeBaseMap`/`includeTerrain`): the native MapLibre base map, and a DEM
(Terrarium relief) tile set. `OfflineContentManager` (`map/`) is the app-scoped coordinator over
both — see ADR 0002 for why DEM needed its own store instead of piggybacking the native one.

`OfflineAreaManager` (behind the `OfflineAreaManagerApi` interface, so the coordinator is
unit-testable without native MapLibre bindings) wraps MapLibre `OfflineManager` (SDK-managed tile
store in `files/mbgl-offline.db`) for the base-map side only: `insertArea` creates the Room row,
`downloadRegion` creates and observes the matching `OfflineRegion`. Elevation tiles live in a
separate standalone store, `DemTileStore` (`map/dem/`, file `files/dem/dem_tiles.db`, WAL journal
mode) — not Room, so a tile can be read synchronously off a WebView's `shouldInterceptRequest`
thread. Ownership is refcounted per offline area via a `tile_owners` table: a tile shared by
overlapping areas survives until every owning area has been deleted. The whole `files/dem/` tree
is excluded from `BackupManager`'s backup, since its content is public, re-downloadable elevation
data rather than user data.

`OfflineContentManager` runs both downloads as children of its own `SupervisorJob +
Dispatchers.IO` scope, not a screen's `viewModelScope` — same precedent as
`RecordingControllerImpl` — so a DEM download in progress survives the user leaving the
offline-maps screen, exactly like the native region download already did via MapLibre's own
background management. `progressByArea: StateFlow<Map<Long, ContentProgress>>` (keyed by area id,
one optional `DownloadProgress` per content) is what a screen re-attaches to after navigating back.
Its `reconcile()` calls `OfflineAreaManager.reconcile()` first (promotes regions MapLibre finished
while unobserved, resumes interrupted ones, fails rows whose region vanished, deletes orphan
regions — never touching `includeBaseMap == false` rows, which never had a region to begin with),
then a DEM-specific pass: a DOWNLOADING row with no live job gets one relaunched (idempotent —
already-fetched tiles are skipped), a READY row with zero tiles actually on disk (e.g. a backup
restored without `files/dem/`) is demoted to FAILED, and DEM-store ownership with no matching Room
row is garbage-collected. MapLibre must be bootstrapped before ANY map or `OfflineManager` use —
done once in `PersonalTrackApp.onCreate`, before `AppContainer` (and thus
`OfflineContentManager`/`OfflineAreaManager`, both lazy) is constructed.

## 3D mode

Toggle persisted as `map_3d_enabled` (`SettingsRepository.map3dEnabled`), surfaced on
the GlobalMap and TripDetail screens. When on: the camera eases to `Map3dSpec.DEFAULT_PITCH`
and `HillshadeRenderer` adds a Terrarium (Mapzen/Tilezen) DEM raster-hillshade layer,
themed light/dark, below the track layers. The DEM tile set is not covered by this
app's offline area download (that only caches OpenFreeMap vector tiles), so 3D mode
offline degrades gracefully to a flat, relief-less map rather than a broken one.
Two-finger tilt/rotate are always available on every map (`TrackMap` does not gate them);
this toggle only drives the hillshade layer and the default camera pitch.

The True-3D WebView screen and its corridor chunk prefetch (real `setTerrain` extrusion,
tile-grid downloads ahead of the user's tracks) were removed — parked at git tag
`terrain3d-v0.4.0`, see `AGENTS/terrain3d-parked.md` for the full design, lessons and a
reinstatement runbook.
