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
| `DOCS/research/tracking-precision-2/` | Reviewing why 0.20.0 reverted most of ADR 0005 (dated snapshot, not maintained doc — `regression-audit.md` is the 0.19.2 vs 0.18.0 replay audit, the other reports the second research round) |
| `TODO.md`, `DOCS/IDEAS.md` (root) | Leaving debt behind, or recording a product idea |

## Packages (app/src/main/kotlin/com/personaltrack/)

| Package | Role | Key entry points |
|---|---|---|
| `recording/` | Foreground GPS service, Quick Settings tile, auto-pause, fix filtering | `RecordingService`, `TrackingTileService`, `RecordingControllerImpl`, `TrackPointProcessor` |
| `data/db/` | Room schema: trips, track_points, waypoints, waypoint_media, offline_areas | `PersonalTrackDatabase`, `Daos.kt` |
| `data/gpx/`, `data/trips/`, `data/backup/` | GPX I/O, split/crop/rename ops, the shared live-trip feed, full backup zip (db + photos + videos) | `GpxWriter/Parser`, `TripOperations`, `LiveTrackFeed`, `BackupManager` |
| `map/` | MapLibre bootstrap, track rendering (traces/heatmap), offline areas | `TrackMap`, `TrackRenderer`, `OfflineAreaManager`, `PredefinedPacks` |
| `map/` (3D), `map/dem/` | Pitched camera + Terrarium DEM hillshade relief, toggled on GlobalMap and TripDetail | `Map3dSpec`, `HillshadeRenderer` |
| `stats/` | Pure engines: periods, records, rhythms, exploration grid, HUD aggregation, read-time track presentation (see § Tracking precision below) | `StatsEngine`, `ExplorationEngine`, `HudAggregationCalculator`, `TrackPresenter`, `TrackSmoother`, `LiveTrackPresenter` |
| `stats/elevation/` | EGM96 geoid: stored ellipsoid heights to mean sea level, behind `TrackPresenter` | `Geoid`, `GeoidFactory` |
| `ui/<screen>/` | One package per bottom-nav tab, each exporting `<Name>Screen(container)` | wired in `MainActivity` |

Single Gradle module `:app`. `PersonalTrackApp.onCreate` runs `MapLibreInit.ensure` **before**
constructing `AppContainer` (`data/AppContainer.kt`, manual DI: database, settings, DAOs,
recording controller, offline managers, DEM store, metrics-heal job, `trackPresenter`, the shared
`liveTrack`) — MapLibre must be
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
RecordScreen's is `RecordViewModel.liveSummary` (the current recording only), while
GlobalMapScreen's is `GlobalMapViewModel.mapHudSummary` — `HudAggregationCalculator.aggregate`
over every completed trip's own fixes currently in the display filter (grouped per trip so a
Period filter's partial-trip inclusion never invents a fake elevation jump at a trip boundary),
`merge`d with the active trip's live summary, always regardless of the filter (same convention
`tracksByTrip`/`allPoints` already follow). The recording/auto-paused dot the HUD frame carries
(`RecordingIndicatorDot`, shared with `RecordScreen`'s `TripNameButton`) is the sole *visible*
carrier of that state — no text label.

## Tracking precision

ADR `0005-tracking-precision-pipeline.md` records the 0.19 programme and, in its "Superseded in
part (0.20.0)" section, what 0.20.0 reverted and why; this section is the living map of what is in
place. Research: `DOCS/research/tracking-precision/` (the 0.19 plan) and
`DOCS/research/tracking-precision-2/` (the regression audit behind the revert).

**Recording is 0.18.0's.** `RecordingService` requests fused fixes (`PRIORITY_HIGH_ACCURACY`, no
batching; ultra-precision forces a 1 s interval with an uncapped minimum interval and holds a
partial wake lock). `TrackPointProcessor` applies the accuracy ceiling (50/35/20 m, 30/25/15 m in
ultra), the warm-up cap, the implied-speed cap with its outlier-streak recovery, and the anchored
minimum-displacement gate; a gap longer than 3x the effective interval (1 s in ultra) starts a new
segment, so a hole stays a hole. `AutoPauseDetector` (drift/Doppler, stationary escape hatch) and
the purge of stationary jitter on pause are unchanged. The live position dot is the raw fix through
`DisplayPositionGate`. The Room v7 columns stay filled with the fix's own `verticalAccuracyMeters`,
`speedAccuracyMps`, `bearingDeg` and `provider` (`Location.getProvider()`, `"fused"`);
`pressureHpa` stays null (no barometer is sampled; the column is kept, a schema never downgrades).

**Read side: raw fixes stay authoritative, every correction is read-time.** `TrackPresenter`
(`stats/`, `AppContainer.trackPresenter`, the grid parsed on first use off the main thread) composes
two transformations: `mslCorrected` (EGM96 `Geoid`: ellipsoid height to mean sea level, about -45 m
over France, geometry untouched) always, then `TrackSmoother` (offline RTS, geometry only) for what
a map draws when `SettingsRepository.smoothedTracksEnabled` (default `true`) is on. Figures
(`TripSummaryCalculator`, `HudAggregationCalculator`, 3 m ascent/descent hysteresis) and the GPX
export read `mslCorrected` output — recorded geometry, sea-level altitudes — so the toggle never
moves a distance, a speed or an altitude. Consumers: `HistoryViewModel` (trip detail and merge
preview drawn; export recorded), `GlobalMapViewModel` (historical lines via
`TrackSmoother.smoothByTrip`, HUD over the recorded points), `StatsViewModel` (session card only;
the period/records/exploration engines never read altitude and stay on raw points).

**The live trip: one shared, incremental producer.** `AppContainer.liveTrack` is
`LiveTrackFeed.observe()` (`data/trips/`) shared with `stateIn(WhileSubscribed(5 s))`: it follows
the trip that is `RECORDING` in Room, samples its points at 1 s and runs them through one
`LiveTrackPresenter` (`stats/`), emitting `LiveTrack(tripId, recorded, drawn)`. A smoothed point at
least `FREEZE_AGE_MILLIS` (60 s) older than the newest point is frozen and never recomputed; only the
tail is re-smoothed, starting `OVERLAP_POINTS` (30) frozen points earlier so it joins the frozen line
(measured within 4 mm of a one-shot smoothing), at most once per `RESMOOTH_INTERVAL_MILLIS` (5 s),
new points being appended unsmoothed in between; a purged suffix truncates and re-smooths at once.
`RecordViewModel` (drawn points and its live summary, both `WhileSubscribed`), `GlobalMapViewModel`
(`liveState`, collected once) and `StatsViewModel` (session card) share it; the two ViewModels whose
state is written by an `init` collector pull it only while their screen observes that state
(`ui/common/whileObserved`), so with no live screen visible the feed, its Room subscriptions and the
presentation all stop.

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
