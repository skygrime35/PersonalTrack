# Architecture — living map

> Companion to `AGENTS.md`. This file describes *what we work on* (the real architecture), not
> *how we work* (that is `AGENTS.md`). Updated in the same commit as the code that changes it.

## Documentation map (`AGENTS/`)

| File | Load when |
|---|---|
| `AGENTS.md` (root) | Always — behaviour, guardrails, conventions, branches, vital commands |
| `AGENTS/ARCHITECTURE.md` | This file — packages, build variants, data flow, offline maps, 3D, accepted UX limitations |
| `AGENTS/COMMANDS.md` | You need the exact command: Gradle, scripts, pre-commit, containers, git |
| `AGENTS/DEPLOYMENT.md` | Touching the pipeline, the GitHub Releases, or installing preprod on the phone |
| `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md` | Promoting `develop` to `main` — every time, in full |
| `AGENTS/GLOSSARY.md` | Naming anything, or meeting an unfamiliar domain term |
| `AGENTS/errors/README.md` | Before debugging (search it) and after fixing (write the record) |
| `AGENTS/adr/README.md` | Making or revisiting a structural decision |
| `AGENTS/terrain3d-parked.md` | Anything about true 3D, corridor prefetch, or tag `terrain3d-v0.4.0` |
| `DOCS/research/tracking-precision/` | Reviewing the research behind ADR 0005 (dated snapshot from 2026-09-09, not maintained doc — `README.md` there is the synthesis, `research-*.md` the six source reports) |
| `DOCS/research/tracking-precision-2/` | Reviewing why 0.20.0 reverted most of ADR 0005 and why 0.21 records everything (ADR 0006) (dated snapshot, not maintained doc — `regression-audit.md` is the 0.19.2 vs 0.18.0 replay audit, `pipeline-0.21-evaluation.md` the 0.21 vs 0.20.0 replay, the other reports the second research round); also running the GNSS evaluation bench on real phone traces (`bench.md`: datasets, licences, metrics, baseline; code in `scripts/eval/` and `app/src/test/kotlin/com/personaltrack/eval/`) |
| `TODO.md`, `DOCS/IDEAS.md` (root) | Leaving debt behind, or recording a product idea |

## Packages (app/src/main/kotlin/com/personaltrack/)

| Package | Role | Key entry points |
|---|---|---|
| `recording/` | Foreground GPS service, Quick Settings tile, per-fix pipeline (live dot, auto-pause, store decision) | `RecordingService`, `TrackingTileService`, `RecordingControllerImpl`, `FixPipeline`, `TrackPointProcessor` |
| `data/db/` | Room schema: trips, track_points, waypoints, waypoint_media, offline_areas | `PersonalTrackDatabase`, `Daos.kt` |
| `data/gpx/`, `data/trips/`, `data/backup/` | GPX I/O, split/crop/rename ops, the shared live-trip feed, full backup zip (db + photos + videos) | `GpxWriter/Parser`, `TripOperations`, `LiveTrackFeed`, `BackupManager` |
| `map/` | MapLibre bootstrap, track rendering (traces/heatmap), offline areas | `TrackMap`, `TrackRenderer`, `OfflineAreaManager`, `PredefinedPacks` |
| `map/` (3D), `map/dem/` | Pitched camera + Terrarium DEM hillshade relief, toggled on GlobalMap and TripDetail | `Map3dSpec`, `HillshadeRenderer` |
| `ui/settings/` (setup) | Settings "Make recording reliable" checklist: detected permission and battery states, manual OEM steps persisted in DataStore (pure model in `data/settings/`, see GLOSSARY "Setup checklist") | `SetupChecklist`, `SettingsSetupCard`, `SetupIntents` |
| `stats/` | Pure engines: periods, records, rhythms, exploration grid, HUD aggregation, read-time track presentation (see § Tracking precision below) | `StatsEngine`, `ExplorationEngine`, `HudAggregationCalculator`, `TrackPresenter`, `LiveTrackPresenter` |
| `stats/smoothing/` | Robust read-time smoother and the distance/moving-time definition read off it | `RobustTrackSmoother`, `SmoothedTotals`, `LiveSmoothedTotals`, `TripwiseSmoothing` |
| `stats/elevation/` | EGM96 geoid: stored ellipsoid heights to mean sea level, behind `TrackPresenter` | `Geoid`, `GeoidFactory` |
| `fieldlab/`, `ui/fieldlab/` | Preprod-only field-test kit (see Build variants): random settings mode, field log, field export | `FieldLab`, `RandomSettingsMode`, `FieldLogSession`, `FieldLabZip` |
| `ui/<screen>/` | One package per bottom-nav tab, each exporting `<Name>Screen(container)` | wired in `MainActivity` |

Single Gradle module `:app`. `PersonalTrackApp.onCreate` runs `MapLibreInit.ensure` **before**
constructing `AppContainer` (`data/AppContainer.kt`, manual DI: database, settings, DAOs,
recording controller, offline managers, DEM store, metrics-heal job, `trackPresenter`, the shared
`liveTrack`) — MapLibre must be
bootstrapped before any map or `OfflineManager` use.

## Build variants

Three build types, no product flavors. All three are built from the same main source set; `preprod`
adds a small resource overlay (below).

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

**Preprod-only features (ADR 0007).** `BuildConfig.FIELD_LAB` is `true` in `preprod` only (`false` in `defaultConfig`,
so release and debug): the field-test kit in `fieldlab/` is built and reachable only then, and R8 strips it from release.
Entry points: `AppContainer.fieldLab` (null otherwise; builds `FieldLab`: the random settings mode, the log files, the
export archives), `RecordingProbe.create` (the recording service's hooks; `RecordingProbe.NONE` otherwise), Settings >
"Field test (preprod)" (`ui/fieldlab/FieldLabUi.kt`) and the trip detail's "export with field log" action.

- **Random settings mode** (`RandomSettingsMode`, `RandomSettingsPlanner`): when switched on, every 20 to 60 min
  (uniform) a new combination of interval (3/7/12 s), ultra-precision and auto-pause, never the one in force, written
  in one `SettingsRepository.setRecordingSettings` edit (the service reacts as to a user change). Due time persisted in
  the `field_lab` DataStore (wall clock); an app-scope coroutine sleeps at most 60 s at a time and every delivered fix
  re-checks it (`tick`), so CPU deep sleep cannot stretch it; a due time missed while the process was dead applies when
  it next runs.
- **Field log** (`FieldLogSession` over `FieldLogWriter`, format `FieldLogRecords`): while recording, NDJSON in
  `noBackupFilesDir/fieldlog/<tripId>.ndjson`: every delivered fix with every `Location` field and its fate
  (`FixFateTracker`: stored / held / ceiling / duplicate / teleport, plus released departure fixes; purges as their own
  records), every recording-settings change with its source (start / user / random), pause and resume, service
  lifecycle (create, start with the sticky flag, destroy, permission loss), location switch and availability, the build
  (version, sha) per session, battery every 5 min. Buffered, flushed every 30 s and on pause and destroy; 50 MB per trip
  (fix records dropped past it), 500 MB in total (oldest logs pruned). A logging failure never reaches the recorder.
- **Field export** (`FieldLabZip`): a trip as `trip.gpx` (the regular GPX export) + `fieldlog.ndjson` + `manifest.json`
  (build, device, Android version, settings at start and now), or every log at once, through the system save-as dialog.
  Read back by the owner-trip replay (`FieldLogTrip`, `AGENTS/COMMANDS.md`).

`BuildConfig.GIT_SHA` carries the short commit SHA, injected by `scripts/deploy.sh` through
`-PgitSha=...` and defaulting to `"unknown"` for local and IDE builds. It is not surfaced in the
UI — it exists for crash triage, and it is what the release notes of a pre-release quote.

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
`RecordingService` (foreground, type location) → every fused-location fix goes through
`FixPipeline` (live dot, 100 m sanity ceiling, `AutoPauseDetector`, then `TrackPointProcessor`,
which stores every fix and increments the segment on real holes) → points land in Room. UI screens
observe DAO Flows; nothing polls. `stop()` finalizes via `TripFinalizer` (smoothed distance and
moving time, `COMPLETED`).

`segment` on each point increments after every auto-pause or GPS gap (and at the resume or merge of
a trip). It drives distance and moving time across a hole, the smoother's runs (only past 15 s) and
the GPX `trkseg`s, not the drawing: after 0.21.0 every renderer draws one trip as one continuous
line, a straight join across each break (`map/TrackGeometry.kt` `continuousLineOf`; the SPEED/ALTITUDE
pair calculators keep the cross-segment pair too). A join over 60 s or 300 m is drawn dashed
(`DashedJoins`, `tripFeaturesOf`: features flagged `dashedJoin` whose geometry is the dashes themselves,
`DashedJoins.dashesOf`, drawn by a twin of each line layer, `map/DashedJoinLayers.kt`; no
`line-dasharray`, which drew nothing on the emulator's `-gpu swiftshader_indirect` GL path (no icon
or label either there; `swangle_indirect` draws all three); the direction chevrons and flow skip them). Different trips are never joined. Inside a segment (or
across a break of at most 15 s), a pair whose two points carry a heading (`TrackPoint.bearingDeg`: the
smoothed heading; the raw view drops every stored bearing, `TrackPresenter.straight`, and draws
straight lines) is drawn as a cubic Hermite curve, not a chord (`map/TrackCurves.kt` over the pure
`stats/smoothing/HeadingCurves.kt`, called by `continuousLineOf`; at least one end at 2.5 m/s, so
walking keeps chords): the point lists stay index-aligned. The SPEED/ALTITUDE pair layers draw the same
curves (`TrackCurves.between`), and the distance measures them (`SmoothedTotals`).

**Rendered line (point budgets without cut corners).** A long line is never thinned by a uniform
stride (it cut a real roundabout by 29 m, `AGENTS/errors/map/2026-10-14-stride-thinning-cut-corners.md`):
`map/RenderedLine.kt` adds the curves first, then simplifies the curved line within a tolerance in
metres (`map/LineSimplifier.kt`: iterative Douglas-Peucker, chunked every 1024 vertices so the worst
case stays linear), keeping both ends of every segment change (so dashed joins are judged on the same
pairs), and raises the tolerance by 1.5x only while the line exceeds its vertex cap. Its points carry no
heading, so the renderer's own `densify` leaves them alone. Uses: the trip detail and its split/crop
preview halves (`renderedForDetail`, 0.5 m, cap 16 000; each half keeps its end points, so the preview
ends on the recorded points either side of the cut), the global map's levels of detail
(`RenderedLine.bands`: 10 m, 2 m and 0.5 m per trip, cap 16 000 each, see below), and the SPEED/ALTITUDE pairs
above 15 000 (`map/ColoredRuns.kt`: runs of touching pairs whose values span a band merge into one piece, line
simplified at 0.5 m, band doubled until it fits). Only the HALO heatmap keeps a stride
(`PackedPositions.thinned`, one stride over the display filter's points to 25 000): it draws point density, which a
stride preserves.

**Global map: streamed load, levels of detail (2026-11-12).** `GlobalMapViewModel` never reads the display
filter's points at once (that held about 520 bytes per stored point at its peak and crashed 0.27.3 with an
`OutOfMemoryError` on the owner's 250 000 points, `AGENTS/errors/recording/2026-11-12-crash-loop-while-recording-0272.md`).
`TripDao.getTripSpans*` summarises the filter per trip (`TripSpan`: count, first and last ts), then `ui/map/GlobalMapLoader`
reads one trip at a time (`getPointsOfTripBetween`), cancellable between trips, and builds it once
(`TripLevels.build`: one `RobustTrackSmoother` run, the HUD `TripSummary` from the smoothed totals, the three line bands
packed in primitive arrays, `PackedLine`, and every drawn position as 1e-7 degree integers, `PackedPositions`). What
stays: per trip a `TripOverview` (summary and coarse line), the HALO points (25 000) and a least-recently-used
`TripLevelsCache` (24 MB, keyed by span and smoothing toggle) holding the finer bands and positions; a reload or a zoom
rebuilds from Room only what the cache no longer holds. Owner data (241 637 points): 4 MB kept, 34 MB peak (the
largest 60 000-point trip being built); five times that data: 15 MB. Levels of detail (`LevelOfDetail`, owner's design):
the camera at rest (`onCameraIdle`) picks 10 m below zoom 12, 2 m below 15, 0.5 m above, for the trips crossing the
visible area grown by half its size, within 120 000 shown vertices (one band coarser past it); every other trip keeps its
coarse line. The HUD and the 2 m lines are identical to the whole-history load's, the HALO points within 1 cm
(`GlobalMapMemoryProbeTest` on the owner's exports).
The live record screen draws every point (no budget).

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

ADR `0005-tracking-precision-pipeline.md` records the 0.19 programme and what 0.20.0 reverted; ADR
`0006-record-everything-robust-smoothing.md` the 0.21 pipeline (record every fix, robust read-time
smoothing, distance from the smoothed geometry). This section is the living map of what is in
place. Research: `DOCS/research/tracking-precision/` (the 0.19 plan) and
`DOCS/research/tracking-precision-2/` (the regression audit, the second research round, and the
0.21 evaluation).

**Recording stores every fix (ADR 0006).** `RecordingService` requests fused fixes exactly as
0.18.0 did (`PRIORITY_HIGH_ACCURACY`, the user interval, no batching; ultra-precision forces a 1 s
interval with an uncapped minimum interval and holds a partial wake lock) and hands each one to
`FixPipeline` (`recording/`, pure): the live dot first (`DisplayPositionGate`, so it never freezes),
then the sanity ceiling (`TrackPointProcessor.MAX_ACCURACY_METERS`, 100 m), then `AutoPauseDetector`
(fixes are held back while paused, the last `FixPipeline.MAX_HELD_FIXES`; on resume the departure,
from the last held fix still within the stop's drift radius, is stored before the resuming fix, so the
new segment starts where the user left), then `TrackPointProcessor`, which stores every remaining fix
except a duplicate timestamp and an unconfirmed teleport (over 300 m and 70 m/s). No accuracy cap,
warm-up cap, minimum-displacement gate or stationary escape hatch any more. A stored-to-stored gap
longer than 3x the effective interval starts a new segment (so every auto-pause does), and so does
the resume of a completed trip. On the pause edge the service purges the jitter stored since the
detector's anchor (`StationaryPurgeAnchor`: never inside a segment the anchor predates, never before
the last point the smoothed geometry shows moving unless the segment never left its first point, the anchor),
then re-seeds the processor off the main thread.
The Room v7 columns `speedAccuracyMps` and `bearingDeg` feed the smoother's Doppler measurement;
`verticalAccuracyMeters` and `provider` are stored for analysis; `pressureHpa` stays null.

**Distance and moving time are the smoothed geometry's.** `stats/smoothing/SmoothedTotals` is the one
definition: every consecutive pair's plausible distance between smoothed positions, along the drawn
curve where the map draws one (`HeadingCurves.lengthRatio`) (across a segment
change when the hole lasted at most 60 s), and a pair's dt up to 60 s as moving time when the
smoothed geometry moved at `MOVING_SPEED_MPS` (0.3 m/s) or more (plain gap rule for points without
Doppler speed). A longer hole crossed while moving counts its chord and its span (`HoleChords`, since 2026-11-18;
never an interruption: a resume, a service restart or a merge steps the segment by two, `INTERRUPTION_SEGMENT_STEP`). `TrackPointProcessor` keeps it live through `LiveSmoothedTotals` (pairs older than 60 s
frozen into a running total, the tail re-smoothed on every stored fix: a window's work, not the
trip's), `TripFinalizer` stores it at stop, `TripMetrics` recomputes it after split, crop, merge and
GPX import, `HudAggregationCalculator` aggregates it, and `StatsEngine` spreads each trip's stored
totals over time in proportion to its fixes. `MetricsHealer` is unchanged (version 1): existing
trips keep their stored figures until an operation recomputes them.

**Read side: raw fixes stay authoritative, every correction is read-time.** `TrackPresenter`
(`stats/`, `AppContainer.trackPresenter`, the grid parsed on first use off the main thread) composes
two transformations: `mslCorrected` (EGM96 `Geoid`: ellipsoid height to mean sea level, about -45 m
over France, geometry untouched) always, then `RobustTrackSmoother` (`stats/smoothing/`: constant-
velocity RTS per run, accuracy-weighted positions, Doppler speed and bearing as velocity measurements,
a zero-velocity update at standstill, IRLS passes with Huber then Cauchy weights, walking fixes
denser than 3 s weighted as correlated, the smoothed heading written into each drawn point's
`bearingDeg` for `map/TrackCurves`; a run ends at a gap over 15 s unless the Doppler says the
receiver stood still across it, never at a shorter segment break, and a 1-2 fix run far off its
neighbours' line is drawn on it, `IsolatedFixes`) for what a map
draws when `SettingsRepository.smoothedTracksEnabled` (default `true`) is on. Off, the map draws the
stored fixes: every delivered fix, noise included. Figures (`TripSummaryCalculator`,
`HudAggregationCalculator`, 3 m ascent/descent hysteresis over +-45 s averaged altitudes, top speed as a 3-sample median peak) and the GPX export read `mslCorrected`
output — recorded geometry, sea-level altitudes — plus the stored smoothed totals, so the toggle never
moves a number. Consumers: `HistoryViewModel` (trip detail and merge preview drawn; export recorded),
`GlobalMapViewModel` (historical lines and the HUD totals from one per-trip smoothing per trip build,
memoized by `TripLevelsCache` so only changed trips are rebuilt, see the streamed load above), `StatsViewModel` (session card only).

**The live trip: one shared, incremental producer.** `AppContainer.liveTrack` is
`LiveTrackFeed.observe()` (`data/trips/`) shared with `stateIn(WhileSubscribed(5 s))`: it follows
the trip that is `RECORDING` in Room, throttles its points to one update per second (the first input
of a collection at once, never held back a period like a `sample`) and runs them through one
`LiveTrackPresenter` (`stats/`), emitting `LiveTrack(tripId, recorded, drawn)`. A smoothed point at
least `FREEZE_AGE_MILLIS` (60 s) older than the newest point is frozen and never recomputed; only the
tail is re-smoothed (`RobustTrackSmoother.smoothTail`, which re-runs 60 s, at least 10 points, of
frozen history first so the tail joins the frozen line within 1 m of a one-shot smoothing), at most
once per `RESMOOTH_INTERVAL_MILLIS` (5 s), new points being appended unsmoothed in between; a purged
suffix truncates and re-smooths at once. The live dot is the raw fix.

**Coming back to a running recording.** The presenter belongs to the feed, not to a collection: when
the feed restarts after its stop timeout, the frozen prefix is still there and the catch-up
re-smooths only what was recorded meanwhile plus the unfrozen minute (no O(trip) work before the
first frame). That state (the trip's rows and presented copies, about twice what the last `LiveTrack` holds, a
few MB for 8 h at 1 s) stays in memory while the feed is stopped and goes with the first presentation
that sees the trip ended. What stays O(trip) is Room's own query of every point, on a
restart as on every insert (`TripDao.observePoints`, TODO §4). Meanwhile a returning subscriber gets the `StateFlow`'s last value at once, so the screen
draws the last track it had, then the catch-up. The record screen's upload throttle
(`map/LiveRenderGate`, 5 s) only throttles growth (`reachMs`, the newest fix's time): a catch-up
reaching a whole window of recording past the drawn track, and a re-presentation of the drawn span
(the smoothed twin of a preview, a toggle, a purge), draw at once; without that rule the catch-up
waited out the window the cached draw had just armed (the 5 to 8 s "trace appears late" of 0.25.7,
`AGENTS/errors/map/2026-10-21-live-trace-late-on-reopen.md`). When the pending smoothing is long
(`LiveTrackPresenter.PREVIEW_MIN_POINTS`, 2000 points: the first presentation of a long trip, a cold
start mid-recording), the feed emits the straight track first (`LiveTrackPresenter.preview`) and the
smoothed one when ready. `MainActivity` parses the EGM96 grid off the main thread at start
(`AppContainer.warmUpTrackPresenter`).
`RecordViewModel` (drawn points and its live summary, both `WhileSubscribed`), `GlobalMapViewModel`
(`liveState`, collected once) and `StatsViewModel` (session card) share it; the two ViewModels whose
state is written by an `init` collector pull it only while their screen observes that state
(`ui/common/whileObserved`), so with no live screen visible the feed, its Room subscriptions and the
presentation all stop. The recorder's own live figures (`LiveSmoothedTotals`) do not depend on it.

## Process-death model

If the app process dies mid-recording, the trip stays `RECORDING` in Room with all
points already persisted. On next `AppContainer` init, `recoverOrphanTripIfAny()`
finalizes it from disk (validated live in the emulator proof session), once per process, after a
10 s grace (`RecordingControllerImpl.ORPHAN_RECOVERY_GRACE_MILLIS`; a start or resume inside it
recovers at once). A process death ends the session unless Android restarts the service.

`RecordingService` is `START_STICKY`: a sticky restart creates the process (`Application.onCreate`,
hence the recovery's launch, runs before the service's `onCreate`) and the restarted service adopts
the `RECORDING` trip and keeps recording into it. `ActiveTripLock` (`recording/`) is the single
arbiter: a trip is an orphan exactly when no `RecordingService` is alive in this process
(`serviceAlive`, process memory, dies with the owner); the recovery checks it and finalizes under
the lock, the service reads the trip it adopts under the same lock, so the trip is either resumed or
finalized, never both. The grace lets the service come first. Two writes are conditional on the trip
still being `RECORDING`, each in one Room transaction: `TripDao.insertPointIfRecording` (every stored
fix; a refusal stops the service, `stopForEndedTrip`) and `TripDao.completeRecordingTrip` (stop and
recovery: a point lands either before the finalization, counted, or after it, refused). A user stop
during the restart finalizes under the lock, and the service publishes its adoption only while the
trip is still `RECORDING` (`ActiveTripLock.runIfStillRecording`), so no ghost RECORDING snapshot.

When the recovery finalizes a trip it reports it through `RecordingControllerImpl`'s `onOrphanFinalized`
callback (never on a clean stop). `AppContainer` answers by storing an `InterruptedRecordingNotice`
(trip id, last point time, `InterruptionCause`) in DataStore (`SettingsRepository.interruptedRecording`).
The cause is the most recent `getHistoricalProcessExitReasons` entry (API 30+, `ProcessExits`) newer than
the last point, mapped by the pure `InterruptionCauses.from` (all builds; independent of the field lab).
`AppShell` shows `InterruptedRecordingDialog` while a notice is pending; dismissing, or opening the setup
checklist from it, clears the notice.

On such a restart, `FixPipeline.resumeAfterRestart` starts the auto-pause detector paused, anchored at the trip's last stored point, when the first fix comes 120 s or more
after it (not on a user's resume): a fresh detector would store two minutes of jitter at the stop and leave a
phantom segment of a few points (the probable cause of a 4-fix segment on the owner's 2026-10-19 trip).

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

## Known, accepted UX limitations

Owner-accepted; `AGENTS.md` forbids re-flagging them in audits.

- **MapLibre content is invisible to TalkBack** (tracks, waypoint pins, chevrons render as native
  GL layers with no accessibility nodes). Structural to MapLibre; waypoints stay reachable through
  the History/TripDetail lists. A map-side fallback would be a feature, not a fix.
- **Default waypoint pin colors are theme-invariant** (`WaypointPinBitmaps` rasterizes fixed slate
  tones): dataviz choice so pins read on light, dark and satellite base maps alike.
- **No tablet/expanded-width adaptation** (no NavigationRail/WindowSizeClass): deliberate for this
  single-user, phone-first app.
- **Bottom bar stays visible on stacked screens** (History/Stats/OfflineMaps keep the Settings tab
  highlighted): owner's quick-access choice over strict M3 top-level-only.
