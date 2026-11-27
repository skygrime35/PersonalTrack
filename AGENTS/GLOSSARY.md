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

**Track point** — one stored GPS fix. `TrackPointEntity` (`data/db/Entities.kt`), table
`track_points`: `id, tripId, ts, lat, lon, altitude, accuracyMeters, speedMps, segment`, plus the v7
raw extras `verticalAccuracyMeters, speedAccuracyMps, bearingDeg, pressureHpa, provider`. Since 0.21
every fix the fused provider delivers is stored while not auto-paused (see **Sanity ceiling**).

**Track** — not a persisted type: the render-time view of a trip's points
(`TrackRenderer.TrackPoint`, `map/TrackRenderer.kt`).

**Segment** — an `Int` column on the point, not a table. It increments after every auto-pause or
GPS gap. A segment break is declared when the gap between two stored points exceeds
`SEGMENT_GAP_MULTIPLIER = 3` times the effective request interval, at least `SEGMENT_GAP_FLOOR_MILLIS = 15 s` (so 1 Hz indoor drops of 7 s stay in the segment), on the
resume of a completed trip (`recording/TrackPointProcessor.kt`), and at a merge join. A hole steps the number by one; an
**Interruption** by two. A hole in the distance only when it lasted over 60 s and was not crossed while moving (see
**Hole chord**), never in the drawing: after 0.21.0
a trip is drawn as one continuous line, a straight join across each break
(`map/TrackGeometry.kt` `continuousLineOf`), dashed when long (**Dashed join**).

**Dashed join** — a join of the continuous line across a `segment` break whose ends are more than
60 s or 300 m apart (`map/TrackGeometry.kt` `DashedJoins.MIN_GAP_MILLIS`, `MIN_CHORD_METERS`): drawn
dashed, from the last point before the break to the first after it: real dash geometry every 40 m
(`DashedJoins.dashesOf`) drawn by the twin of each line layer (`map/DashedJoinLayers.kt`; trip,
overlay, merge preview, SPEED and ALTITUDE), never a `line-dasharray`. No direction chevron or flow
along it. A shorter join stays solid. Shows where the path is unknown without leaving empty space.

**Moving time** — elapsed time that counts as movement. Canonical gap gate in
`core/TrackSegments.kt`: `MAX_MOVING_GAP_MILLIS = 60_000L`, and
`movingTimeContributionMillis(delta)` returns the delta only when `0 <= delta <= 60 s`. Since 0.21 a
pair within that gate counts only while the smoothed geometry moved over it at
`SmoothedTotals.MOVING_SPEED_MPS = 0.3` or more (a point without Doppler speed falls back to the gap
gate alone), so a stop shorter than the auto-pause delay is not moving time; a **stop-edge pair** (one
end under 0.3 m/s smoothed, the other at `STOP_EDGE_MOVING_MPS = 2.0` or more, since 2026-10-15) counts
half its time, the start or stop lying inside it, half way on average. Defined once in
`stats/smoothing/SmoothedTotals.kt` (see **Smoothed totals**) — never reimplement it locally.

**Max-gap rule** — the 60-second cap above. A pause longer than that contributes zero to moving
time while still counting toward elapsed time.

**Auto-pause** — stop detection that suspends point storage while stationary and resumes on
movement. Switching the setting during a recording restarts the detector from the next fix
(`FixPipeline.autoPauseEnabled`, since 2026-11-08); switched off while paused, it records from the next fix and
releases none of the held fixes. On the pause edge the jitter stored while waiting out the delay is purged
(`recording/StationaryPurgeAnchor.kt`: never inside a segment the detector's anchor predates, never
before the last point the smoothed geometry shows moving, except a segment that never left its first point,
anchor included: every later point within twice the drift radius and no Doppler reading over 1 m/s and over
its own accuracy, purged back to that first point since 2026-10-21). `recording/AutoPauseDetector.kt`: drift radius `max(DEFAULT_DRIFT_THRESHOLD_METERS =
15.0, ADAPTIVE_ACCURACY_MULTIPLIER = 1.5 * accuracy)`, sustained
`DEFAULT_PAUSE_AFTER_MILLIS = 120_000L`; Doppler path `DOPPLER_STATIONARY_MPS = 0.5` /
`DOPPLER_RESUME_MPS = 1.0` over a median of `SPEED_WINDOW_SIZE = 5` speeds; before a pause, a re-anchor
needs `DOPPLER_RESUME_STREAK = 2` fixes over 1 m/s, 2 fixes in the band past the radius
(`DRIFT_RESUME_STREAK = 2`) or one past twice the radius. **Resume confirmation** (since 2026-10-15):
once paused, a resume needs a streak lasting `RESUME_CONFIRM_MILLIS` (8 s, 30 s since 2026-11-01), either at least
`PAUSED_DOPPLER_RESUME_STREAK = 3` consecutive fixes over 1 m/s, or consecutive fixes past the radius, none
reading a still Doppler (its own under 0.5 m/s, or the median), at least 2 of them past twice the radius: a
duration, so the same at every interval, longer than the provider's indoor glitches (2-3 fixes at 3 s). Since 2026-11-01
an exact-zero reading within `WALKING_DIP_MILLIS = 12_000L` of the streak's last counted fix neither counts nor breaks it,
and a Doppler resume also needs a **confirmed displacement** (`recording/RecentFixes.kt`): the fixes since its run began
moved past max(15 m, twice their median accuracy) at a median accuracy of `PAUSED_DOPPLER_MAX_ACCURACY_METERS = 20.0` or
better; before a pause a Doppler re-anchor needs the same displacement over `REANCHOR_WINDOW_MILLIS = 20_000L`.
**Uncertain Doppler reading** (since 2026-10-20): while paused, a fix whose speed is at or under its own
reported speed accuracy (`speedMps <= speedAccuracyMps`; unchanged when the accuracy is null). It does not
count toward the Doppler streak (nor break it), vetoes the drift streak within twice the radius like a still
reading, and past twice the radius still counts (until 2026-11-01 the drift streak then lasted 16 s).

**Departure** — the fixes received during an auto-pause from the last one still within the stop's
drift radius (`AutoPauseDetector.isWithinDriftRadius`) at or before the first fix of the streak that
confirmed the resume (`AutoPauseDetector.departureStartMillis`; for a Doppler resume, the first fix of its run
of readings over 1 m/s, uncertain ones included), up to the fix that confirms it.
`FixPipeline` holds back the last `MAX_HELD_FIXES = 600` paused fixes (120 until 2026-11-01; never released across a hole,
a held fix without speed never at the stop) and stores the departure first on
resume, in the new segment, so the trace leaves from the stop instead of starting at the confirming
fix (0.21.0 lost about 100 m there for a car pulling away at 7 s).

**Sanity ceiling** — `recording/TrackPointProcessor.kt`'s only accuracy test since 0.21:
`MAX_ACCURACY_METERS = 100f`, past which a fix is a cell-grade fallback and is not stored. Also not
stored: a duplicate or out-of-order timestamp, and a teleport (`isTeleport`: farther than 300 m and
faster than 70 m/s from the last stored point) that the next fix does not confirm
(`OUTLIER_RECOVERY_STREAK = 2`). 0.18.0's accuracy caps, warm-up cap, minimum-displacement gate and
stationary escape hatch are gone (ADR 0006).

**Fix pipeline** — `recording/FixPipeline.kt`, every per-fix decision of `RecordingService.handleFix`
as a pure class: live dot (`DisplayPositionGate`, for every delivered fix), sanity ceiling,
auto-pause, store (`TrackPointProcessor`), plus the purge boundary and the re-seed after it.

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

**Field log** (preprod only, ADR 0007) — `fieldlab/FieldLogSession.kt` over `FieldLogWriter`: one append-only NDJSON
file per trip (`noBackupFilesDir/fieldlog/<tripId>.ndjson`, format in `FieldLogRecords`) of every delivered fix with its
fate (`FixFateTracker.Fate`: stored, held, ceiling, duplicate, teleport), every recording-settings change with its
source, auto-pause events, purges, service lifecycle and battery. Not Room; read back by the owner-trip replay
(`FieldLogTrip`).

**Exit reasons** (preprod only, ADR 0007 addendum) — `fieldlab/ExitReasonCapture.kt`: at process start, one `exit` record per
earlier process death (`ApplicationExitInfo`, API 30+) in the global `fieldlog/exits.ndjson`.

**Crash capture** (preprod only, ADR 0007 addendum 2026-11-12) — `fieldlab/CrashCapture.kt`: the default
uncaught-exception handler; flushes the recording's field log, appends a `crash` record (stack trace, 8 KB) to
`fieldlog/exits.ndjson`, then chains to the previous handler.

**Recommended tracking settings** -- `data/settings/RecommendedTrackingSettings`: 3 s, auto-pause on, ultra precision
off. Single source of the fresh-install defaults and of the Settings > Recording "Restore recommended settings" button
(`SettingsViewModel.restoreRecommendedTrackingSettings`, which also turns the random settings mode off in preprod).
See ADR 0005 addendum 2026-11-12.

**Random settings mode** (preprod only, ADR 0007) — `fieldlab/RandomSettingsMode.kt`: the field-test switch that writes a
new combination of interval, ultra-precision and auto-pause (`RandomSettingsPlanner`, never the one in force) every 20
to 60 minutes through `SettingsRepository.setRecordingSettings`; its changes are logged with source `random`.

**`RecordingProbe`** — `recording/RecordingProbe.kt`, the recording service's only hooks for the field log; a no-op
(`NONE`) unless `BuildConfig.FIELD_LAB`.

**Recording snapshot / `RecordingState`** — `recording/RecordingContract.kt` and
`recording/RecordingState.kt`: a process-wide `MutableStateFlow<RecordingSnapshot>` (status,
tripId, distance, moving time, elapsed, top speed, last position, autoPaused). Plain singleton,
not a bound service, so the tile and the UI survive a service kill.

**Quick Settings tile** — `recording/TrackingTileService.kt`, a `TileService` bound through
`android.permission.BIND_QUICK_SETTINGS_TILE`. Tap toggles recording; its subtitle is
`MeasureFormatter.distancePrecise(...)`. Without fine-location permission it opens
`MainActivity` instead of toggling.

**Process-death recovery** — `RecordingControllerImpl.recoverOrphanTripIfAny()` (`recording/`),
launched from the controller's `init` after a 10 s grace (exposed as `orphanRecoveryJob` for tests),
once per process. It finds the `RECORDING` trip left in Room and finalizes it from the points already
on disk, unless a `RecordingService` is alive in the process (a `START_STICKY` restart, which resumes
the trip). There is no boot receiver: otherwise a process death **ends** the session.

**Orphan trip** — a trip still `RECORDING` while no `RecordingService` is alive in this process
(`ActiveTripLock.serviceAlive`), i.e. the state a process death leaves behind. Consumed by the
recovery above.

**`ActiveTripLock`** — `recording/ActiveTripLock.kt`, the in-process arbiter between the orphan
recovery, the controller's start/resume/stop and a restarted service's adoption of the `RECORDING`
trip: each check-then-act on that trip runs under its mutex.

**`PendingWrites`** — `recording/PendingWrites.kt`, the handle onto the tail of the service's
insert queue, so `stop()` never finalizes ahead of an in-flight point insert.

**Trip finalization** — `recording/TripFinalizer.kt`: recomputes distance and moving time
(**Smoothed totals** of the stored points) and flips the trip to `COMPLETED`.

**Metrics healer** — `data/trips/MetricsHealer.kt`, a one-shot repair pass over historical trips
(`CURRENT_HEAL_VERSION = 1`, gated by the DataStore key `metrics_heal_version`). Deliberately not
bumped in 0.21: existing trips keep their stored figures until an operation recomputes them.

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
`HEATMAP_POINT_THRESHOLD = 25_000` points (`ui/map/GlobalMapLoader.kt`, a stride over
`PackedPositions`); the global map's lines follow its **Level of detail**.

**Level of detail** — `ui/map/LevelOfDetail.kt`: which line the global map shows per trip. Every
trip has three **Rendered line** bands built once (`TripLevels`): COARSE 10 m (always shown,
`TripOverview`), MID 2 m from zoom 12, FINE 0.5 m from zoom 15, the finer two only for the trips
crossing the camera's visible area (grown by half) and within `SHOWN_DETAIL_BUDGET = 120_000`
vertices, held by the bounded `TripLevelsCache` and rebuilt from Room on a miss. **Trip span**
(`data/db/TripSpan.kt`): a trip's matching points summarised (count, first and last ts), the unit
the global map streams and caches.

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
unit setting. Per `<trkpt>` the writer adds an `<extensions>` block (last child, after `<ele>` and
`<time>`) only when a value is recorded: `gpxtpx:speed` (m/s) and `gpxtpx:course` (degrees) in the
Garmin TrackPointExtension v2 namespace, and `pt:accuracy` (horizontal accuracy, metres) in the
PersonalTrack namespace `https://personaltrack.local/gpx/1`. Accuracy is never `<hdop>` (unitless).
The same block carries, in that namespace and after `pt:accuracy`, `pt:verticalAccuracy` (metres),
`pt:speedAccuracy` (m/s) and `pt:provider` (escaped text, e.g. `fused`), each only when recorded.
The importer reads them back into `speedMps`, `bearingDeg` and `accuracyMeters`; absent ones stay null.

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
attributed per point-pair — each trip's stored totals spread over its fixes in proportion to their
raw pair distances and gaps, so the buckets add up to the trip list — trip count stays trip-level;
empty buckets are emitted so the chart has no holes (`StatsEngine.periodSeries`).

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

See ADR `AGENTS/adr/0005-tracking-precision-pipeline.md` (including what 0.20.0 superseded), ADR
`AGENTS/adr/0006-record-everything-robust-smoothing.md` (the 0.21 pipeline) and
`AGENTS/ARCHITECTURE.md`'s own "Tracking precision" section for the full picture; these entries are
the vocabulary only.

**Presented track vs raw track** — `stats/TrackPresenter` is the only place stored points are
transformed for display/export; `data/db/track_points` itself is never rewritten. "Raw" means the
stored fix. "Recorded" (`TrackPresenter.mslCorrected()`, `LiveTrack.recorded`) is the raw geometry
with sea-level altitudes: what every summary and the GPX export read. "Drawn"
(`TrackPresenter.present()`/`presentByTrip()`, `LiveTrack.drawn`) is that, smoothed by
`stats/smoothing/RobustTrackSmoother` when `SettingsRepository.smoothedTracksEnabled` is on: what a
map shows. Distance and moving time are neither: they are the **Smoothed totals**, whatever the
toggle says — a display preference never redefines a stored measurement.

**Robust smoother** — `stats/smoothing/RobustTrackSmoother.kt`: forward-backward
(Rauch-Tung-Striebel) smoothing of a 2D constant-velocity model per run (a run ends at a gap over
15 s, except a **stationary bridge**; a segment change within 15 s does not end it), positions weighted by their reported accuracy, the Doppler speed and
bearing as velocity measurements, process noise from the apparent regime (walk, cycle, drive).
`smooth(points)` for a whole trip, `smoothTail(points, fromIndex)` for the recent part with 60 s of
history; tuning in `SmoothingModel.kt`. In the walking regime, fixes closer than
`ERROR_CORRELATION_SECONDS` (3 s) are weighted as correlated (`RunInputs.correlationInflation`); under a second apart,
their Doppler vectors too (`RunInputs.velocityInflation`, since 2026-10-21; 1 at 1 Hz). Its
output carries the smoothed heading in `bearingDeg` (**Track curves**). Replaced 0.20's `TrackSmoother` (now only a test baseline,
`LegacyTrackSmoother`).

**Rendered line** — `map/RenderedLine.kt`: what a map hands MapLibre for a long trip line, the
presented points with their **Track curves**, then simplified within a tolerance in metres
(`map/LineSimplifier.kt`, Douglas-Peucker) under a vertex cap that raises the tolerance only when
exceeded; segment-change ends always kept. Trip detail and split/crop preview: 0.5 m, cap 16 000
(`renderedForDetail`); global map: 10 m, 2 m and 0.5 m bands (**Level of detail**). The SPEED/ALTITUDE counterpart is
`map/ColoredRuns.kt` (runs of similar value merged). Replaced the uniform stride (`TrackThinning`,
removed in 0.24.1).

**Track curves** — `map/TrackCurves.kt` over `stats/smoothing/HeadingCurves.kt`: the vertices
`continuousLineOf` (and each SPEED/ALTITUDE pair, `TrackCurves.between`) inserts between two drawn
points of one segment, or across a break of at most 15 s, so a bend is drawn as a cubic Hermite arc
leaving each point along its heading (`TrackRenderer.TrackPoint.bearingDeg`, the smoothed heading; the
raw view carries none), not as a chord; tangent `chord / cos^2(turn / 4)`, exact on a circular arc.
Guards: headings at both ends, one end at 2.5 m/s or more, headings on opposite sides of the chord, none
over 75 deg off it. The distance measures the same curve (**Smoothed totals**;
`DOCS/research/tracking-precision-2/improvement-loop.md`).

**Stationary bridge** — a gap over 15 s inside one segment that a run spans because the receiver
stood still across it: Doppler under 0.5 m/s at both ends, fixes within max(30 m, 3x the worse
accuracy) (`RobustTrackSmoother.startsNewRun`). Modelled as a 5 s still step with a zero-velocity
update held to 0.2 m/s at both ends (`RunInputs`, `SmoothingModel.STATIONARY_BRIDGE_*`). What lets a
stop the pre-0.21 recorder thinned to fixes 18-200 s apart collapse instead of drawing a cloud of jumps.

**Isolated far fix** — `stats/smoothing/IsolatedFixes.kt`: a run too short to smooth (1-2 fixes)
whose joins to the drawn points before and after both exceed max(100 m, 5x its accuracy) and twice the
straight line between those neighbours. Drawn on that line at its own time, weight minimal; stored,
exported and shown raw (smoothing off) unchanged. Without it the continuous line
(`continuousLineOf`) drew it as an out-and-back needle.

**Coarse fix** (since 2026-11-10) — `stats/smoothing/CoarseFixes.kt`: a fix without a speed reading whose accuracy is
at least 5x that of the nearest fix with a reading on each side (within 60 s), both of which read moving: a network fix
amid a GNSS drive. Its position carries the minimal weight in every smoothing pass (nominal variance divided by it), so
it is drawn where its neighbours put it; never applied without a moving GNSS fix on both sides.

**Fake bearing** (since 2026-10-21) — `stats/smoothing/FakeBearing.kt`: the fused provider's placeholder
bearing. A bearing chain opens on a fix without speed, on the first fix of a segment after another, or on the first
bearing after a fix without speed or bearing; when the opener reads within 0.5 deg of 90 (east), it and the next bearings
that stay within 10 deg of 90 are fake, for 30 s at most (since 2026-11-18; before, exactly 90.0 carried unchanged). The
field log gives these bearings an accuracy of 180 deg. The smoother reads such a fix as speed only; the stored bearing
stays as received. Per fix, by signature, unlike the broken bearing stream below.

**Broken bearing stream** — `stats/smoothing/BearingConsistency.kt`: a device whose bearings do not
measure the direction of travel (stuck at 0 like the emulator's `geo fix`, frozen, random). Each
bearing (one per 5 s at most) is checked against the bracket of two raw-position chord headings around
its fix; when a quarter of at least 5 tested ones are rejected over the smoothed window, every Doppler
vector there becomes a speed-only reading. A stream verdict, never per fix: on real phones a
disagreement is usually the positions' fault.

**IRLS (iteratively reweighted least squares)** — how the robust smoother tolerates outliers
without deleting any fix (`stats/smoothing/RobustReweighting.kt`): three passes, plain, then Huber
weights, then Cauchy weights, each from the previous pass's normalised residuals. A 30-80 m multipath
excursion ends with a weight near 0.1 instead of being rejected; a corrupted fix hundreds of metres
off whose neighbours agree starts at the minimum weight (`RunInputs`).

**Zero-velocity update (ZUPT)** — a Doppler speed near zero applied as a measurement that the
velocity is near zero (the speed-only constraint of `ConstantVelocityRts`), plus a stiffer model where
the previous pass found the receiver still: it pins a stop to the average of its fixes instead of
letting it wander with their noise, which is what keeps a stored stop from adding distance.

**Smoothed totals** — `stats/smoothing/SmoothedTotals.kt`, the one definition of a trip's distance
and moving time since 0.21 (`TripTotals`): every consecutive pair's plausible distance between
smoothed positions, along the **Track curves** arc where one is drawn — across a segment change when the hole lasted at
most 60 s, or as a **Hole chord** — and the moving time above. One per-pair rule (`SmoothedTotals.pairTotals`) for the
stored and the live figures. Used by `TripFinalizer`, `TripMetrics`, `HudAggregationCalculator`, and live by
`LiveSmoothedTotals` (pairs older than 60 s frozen into a running total, the tail re-smoothed on
every stored fix) inside `TrackPointProcessor`. `TripwiseSmoothing` smooths a list mixing several
trips once per trip, for the lines and the totals together.

**Hole chord** (since 2026-11-18, owner decision) — `stats/smoothing/HoleChords.kt`: a hole over 60 s crossed while
moving counts its straight line as distance and its duration as moving time (at most twice the chord over the faster
confident reading beside it, so a stop inside the hole counts none; the whole span after a **Frozen run**); the join
stays a **Dashed join**. Credited
when the chord over the span implies 0.5 m/s or more (and passes the 70 m/s plausibility gate), exceeds twice the hypot of
the two accuracies, the span lasts 30 minutes at most, it is not an **Interruption**, and one side shows the move (a
confident moving reading within 30 s, or a **Frozen run** before it). A stop with a gap in it (still on both sides, or a
chord of a few metres: every auto-pause join) counts nothing.

**Frozen run** (since 2026-11-18) — `HoleChords.Context.frozen`: fixes the fused provider froze while the car drove on,
the same position under exact-zero readings after a fix reading v, closer to it than any stop from v allows
(v^2 / 16 m, less the two accuracies; v less its speed accuracy). Its pairs rest; a **Hole chord** leaving it is measured
from the run's first fix (field trip 24: four minutes frozen after a 20.5 m/s fix).

**Interruption** (since 2026-11-18) — a `segment` step of two or more (`core/TrackSegments.kt`
`INTERRUPTION_SEGMENT_STEP`, `isInterruption`): the resume of a completed trip, a service restart on a trip already
recording (`TrackPointProcessor.seed(interrupted)`), a merge join. Never a **Hole chord**. Trips recorded before, GPX
imports and the owner-trip GPX replays number every break by one.

**Long stillness** — `RunInputs.longStill`: a run of at least 60 s (`LONG_STILL_MILLIS`) where the
Doppler reads still (`dopplerStill`) and the raw fixes drift under 30 m per 60 s. Inside it the smoother
applies a pure zero-velocity update (sigma 0.001 m/s) and a near-zero process noise (1e-5 m/s^2): the
stop collapses to one position instead of wandering with the fixes.

**Resting pair** — `SmoothedTotals.restingPairs`: a dense pair (2 s or less) whose Doppler reads under
0.28 m/s at both ends, inside a run of such pairs lasting 15 s or more. Contributes neither distance nor
moving time (a walker's Doppler dips to 0 for at most 11 s, so the run length separates a stop from a dip). Also
resting, whatever its interval: a step between two points of one long stillness
(`SmoothedTrack.longStillStep`), so a stop's sparse pairs count nothing in the live tail either. A fix without speed
inside a dense run neither breaks it nor starts one (since 2026-10-21).

**Position walk** (since 2026-10-21) — `stats/smoothing/PositionWalks.kt`: a window of at least 20 s and 5 fixes, one
segment, whose Doppler readings all read under 0.5 m/s (fewer than half of them exactly 0) while the raw fixes move on at
0.5-2.5 m/s, straight (chord at least 0.7 of the path), past twice their combined accuracy, without a step over 0.4 of the
chord or faster than 2.5 m/s. The positions then override the Doppler: its fixes are never **Doppler-still** nor part of a
**Long stillness**, their readings are no velocity measurement, and their pairs never rest. The fused provider walks its
fixes indoors at 0.6-1.1 m/s under a 0.06-0.15 m/s Doppler (the owner's indoor venue visits); an exact 0 is its own
standstill assertion, which the positions do not override (indoor sweeps of 25-90 m during a long indoor stay read 0 at every fix).

**Coherent walk** (since 2026-11-15) — `stats/smoothing/CoherentWalks.kt`: a short walk under the fused provider's
uncertain readings (exact zeros included), marked like a **Position walk**. A seed is a 10 s window (5 fixes or more) whose
fixes pass the position-walk position tests, whose readings all read under 0.5 m/s or within their speed accuracy, and half
of whose readings read 0.3 m/s or more under a speed accuracy of 2.5 m/s or better, with a real bearing within 45 deg of
the window's chord (the provider's velocity sees the move); a 20 s window passing the same position tests under such readings then joins when it follows a marked fix within
60 s (forward only). The positions alone cannot tell such a walk from this phone's indoor night drift (smooth 1-2 m steps
under the same exact zeros); the Doppler direction can.

**Fast position steps** (since 2026-11-01) — `PositionWalks.markFastSteps`: three or more consecutive steps, each longer
than 3x the accuracy of its two fixes (5 m or better), under still Doppler readings, each farther from the run's first fix.
Marked like a position walk (a drive away under a frozen still Doppler); `ProcessNoise` then takes the regime from the fixes'
speed.

**Coasting speed** (since 2026-11-01) — `stats/smoothing/CoastingSpeed.kt`: 120 s or more of confident Doppler readings
(at least 0.5 m/s, over their own speed accuracy) whose fixes stay within max(10 m, 1.5x their median accuracy) of their mean
while the speed integrates 5 times that extent. The mirror of a position walk: the readings become zero-velocity updates
(`RunInputs.coasting`) and the pairs rest. The fused provider coasted 20 minutes during a long indoor stay on the owner's 2026-10-30 night.

**Start jump** (since 2026-11-11) — `stats/smoothing/StartJumps.kt`: in the first 30 s of a segment that starts where
the previous one ended, after 5 or more fixes with a speed reading, a step whose two ends read a confident move, over
30 m and over the faster reading times the step plus the hypot of the two accuracies, which the following fixes do not
undo. The smoothing run is cut
there: each side is drawn at its own fixes and the step is a straight join, instead of the reweighting giving up the few
start fixes (a car's departure drawn from the road 60 m off).

**Still stop** (since 2026-11-09) — `stats/smoothing/StillStops.kt`: a quiet window (120 s or more of still readings,
under 0.5 m/s or within their own speed accuracy, fixes within max(15 m, 2x median accuracy) of their mean, lone outliers
excepted) or an asserted stop (60 s or more of **uncertain zeros**: exactly 0 under a speed accuracy of 1 m/s or more,
fixes without speed passed over, not travelling), never a position walk. Its fixes are a **Long stillness** whatever
their Doppler and drift, a gap of up to 60 s inside it never cuts the smoothing run, and its pairs rest: a phone lying
still counts nothing at any cadence, and a night's GNSS jumps vanish into the stop.

**Confirmed short stop** (since 2026-10-21) — `stats/smoothing/ShortStops.kt`: a run of still Doppler readings (under
0.28 m/s; fixes without speed passed over) bounded by a moving reading on each side at most 45 s apart, whose raw fixes on
either side lie closer than half what their Doppler speeds would cover over that span. Its pairs count no moving time
(distance unchanged), at any cadence and however short: a vehicle at a light reads exact zeros on frozen fixes. The
opposite case, a **Doppler dip the fixes cross** (the fused provider holds its position under exact zeros while the
receiver goes on, then catches up in one step), keeps its moving time: the positions show the travel.

**Fix without speed** — a stored fix whose `speedMps` is null: a fused 1 Hz extra (about 1 % of the fixes in
ultra-precision, 13 m accuracy) or a network fix indoors (17-52 m). Since 2026-10-21 it is passed over by the Doppler
stillness (`RunInputs.dopplerStill`: still when the nearest reading on each side is), by the resting run and the confirmed
short stop; a pair touching one is judged on the smoothed geometry whenever the trip carries a Doppler speed
(`SmoothedTotals.carriesDoppler`). A trip with no Doppler at all (imported GPX) keeps the gap rule.

**Geoid undulation / MSL vs ellipsoid** — `Location.altitude` (and the app's stored
`TrackPointEntity.altitude`) is a height above the WGS84 **ellipsoid**, not above mean sea level
(MSL) — the number every topographic map and hiking sign uses. The gap between the two, the geoid
undulation `N` (about +45 to +51 m over France), has no closed form: `stats/elevation/Geoid`
bilinearly interpolates a bundled EGM96 15-arc-minute grid (`res/raw/egm96_15min.bin`, built by
`scripts/gen_egm96_grid.py`) to convert one to the other (`Geoid.mslFromEllipsoid()`). Applied
unconditionally by `TrackPresenter.mslCorrected()`, in both states of the smoothing toggle, because
it corrects a systematic bias rather than smoothing anything.

**Live track / frozen prefix** — `stats/LiveTrack`, one presentation of the trip being recorded,
produced once for every live screen by `data/trips/LiveTrackFeed` (shared as
`AppContainer.liveTrack`) through `stats/LiveTrackPresenter`. The *frozen prefix* is the part of
its drawn line older than `LiveTrackPresenter.FREEZE_AGE_MILLIS` (60 s) relative to the newest point:
smoothed once, then never recomputed, so a line already on screen stops moving; only the *tail*
after it is re-smoothed (`RobustTrackSmoother.smoothTail`), at most every
`RESMOOTH_INTERVAL_MILLIS` (5 s). The recorder's live distance and moving time use the same 60 s
horizon (`LiveSmoothedTotals.FREEZE_AGE_MILLIS`) but do not depend on this feed.

## Cross-cutting

**Interrupted recording notice** - the pending `InterruptedRecordingNotice` (`recording/InterruptedRecording.kt`)
stored when orphan recovery finalizes a trip that was recording: trip id, time of its last point and an
`InterruptionCause` (CRASH, USER_CLOSED, SYSTEM, UPDATED, UNKNOWN, mapped from the process exit history). Shown once
by `InterruptedRecordingDialog` at the next app open, then cleared.

**Setup checklist** — the "Make recording reliable" card at the top of Settings
(`ui/settings/SettingsSetupCard.kt`). The pure model is `SetupChecklist.build` (`data/settings/SetupChecklist.kt`):
inputs are a `DetectedSetupState` (fine location, background location, notifications, battery-optimization
exemption, re-read on ON_RESUME), `Build.MANUFACTURER` and `Build.BRAND` (`ManufacturerFamily.from`, case-insensitive,
manufacturer first: XIAOMI = xiaomi/redmi/poco, SAMSUNG, HUAWEI = huawei/honor, OPPO = oppo/oneplus/realme,
VIVO = vivo/iqoo, STOCK_LIKE = google/motorola/nokia/hmd/sony/nothing/fairphone/asus, else GENERIC), the SDK and the
manual ticks (`SettingsRepository.setupManualDone`, a string set of `SetupStepId` names); output is the applicable
`SetupStep`s with a done flag. Manual steps per family (`SetupChecklist.manualSteps`): `LOCK_IN_RECENTS`,
`AUTOSTART` (autostart / auto launch / app launch list) and `OEM_BATTERY` (per-app background power screen) for
XIAOMI, OPPO and VIVO; lock and `OEM_BATTERY` for SAMSUNG; lock and `AUTOSTART` for HUAWEI; lock only for GENERIC;
none for STOCK_LIKE. Manual steps cannot be detected. Wording per family is mapped in `ui/settings/SetupSystem.kt`;
the best-effort OEM screens (unofficial components, unverified on devices) live in one table, `SetupIntents.OEM_TARGETS`
(`ui/settings/SetupIntents.kt`), each falling back to the app details screen. Fully done, the card collapses to an
"All set" row, never hidden.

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
