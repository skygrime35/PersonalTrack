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
`container.demTileStore::tileBytes` at the real call site (`Terrain3dScreen`) — falling through to
`DemTileDiskCache` and then the real network on a miss. Style JSON, TileJSON, vector tiles, glyphs
and sprites are served the same way from `container.vectorTileStore` (see Corridor 3D prefetch
below); if the OpenFreeMap style itself is unreachable, `app.js` falls back to a bundled minimal
style so the screen still renders terrain and track offline. This screen and the pitched-hillshade
`TrackMap` mode are mutually exclusive: never compose both at once, since only one GL engine may
own the screen at a time.

## Corridor 3D prefetch

The True-3D screen above used to stream everything from the network at the moment of the look
(DEM tiles, later the vector base map too). `CorridorPrefetchManager` (`map/corridor/`, app-scoped,
constructed eagerly in `AppContainer` next to `recordingController` — a lazy property would only
ever run once some screen touched it, defeating "fed in real time while recording") prefetches both
kinds of content ahead of the look, along a corridor around the tracks the user actually travels.

**Flow**: `RecordingControllerImpl.state` (live GPS fixes while RECORDING, in AUTO mode) and the
RECORDING→IDLE transition (whole-trip safety net) feed `CorridorChunks` — a pure points→chunks
function, mirroring `TileMath`/`Geo`'s no-Android-import family — which turns a point or a trip's
points into the set of grid tiles (fixed zoom per `ChunkSizeChoice`: z14/z13/z12) within
`corridorRadiusMeters` of them. Each chunk is idempotently upserted into Room's `corridor_chunks`
table (`CorridorChunkEntity`, states `QUEUED → DOWNLOADING → READY/FAILED`); a re-traversal of an
already-READY chunk only touches its `lastTraversedTs`, never re-downloads it. A single sequential
drain loop — gated by `combine(ConnectivityMonitor.isAllowed(downloadConnection),
terrain3dDownloadMode) { allowed, mode -> allowed && mode != ASK }` — pulls one QUEUED/FAILED chunk
at a time and downloads its DEM (z0..`corridorDemMaxZoom`, default 12, settings-adjustable 10..14)
and vector (z0..14, fixed) content in parallel, throttled to one chunk plus a 5 s cooldown while a
trip is actively RECORDING (battery arbitrage). The manual entry points — `enqueueChunk` (tap in the
placeholder grid) and `enqueueAllExistingTrips` (settings "download everything" button, and
auto-triggered on every ASK/MANUAL→AUTO transition) — feed the exact same queue and drain, so live
tracking, backfill and manual taps are indistinguishable once a chunk is enqueued.

Each chunk's tiles land in two refcounted SQLite stores, mirrors of each other: `DemTileStore`
(`map/dem/`, pre-existing, shared with classic offline areas) and the new `VectorTileStore`
(`map/vector/`, `files/vector/vector_tiles.db`, WAL, plus a `meta` table caching the
TileJSON-resolved vector tile URL template). **Vector tile bytes are always stored already
decompressed** — gzip transport decoding is `VectorTileDownloader`'s job at fetch time, never the
store's — so a WebView read never has to inflate on the hot path. Both stores' `tile_owners` tables
are keyed by an `areaId: Long`; since `OfflineAreaEntity.id` and `CorridorChunkEntity.id` are two
Room tables with independent `autoIncrement` counters, their raw ids collide. `corridorAreaId(id) =
CORRIDOR_AREA_ID_OFFSET + id` (offset `1_000_000_000_000L`) keeps corridor ownership in a disjoint
id space: `CorridorPrefetchManager.reconcile()` only GCs owned ids `>= CORRIDOR_AREA_ID_OFFSET`,
and `OfflineContentManager.reconcile()`'s own orphan GC is symmetrically bounded to ids below it —
each manager only ever touches its own half of the shared stores. Storage is capped
(`storageCapBytes`, default 10 GB): every successful download evicts the oldest-`lastTraversedTs`
READY chunk until back under the cap; classic offline areas are never evicted this way (disjoint
ownership).

The 3D WebView serves this content locally through `TerrainRequestRouter` (`ui/terrain3d/`), a pure
`sealed interface TerrainRoute` classifying every request the page makes into typed routes
(`Asset`, `DemTile`, `TrackData`, `ChunkManifest`, `StyleJson`, `TileJson`, `VectorTile`, `Glyph`,
`Sprite`, residual `AllowNetwork`, `Block`) — this classification, not
`network_security_config.xml` (which cannot allow-list individual https endpoints), is the
mechanical enforcement of the "no network calls except map-tile traffic" guardrail for this screen.
`Terrain3dWebViewClient.shouldInterceptRequest` reads synchronously from the stores and returns
`null` (falls through to the real network) on a miss — **it never blocks**: a miss triggers an
async, deduplicated background fill instead of waiting for one. Manual mode renders a discrete
placeholder grid (also shown, informationally, in AUTO) from a `/data/chunks.geojson` manifest
built by `ChunkManifestGeoJson` (pure, mirrors `TerrainGeoJson`'s route/builder split): one polygon
feature per known chunk plus, in MANUAL only, one `MISSING` feature per not-yet-enqueued candidate
cell near the visible track. **`areaId` 0 (`BROWSE_FILL_AREA_ID`) is reserved in the stores for
opportunistic browse-time cache fills** — a vector tile the user simply panned/zoomed near, filled
async on a cache miss without ever being corridor-queued, gets attributed to this pseudo-area
because it can't honestly claim ownership under a real corridor (`corridorAreaId`, offset-based) or
offline-area id; nothing currently evicts `BROWSE_FILL_AREA_ID`, an open point flagged in
`Terrain3dWebView.kt`. A tap on a MISSING manifest cell bridges to Kotlin via
`onChunkDownloadRequested(chunkKey)`
(deliberately not `onChunkTapped`/similar — the name states what it triggers, not the gesture, to
avoid a JS↔Kotlin naming loop), which calls `enqueueChunk`; corridor-state changes push back to the
page via a throttled `evaluateJavascript("terrainChunksUpdated()")`, and freshly-READY tiles are
picked up on the next `createMap()` reconstruction, which preserves the camera.

Corridor content is theme-independent (`AppContainer` resolves the vector tile template once, off
`MapStyles.LIGHT_STYLE_URL` — both OpenFreeMap styles share one vector source), so a single
download serves both the light and dark 3D themes.

Key files: `map/corridor/CorridorPrefetchManager.kt`, `map/CorridorChunks.kt`,
`map/vector/VectorTileStore.kt`, `map/vector/VectorTileDownloader.kt`, `data/db/Entities.kt`
(`CorridorChunkEntity`), `data/db/Daos.kt` (`CorridorChunkDao`), `ui/terrain3d/TerrainRequestRouter.kt`,
`ui/terrain3d/ChunkManifestGeoJson.kt`, `ui/terrain3d/Terrain3dWebView.kt`, `map/ConnectivityMonitor.kt`,
`data/settings/SettingsRepository.kt` (download mode/connection/radius/chunk-size/quality/cap
settings), `data/AppContainer.kt` (eager wiring). See ADR 0003 for why this shape (persistent queue
+ two refcounted stores + app-scoped manager) instead of the alternatives considered.
