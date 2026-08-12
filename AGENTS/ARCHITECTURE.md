# Architecture — living map

## Packages (app/src/main/kotlin/com/personaltrack/)

| Package | Role | Key entry points |
|---|---|---|
| `recording/` | Foreground GPS service, Quick Settings tile, auto-pause | `RecordingService`, `TrackingTileService`, `RecordingControllerImpl` |
| `data/db/` | Room schema: trips, track_points, waypoints, offline_areas | `PersonalTrackDatabase`, `Daos.kt` |
| `data/gpx/`, `data/trips/`, `data/backup/` | GPX I/O, split/crop/rename ops, full backup zip | `GpxWriter/Parser`, `TripOperations`, `BackupManager` |
| `map/` | MapLibre bootstrap, track rendering (traces/heatmap), offline areas | `TrackMap`, `TrackRenderer`, `OfflineAreaManager`, `PredefinedPacks` |
| `map/` (3D) | Pitched camera + Terrarium DEM hillshade relief, toggled on GlobalMap and TripDetail | `Map3dSpec`, `HillshadeRenderer` |
| `stats/` | Pure engines: periods, records, rhythms, exploration grid | `StatsEngine`, `ExplorationEngine` |
| `ui/<screen>/` | One package per bottom-nav tab, each exporting `<Name>Screen(container)` | wired in `MainActivity` |

## Data flow

Tile tap → `RecordingControllerImpl.start()` → inserts a `RECORDING` trip → starts
`RecordingService` (foreground, type location) → fused-location fixes pass through
`TrackPointProcessor` (accuracy filter, segment increments on gaps) and
`AutoPauseDetector` → points land in Room. UI screens observe DAO Flows; nothing
polls. `stop()` finalizes via `TripFinalizer` (distance, moving time, `COMPLETED`).

`segment` on each point increments after every auto-pause or GPS gap: renderers draw a
MultiLineString per segment and never a straight line across a hole.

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

### True-3D screen

`ui/terrain3d/Terrain3dScreen` is a separate, fullscreen surface from the pitched-hillshade mode
above: a real `setTerrain` extrusion rendered by MapLibre GL JS 6.3.0, vendored (not CDN-loaded)
under `assets/terrain3d/` and hosted in a `WebView` (`Terrain3dWebView`). Every request the page
makes — its own bundled assets, the track payload, DEM tiles, OpenFreeMap vector tiles — is
classified by `TerrainRequestRouter`, a pure/JUnit-tested `sealed interface TerrainRoute`
(`Asset | DemTile | TrackData | AllowNetwork | Block`); that classification, not an Android
`network_security_config.xml` (which cannot allow-list individual https:// endpoints), is this
screen's enforcement of the "no network calls except map-tile traffic" guardrail. The track itself
is served from a `TerrainGeoJson` payload (pure Kotlin, no altitude — GL JS derives height from the
DEM it drapes the line over) intercepted at `/data/track.geojson`; DEM tiles are intercepted at
the real Terrarium S3 host and answered from a `demTileBytes: (z, x, y) -> ByteArray?` lambda —
`null` falls through to the real network. `DemTileStore` (see Offline maps above) isn't wired to
this screen yet, so current call sites still pass a lambda that always returns `null` (a future
chantier connects it); if
the OpenFreeMap style itself is unreachable, `app.js` falls back to a bundled minimal style so the
screen still renders terrain and track offline. This screen and the pitched-hillshade `TrackMap`
mode are mutually exclusive: never compose both at once, since only one GL engine may own the
screen at a time.
