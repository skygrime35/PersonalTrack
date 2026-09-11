# GLOSSARY — PersonalTrack domain vocabulary

> Canonical reference for the terms used in the code, the documentation and user-facing strings.
> Every entry is anchored on a real class or file. Consult it before naming anything; update it
> when a concept is renamed or added (same commit as the code).
>
> Paths are relative to `app/src/main/kotlin/com/personaltrack/`.

## Recording domain

**Trip** — one recording session: everything between tile ON and tile OFF, splittable
afterwards. `TripEntity` (`data/db/Entities.kt`), table `trips`: `id, name, startTs, endTs,
distanceMeters, movingTimeMillis, state`. Timestamps are epoch millis UTC, distances meters.

**Trip state** — `TripState { RECORDING, COMPLETED }`. At most one `RECORDING` trip exists
(`TripDao.getActiveTrip()`). An imported GPX trip is created `COMPLETED`.

**Track point** — one accepted GPS fix. `TrackPointEntity` (`data/db/Entities.kt`), table
`track_points`: `id, tripId, ts, lat, lon, altitude, accuracyMeters, speedMps, segment`.

**Track** — not a persisted type: the render-time view of a trip's points
(`TrackRenderer.TrackPoint`, `map/TrackRenderer.kt`).

**Segment** — an `Int` column on the point, not a table. It increments after every auto-pause or
GPS gap, so renderers draw one polyline per segment and never a straight line across a hole.
Grouping helper: `groupConsecutiveBySegment()` (`core/TrackSegments.kt`). A segment break is
declared when the gap exceeds `SEGMENT_GAP_MULTIPLIER = 3` times the configured interval
(`recording/TrackPointProcessor.kt`).

**Moving time** — elapsed time that counts as movement. Canonical gate in
`core/TrackSegments.kt`: `MAX_MOVING_GAP_MILLIS = 60_000L`, and
`movingTimeContributionMillis(delta)` returns the delta only when `0 <= delta <= 60 s`. It
accumulates **within a segment only**. The same gate is used by the three summation sites:
`data/trips/TripMetrics.kt` (`recompute`), `recording/TripFinalizer.kt` and
`stats/StatsEngine.kt` — never reimplement it locally.

**Max-gap rule** — the 60-second cap above. A pause longer than that contributes zero to moving
time while still counting toward elapsed time.

**Auto-pause** — stop detection that suspends point storage while stationary and resumes on
movement. `recording/AutoPauseDetector.kt`: drift radius `max(DEFAULT_DRIFT_THRESHOLD_METERS =
15.0, ADAPTIVE_ACCURACY_MULTIPLIER = 1.5 * accuracy)`, sustained
`DEFAULT_PAUSE_AFTER_MILLIS = 120_000L`; Doppler path `DOPPLER_STATIONARY_MPS = 0.5` /
`DOPPLER_RESUME_MPS = 1.0` over a median of `SPEED_WINDOW_SIZE = 5` speeds, resume needing
`DOPPLER_RESUME_STREAK = 2` (or `DRIFT_RESUME_STREAK = 2`).

**Accuracy gates** — `recording/TrackPointProcessor.kt` decides what is stored at all:
`MAX_ACCURACY_METERS = 50f` overall, tightened while moving (35 m) and while stationary (20 m),
and during the first `WARMUP_WINDOW_MILLIS = 30_000L` (25 m). Mode-independent: ultra-precision
samples faster, it does not filter harder (the 30/25/15 m ultra set was removed in 0.18.1 — it
made the mode meant to produce the finest trace produce the most holes). A point is also dropped
when it would not move the track by `MIN_STORE_DISPLACEMENT_METERS = 6.0`.

**Plausibility gate (teleport guard)** — `core/Geo.kt`:
`plausibleDistanceMeters()` returns 0 for a pair implying more than
`MAX_PLAUSIBLE_SPEED_MPS = 70.0` (about 252 km/h) **and** farther than
`TELEPORT_DISTANCE_METERS_WITHOUT_DT = 300.0`. It exists because a GPS jump once produced a
1400 km day.

**Display position gate** — `recording/DisplayPositionGate.kt`
(`STATIONARY_DISPLACEMENT_METERS = 12.0`, `STATIONARY_SPEED_MPS = 0.5`): cosmetic smoothing of
the live marker. It never affects what is stored.

**Recording service** — `recording/RecordingService.kt`, a `LifecycleService` with
`foregroundServiceType="location"` and `START_STICKY`. It owns no trip-row truth: it appends
points to whatever trip is `RECORDING` and stops itself if none exists. Notification throttled
to `NOTIFICATION_MIN_INTERVAL_MILLIS = 10_000L`; ultra mode polls at `ULTRA_INTERVAL_MILLIS =
1_000L` under a wake lock.

**Recording snapshot / `RecordingState`** — `recording/RecordingContract.kt` and
`recording/RecordingState.kt`: a process-wide `MutableStateFlow<RecordingSnapshot>` (status,
tripId, distance, moving time, elapsed, top speed, last position, autoPaused, diagnostics). Plain
singleton, not a bound service, so the tile and the UI survive a service kill.

**Recording diagnostics** — `recording/RecordingDiagnostics.kt` (`RecordingDiagnostics` snapshot +
`RejectionCounters`, its mutable side held by `TrackPointProcessor`; `RejectionReason` names the
gates) and `recording/DiagnosticsFormatter.kt`. Per-trip tally of fixes seen, points stored and
rejections by cause, plus the longest span between two stored points; reset by
`TrackPointProcessor.seed()`. `RecordingService` folds in the fixes it skips before the pipeline
(pre-filter ceiling, auto-pause, stationary escape hatch) and renders the result as the ongoing
notification's second line (`1199/1800 · GNSS 348 · cap 360 · jump 12 · max 6 s`). Attribution
only — nothing reads it back as a decision.

**Segment break** — a discontinuity in a recorded trace (`TrackPointProcessor` increments
`ProcessedPoint.segment`; renderers never join across one, and neither distance nor moving time is
credited for the transition). Three triggers: fixes stopped *arriving* for more than
`SEGMENT_GAP_MULTIPLIER = 3` times the user's interval, measured on `lastConsidered` (every fix
past the absolute accuracy ceiling, whatever any later gate decides about it); nothing was *stored*
for `SEGMENT_BREAK_NO_ACCEPT_MILLIS = 60_000L`; or the one-shot `forceSegmentBreakOnNextFix` a
resumed trip arms. A run of rejected fixes is deliberately not a trigger.

**Quick Settings tile** — `recording/TrackingTileService.kt`, a `TileService` bound through
`android.permission.BIND_QUICK_SETTINGS_TILE`. Tap toggles recording; its subtitle is
`MeasureFormatter.distancePrecise(...)`. Without fine-location permission it opens
`MainActivity` instead of toggling.

**Process-death recovery** — `RecordingControllerImpl.recoverOrphanTripIfAny()` (`recording/`),
launched from the controller's `init` (exposed as `orphanRecoveryJob` for tests). It finds the
`RECORDING` trip left in Room and finalizes it from the points already on disk. There is no boot
receiver: a process death **ends** the session, recording never resumes by itself.

**Orphan trip** — a trip still `RECORDING` while no service is running, i.e. the state a process
death leaves behind. Consumed by the recovery above.

**`PendingWrites`** — `recording/PendingWrites.kt`, the handle onto the tail of the service's
insert queue, so `stop()` never finalizes ahead of an in-flight point insert.

**Trip finalization** — `recording/TripFinalizer.kt`: recomputes distance and moving time and
flips the trip to `COMPLETED`.

**Metrics healer** — `data/trips/MetricsHealer.kt`, a one-shot repair pass over historical trips
(`CURRENT_HEAL_VERSION = 1`, gated by the DataStore key `metrics_heal_version`).

**Trip operations** — `data/trips/TripOperations.kt`: rename, delete, **split** (cut a trip in
two at a point), **crop** (trim a stretch off the start or end), merge. Preview math lives in
`ui/history/TripEditMath.kt`.

## Waypoints

**Waypoint** — a marked point: `WaypointEntity` (`data/db/Entities.kt`), table `waypoints`:
`id, tripId (nullable — standalone waypoints exist), ts, lat, lon, name, note, colorHex, shape,
emoji`. `WaypointShape { CIRCLE, SQUARE, TRIANGLE, DIAMOND, STAR }`; a non-null `emoji` replaces
the shape at display time.

**Waypoint media** — `WaypointMediaEntity`, table `waypoint_media`: `id, waypointId, type
(PHOTO|VIDEO), path, title, description, sortOrder`. `path` is relative to `filesDir`
(`photos/…`, `videos/…`).

**Pin** — the rendered waypoint marker. `ui/map/WaypointPinBitmaps.kt` rasterizes one bitmap per
distinct (color, shape, emoji) triple because MapLibre's bundled fonts carry no emoji glyphs;
`ui/map/WaypointMarkerRenderer.kt` registers them as style images on a `SymbolLayer`; hit-testing
in `ui/map/WaypointTap.kt`.

## Map

**Map mode** — the base-map choice: `MapMode { STANDARD, TERRAIN, SATELLITE, IGN, MINIMAL }`
(`data/settings/SettingsRepository.kt`, key `map_mode`), cycled by `ui/common/MapModeUi.kt`.
`map/MapStyles.kt` resolves mode plus theme to a style URL: OpenFreeMap `liberty` / `dark` /
`positron`, and the two bundled `asset://` styles for SATELLITE (Esri World Imagery) and IGN
(Géoplateforme Plan IGN WMTS). TERRAIN reuses the standard style — its relief comes from the
hillshade layer, not from another style.

**Heatmap mode** — the track-rendering mode:
`HeatmapMode { TRACES, CLASSIC, HALO, SPEED, ALTITUDE }`
(`data/settings/SettingsRepository.kt`, key `heatmap_mode`, default `TRACES`), cycled by
`ui/common/HeatmapModeUi.kt`. Only **HALO** is a true density heatmap
(`TrackRenderer.addHeatmapHalo`, source `track-heatmap-source`); TRACES and CLASSIC are line
overlays, SPEED and ALTITUDE are gradient renderings (`map/GradientTrackRenderer.kt` with
`map/SpeedColorScale.kt` and `map/AltitudeColorScale.kt`). HALO is capped at
`HEATMAP_POINT_THRESHOLD = 25_000` points (`ui/map/GlobalMapViewModel.kt`); the global map
downsamples above `DOWNSAMPLE_THRESHOLD = 200_000` (`ui/map/TrackDownsampler.kt`).

**Offline area** — a downloadable region: `OfflineAreaEntity` (`data/db/Entities.kt`), table
`offline_areas`, with a bounding box, a zoom range and **two independent contents**, each with
its own state column: the base map (`includeBaseMap`, `state`, `sizeBytes`) and the DEM
(`includeTerrain`, `terrainState`, `terrainSizeBytes`, `demMaxZoom`).
`OfflineAreaKind { PACK, CUSTOM }`, `OfflineAreaState { DOWNLOADING, READY, FAILED }`.

**Tile pack (pack)** — a predefined offline area: `map/PredefinedPacks.kt`
(`PACK_DEFAULT_MAX_ZOOM = 12`, French regions, European countries, Morocco, two US coastal
zones), validated by `sanityCheckPacks`.

**Custom area** — an offline area drawn as a bbox on the map, with a size estimate before
download (`CUSTOM_AREA_DEFAULT_MAX_ZOOM = 15`, `ui/offline/AddCustomAreaScreen.kt`).

**`OfflineAreaManager`** — `map/OfflineAreaManager.kt`, behind `OfflineAreaManagerApi` so the
coordinator stays unit-testable without native bindings. Wraps MapLibre `OfflineManager` for the
**base-map side only** (`TILE_COUNT_LIMIT = 200_000L`, refusal above
`ESTIMATE_REFUSAL_TILE_COUNT = 150_000L`, estimate `BYTES_PER_TILE = 40_000L`). Its
`reconcile()` promotes, resumes, fails or garbage-collects regions after a process death.

**`OfflineContentManager`** — `map/OfflineContentManager.kt`, the app-scoped coordinator over
both contents (`OfflineContentSelection { BASE_MAP, TERRAIN, BOTH }`,
`ContentProgress(base, terrain)`), running on its own `SupervisorJob + Dispatchers.IO` so a
download survives leaving the screen.

**DEM (Digital Elevation Model)** — elevation raster tiles in **Terrarium** encoding, fetched
from `https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png`
(`map/Map3dSpec.kt`). Stored in `DemTileStore` (`map/dem/DemTileStore.kt`), a **standalone
SQLite** file under `filesDir/dem/` (not Room, so a tile can be read synchronously), with
`tiles` and a refcounting `tile_owners` table: a tile shared by overlapping areas survives until
every owner is deleted. Sizing constants in `map/dem/DemSpec.kt` (`DEM_MAX_ZOOM_CAP = 12`,
`BYTES_PER_DEM_TILE = 45_000L`, `DEM_TILE_REFUSAL_COUNT = 30_000L`). **Excluded from backups** —
public, re-downloadable data, not user data.

**Hillshade** — the relief layer built from the DEM: `map/HillshadeRenderer.kt`
(`RasterDemSource` + `HillshadeLayer`, ids `hillshade-dem-source` / `hillshade-layer`), themed
light/dark, inserted below the track layers.

**3D mode** — the toggle persisted as `map_3d_enabled` (`SettingsRepository.map3dEnabled`): the
camera eases to `Map3dSpec.DEFAULT_PITCH = 55.0` and the hillshade layer is added. Two-finger
tilt and rotate are always available regardless of the toggle. Offline without DEM tiles, 3D
degrades to a flat map rather than a broken one.

**Corridor** — **removed from the codebase.** It named the chunk prefetch of DEM and vector
tiles along the user's tracks, for the true-3D WebView screen. Both were parked in 0.4.1 (git tag
`terrain3d-v0.4.0`); the only traces left are `MIGRATION_2_3` creating `corridor_chunks` and
`MIGRATION_3_4` dropping it. Design, lessons and reinstatement runbook:
`AGENTS/terrain3d-parked.md`, ADR `0003-corridor-3d-chunks.md`.

**`TileMath`** — `map/TileMath.kt`, pure slippy-map math (`TileRange`, `countTiles`,
`MAX_WEB_MERCATOR_LAT = 85.05112877980659`). No antimeridian unwrapping.

## Data and interchange

**Room database** — `data/db/PersonalTrackDatabase.kt`, file `personaltrack.db`, **version 6**,
`exportSchema = true`, five entities (trips, track points, waypoints, waypoint media, offline
areas). It declares `MIGRATION_1_2` … `MIGRATION_5_6` (`data/db/Migrations.kt`) and has **no**
`fallbackToDestructiveMigration`: a version bump without a matching migration throws at open.
Exported schemas: `app/schemas/com.personaltrack.data.db.PersonalTrackDatabase/1.json … 6.json`,
also wired as test assets for `MigrationTestHelper`.

**GPX** — the interchange format. `data/gpx/GpxWriter.kt` writes GPX 1.1, one `<trk>` per trip
and **one `<trkseg>` per segment value**; `data/gpx/GpxParser.kt` parses tolerantly
(`GpxParseError { NOT_XML, IO, NOT_GPX, EMPTY, NO_DATA }`); `data/gpx/GpxImporter.kt` creates
`COMPLETED` trips and **always recomputes** distance and moving time rather than trusting the
file, synthesising a timeline for files without `<time>`. GPX always stores meters, whatever the
unit setting.

**Backup (archive)** — the full local export: `data/backup/BackupManager.kt` writes a plain ZIP
containing `personaltrack.db` (after `PRAGMA wal_checkpoint(TRUNCATE)`), `photos/…`, `videos/…`
and a `manifest.json` (`schemaVersion`, `appVersion`, `exportTs`). It is the **only** copy of the
user's data outside the phone's live database — there is no server-side backup.

**Restore** — `BackupManager.restore()`: unzip into `filesDir/restore_staging` rejecting any
entry whose name contains `..`, validate that the archive holds both the database and the
manifest, then close Room, drop `-wal`/`-shm`, swap the database file and replace `photos/` and
`videos/`. Returns `RestartRequired`; the restart is performed by `ui/settings/RestartApp.kt`
because the `AppContainer`'s Room instance is stale after the file swap. `RestoreError { READ,
INVALID }`. The manifest's `schemaVersion` is informational and never compared: Room replays its
own migration chain against the restored database on the next launch.

## Stats

**Granularity** — `Granularity { DAY, WEEK, MONTH, YEAR }` (`stats/StatsModels.kt`, ISO weeks).
The Stats screen offers WEEK, MONTH, YEAR only (`STATS_GRANULARITIES`, DAY judged too noisy).

**Period bucket** — one row of the period series (`PeriodBucket`): distance and moving time are
attributed per point-pair, trip count stays trip-level; empty buckets are emitted so the chart
has no holes (`StatsEngine.periodSeries`).

**Records** — bests over the whole history (`Records`, `Records.EMPTY`), including the longest
active-day streak. Speed records come from `stats/SpeedEngine.kt`
(`MIN_FASTEST_TRIP_DISTANCE_METERS = 200.0`, `MIN_SAMPLE_DT_SECONDS = 2.0`).

**Rhythms** — the hourly and weekday profiles (`StatsEngine.hourlyProfile`,
`StatsEngine.weekdayProfile`), rendered by `ui/stats/charts/RhythmCharts.kt`.

**Exploration** — coverage of visited ground on a fixed grid: `stats/ExplorationEngine.kt`,
`CELL_SIZE_DEG = 0.0045` (about 500 m, longitude corrected by cos(latitude)), producing
`GridCell`, `MonthlyExploration` and `ExplorationStats` (visited cells, unique distance, novelty
share).

**Elevation gain (D+ / D-)** — `stats/TripSummary.kt` (`TripSummaryCalculator`), hysteresis
anchor with `ALTITUDE_NOISE_THRESHOLD_METERS = 3.0`, exposed as `ascentMeters` /
`descentMeters` in `TripSummary`.

## Tracking precision

See ADR `AGENTS/adr/0005-tracking-precision-pipeline.md` and `AGENTS/ARCHITECTURE.md`'s own
"Tracking precision" section for the full picture; these entries are the vocabulary only.

**Innovation gate** — the Kalman outlier test in `recording/TrackKalmanFilter.innovationChiSquare()`:
the 2-DOF Mahalanobis distance between a candidate fix and the filter's current prediction,
rejected past `TrackPointProcessor.INNOVATION_CHI_SQUARE_GATE = 9.21` (the 99 % chi-square
quantile). Sharper than a flat speed cap because it scales with how certain the filter currently
is — tight right after a clean run of fixes, loose right after a gap.

**Doppler distance** — the distance credited per stored point when `recording/DopplerDistanceAccumulator`
has a usable trapezoidal integral of chip-reported (Doppler) speed since the last stored point,
preferred over the anchor-to-fix haversine distance because it carries none of the random-walk
noise that summing noisy positions does. Only used when every hop since the anchor had a usable
speed accuracy and the integral lands inside a sanity band around the haversine distance
(`FixGates.DOPPLER_SANITY_MIN_RATIO`/`MAX_RATIO`).

**Presented track vs raw track** — `stats/TrackPresenter.present()`/`presentByTrip()` is the only
place stored points are transformed for display/export; `data/db/track_points` itself is never
rewritten. "Raw" means the stored fix; "presented" means the same point run through
`TrackPresenter` (geometry via `stats/TrackSmoother`, altitude via `stats/elevation/ElevationPipeline`,
both gated by `SettingsRepository.smoothedTracksEnabled`). Distance/moving-time consumers
(`TripMetrics`, `TripFinalizer`, `TrackPointProcessor`, the Stats period/records/exploration
engines) deliberately stay on raw points — see `StatsViewModel`'s own KDoc for why presentation
must never redefine a stored measurement.

**Geoid undulation / MSL vs ellipsoid** — `Location.altitude` (and the app's stored
`TrackPointEntity.altitude`) is a height above the WGS84 **ellipsoid**, not above mean sea level
(MSL) — the number every topographic map and hiking sign uses. The gap between the two, the geoid
undulation `N` (about +45 to +51 m over France), has no closed form: `stats/elevation/Geoid`
bilinearly interpolates a bundled EGM96 15-arc-minute grid (`res/raw/egm96_15min.bin`, built by
`scripts/gen_egm96_grid.py`) to convert one to the other (`Geoid.mslFromEllipsoid()`). Applied
unconditionally by `TrackPresenter`, in both states of the smoothing toggle, because it corrects a
systematic bias rather than smoothing anything.

**Terrarium** — the elevation raster tile encoding already used for the 3D hillshade
(`map/HillshadeRenderer`, see the Map section's DEM entry) and, since this ADR, also read by
`map/dem/TerrariumSampler` (implementing `stats/elevation/DemSampler`) to feed
`ElevationPipeline` with terrain elevation at a point — both consumers share the same downloaded
offline tiles (`DemTileStore`), sampled bilinearly, `TerrariumSampler` never fetching anything
itself (no coverage outside a downloaded offline area returns `null`, never a guess).

**ZUPT / stillness** — Zero velocity Update: `recording/sensors/StillnessSensor` feeds
accelerometer-magnitude samples into `recording/sensors/StillnessDetector`, which flags the device
motionless once a trailing window's variance and mean both sit near rest for
`StillnessDetector.ASSERT_AFTER_MILLIS`. Exposed as `RecordingSensors.imuStill` and consumed
asymmetrically by `AutoPauseDetector.onFix()` — see that class's own KDoc for exactly which resume
paths it can and cannot veto.

**Location source** — `data/settings/LocationSource { FUSED, RAW_GPS }` (`SettingsRepository.locationSource`,
default `FUSED`), the user's choice of GPS provider: `FUSED` is the platform's fused location
provider (existing behaviour); `RAW_GPS` forces bare `LocationManager.GPS_PROVIDER`, unmixed with
Wi-Fi/cell blending. Both live behind `recording/sensors/LocationSource` (the interface, not the
enum — see `recording/sensors/FusedLocationSource`/`RawGpsLocationSource`), selected per fix
request by `recording/RecordingSensors`.

**Segment interval vs request interval** — two different meanings of "interval" that the
tracking-precision work deliberately kept apart on `RecordingService`: `requestIntervalMillis` is
what is actually asked of the location source (the user's setting, or `ULTRA_INTERVAL_MILLIS` =
1 Hz in ultra-precision mode); `segmentIntervalMillis` is what `TrackPointProcessor` sizes a
segment break against, and stays the user's setting even in ultra mode — conflating the two would
turn any ordinary 3 s gap at 1 Hz polling into a phantom segment break.

## Cross-cutting

**`AppContainer`** — `data/AppContainer.kt`, the manual DI singleton (database, settings, DAOs,
recording controller, offline managers, DEM store, metrics-heal job). Built in
`PersonalTrackApp.onCreate` **after** `MapLibreInit.ensure`: MapLibre must be bootstrapped before
any map or `OfflineManager` use.

**Unit system** — `UnitSystem { METRIC, IMPERIAL }` (`core/UnitSystem.kt`), a user setting
(default METRIC). Storage is always metric; only display converts.

**`MeasureFormatter`** — `stats/MeasureFormatter.kt`, the single formatting entry point
(`MeasureFormatter(locale, units)`, obtained in Compose through `rememberMeasureFormatter()`).
`distance()` for screens, `distancePrecise()` for the notification and the tile subtitle. Unit
abbreviations are literals; only the decimal separator follows the locale.

**`AppLocale`** — `data/settings/AppLocale.kt`, `AppLanguage { SYSTEM, EN, FR, ES, DE }`. On API
33+ it delegates to the platform `LocaleManager`; below that it persists the choice in a
dedicated SharedPreferences file (`app_locale`, read synchronously because DataStore cannot back
`attachBaseContext`). Hard rule: never read the display language through `Locale.getDefault()` —
use `AppLocale.locale(context)` or `LocalConfiguration`.

**HUD metric** — `HudMetric` (`core/HudMetric.kt`), the user-selectable live tiles shown by
`ui/common/StatsHud.kt` (default `DURATION`, `DISTANCE`; key `hud_metrics`). Same picked metrics,
different numbers per screen: the Recording tab shows the current session's own `TripSummary`;
the Map tab shows `stats/HudAggregationCalculator`'s aggregate over every trip in the current
display filter (sum/max/min, never an average of averages), merged live with the trip currently
recording when there is one.

**Settings store** — `data/settings/SettingsRepository.kt`, DataStore Preferences named
`settings`. Notable defaults: `DEFAULT_INTERVAL_SECONDS = 7` with
`INTERVAL_CHOICES = listOf(3, 7, 12)` and `coerceInterval()` folding legacy values;
`ThemeMode { SYSTEM, LIGHT, DARK }`; `DirectionDisplay { OFF, CHEVRONS, ANIMATED, BOTH }`.
