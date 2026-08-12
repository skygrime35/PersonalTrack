# ADR 0002 — DEM offline store: standalone SQLite + app-scoped OkHttp downloader, not `OfflineManager`

Date: 2026-08-12 · Status: accepted

## Context

3D terrain (`ui/terrain3d/Terrain3dScreen`, MapLibre GL JS's `setTerrain`) needs Terrarium DEM
raster tiles available offline, the same way the native base map already is via ADR 0001's
`OfflineManager` regions. An offline area can now have DEM (relief) content in addition to its
base map, orchestrated by `OfflineContentManager`.

## Decision

DEM tiles get their own store — `DemTileStore` (`map/dem/`, standalone SQLite,
`files/dem/dem_tiles.db`, WAL journal mode) — and their own downloader (`DemDownloader`, plain
OkHttp, bounded concurrency, per-tile retry). **Not** MapLibre's `OfflineManager`, even though it
already exists and already manages the base map's offline tiles.

## Rationale

- **Consumer isn't MapLibre Android.** The base map is drawn by the native MapLibre Android SDK,
  which is exactly what `OfflineManager` caches for. DEM tiles are consumed by MapLibre **GL JS**
  running inside a `WebView` (`Terrain3dScreen`), via a `shouldInterceptRequest` callback that
  needs synchronous, raw-bytes-by-(z,x,y) reads. `OfflineManager`'s tile store
  (`files/mbgl-offline.db`) is opaque outside the native SDK's own `OfflineRegion` APIs — there is
  no supported way to pull a specific tile's bytes back out of it for a WebView to serve.
- **Refcounting semantics differ from `OfflineManager`'s.** A DEM tile can be shared by several
  overlapping offline areas; `DemTileStore`'s `tile_owners` table makes that an explicit `NOT
  EXISTS` GC query (see its own KDoc), not an accident of SDK-internal region cascade behavior
  that isn't built for cross-region sharing at the individual-tile level in the first place.
  `OfflineAreaManager.reconcile()` already does per-region orphan/stale cleanup for the base map;
  the DEM side needed the equivalent, but shaped around raw tiles, not regions.
- **Backup boundary.** `BackupManager` zips the whole Room database file. DEM tiles are public,
  freely re-downloadable data that can run into the hundreds of MB across a few areas — bundling
  that into every user's backup would bloat it for content that costs nothing to refetch. Living
  under `files/dem/`, entirely outside Room, keeps it outside the backup's reach without needing
  per-table exclusion logic.

## Consequences

- Two independent tile stores now exist for offline content (`files/mbgl-offline.db` for the base
  map, `files/dem/dem_tiles.db` for DEM), coordinated at the application layer by
  `OfflineContentManager` rather than merged into one.
- `OfflineContentManager` is app-scoped (`SupervisorJob + Dispatchers.IO`), not tied to the
  offline-maps screen's `viewModelScope`: a DEM download (potentially minutes on a large area)
  keeps running after the user navigates away, same as the native region download already does via
  MapLibre's own background management. `reconcile()` repairs both stores against Room on next
  app start if the process was killed mid-download.
- A backup restored on another device (or after clearing `files/dem/`) has READY terrain rows with
  no tiles behind them; `reconcile()`'s DEM pass detects this (`ownedTileCount == 0`) and demotes
  them to FAILED rather than leaving a silently-broken READY state.
- If DEM tile volume ever justifies it, revisit a shared cache layer between the two stores — not
  attempted here, since the native SDK's store isn't opened to that end.
