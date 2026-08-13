# ADR 0003 — Corridor 3D prefetch: persistent chunk queue + two refcounted stores, not on-open downloads

Date: 2026-08-13 · Status: accepted

## Context

The True-3D screen (`ui/terrain3d/Terrain3dScreen`, ADR 0002) drapes MapLibre GL JS's `setTerrain`
over Terrarium DEM tiles and, once the vector base map joined it, OpenFreeMap vector tiles too.
Both used to stream from the network at the moment of the look: opening the screen over an
unfamiliar or slow connection meant staring at a flat placeholder while tiles trickled in, and nothing
was ever available fully offline. The feature request (validated with the user via brainstorm +
questions) was to prefetch relief and base-map content **along the corridor the user actually
travels** — including live, while a trip is recording — with an automatic mode gated on
connectivity, and a manual mode where missing areas render as a tappable placeholder grid instead
of downloading silently.

## Decision

- **Chunks aligned to XYZ tiles at a fixed grid zoom** (`ChunkSizeChoice` SMALL/MEDIUM/LARGE →
  z14/z13/z12), not arbitrary bounding boxes: reuses `TileMath`'s existing tile-range machinery and
  gives predictable, cacheable download units.
- **Corridor, not whole-region, coverage**: `CorridorChunks`, a pure points→chunk-set function
  (radius in meters, padding via `cos(lat)`, same antimeridian limitation as the rest of the tile
  math), turns a GPS fix or a full trip's points into the chunks within `corridorRadiusMeters`.
- **A persistent queue**, not a fire-and-forget download: Room `corridor_chunks`
  (`CorridorChunkEntity`, states `QUEUED → DOWNLOADING → READY/FAILED`, `lastTraversedTs`,
  `attempts`), so enqueue survives process death and a chunk already `READY` from an earlier trip is
  never re-downloaded, only re-stamped.
- **Two refcounted SQLite stores**, mirrors of each other: the pre-existing `DemTileStore` (ADR
  0002) and a new `VectorTileStore` (`map/vector/`), both keyed by an `areaId` offset into a
  disjoint id space (`CORRIDOR_AREA_ID_OFFSET`) so corridor ownership and classic offline-area
  ownership never collide despite sharing the same stores and Room's independent `autoIncrement`
  counters.
- **`CorridorPrefetchManager`**, app-scoped and constructed eagerly in `AppContainer` (same
  precedent as `RecordingControllerImpl`): feeds the queue from live GPS fixes and end-of-trip,
  drains it one chunk at a time gated by connectivity + download mode, throttles itself while a
  trip is actively recording, and evicts oldest-`lastTraversedTs` `READY` chunks against a storage
  cap.
- **Local desserte through a typed router**: `TerrainRequestRouter`'s `TerrainRoute` sealed
  interface classifies every WebView request; a miss on a local read returns `null` (network
  passthrough) and schedules an async, deduplicated fill — the WebView thread never blocks waiting
  on a download.

## Alternatives considered

- **Download on screen open** (the pre-0.4.0 behavior, kept as the non-corridor fallback via
  browse-time cache fill): rejected as the primary mechanism because it is exactly the slowness this
  feature exists to fix — the user is staring at the screen while the network catches up, every
  time, even for a route they've already traveled.
- **Reusing MapLibre's native `OfflineManager` tile store**: impossible for the same reason ADR 0002
  rejected it for DEM — the consumer here is MapLibre GL JS inside a `WebView`, not the native
  Android SDK, and `OfflineManager`'s tile store offers no supported way to pull a specific tile's
  raw bytes back out for a `shouldInterceptRequest` callback to serve. Extending that rejection to
  the vector side too kept both content kinds under one consistent, WebView-servable model
  (`VectorTileStore` as a deliberate mirror of `DemTileStore`) instead of splitting DEM and vector
  tiles across two different storage philosophies.
- **`WorkManager`** for the background drain: rejected in favor of the app-scoped
  `SupervisorJob + Dispatchers.IO` coroutine pattern already established by
  `OfflineContentManager` and `RecordingControllerImpl`. `WorkManager`'s deferred, batched,
  system-scheduled execution model fits a periodic sync; it fits poorly a queue that must react to
  GPS fixes in near-real time while a trip is recording and must stay strictly sequential (one
  chunk in flight, never a job map) so a killed process leaves at most one orphaned `DOWNLOADING`
  row for `reconcile()` to repair. The app-scoped in-process pattern this codebase already uses
  elsewhere was cheaper to reason about than introducing a second, differently-shaped background
  execution model for one feature.

## Consequences

- **Double-download is possible on a first, off-corridor look.** A vector tile browsed but never
  corridor-queued is opportunistically cached under a reserved pseudo-area (`BROWSE_FILL_AREA_ID =
  0`) by the WebView's own async cache-aside fill; if that same tile later falls inside an enqueued
  corridor chunk, the corridor download fetches it again under its own `areaId` rather than
  detecting and adopting the browse-fill copy. Accepted: the duplicate is bytes, not correctness,
  and the alternative (cross-attributing ownership between two different download paths) would
  complicate both stores' refcounting for a bandwidth cost that matters only on a slow connection
  the user is already avoiding by enabling AUTO/MANUAL prefetch in the first place.
- **Storage is plafonné, not unlimited**: `storageCapBytes` (default 10 GB) is enforced by evicting
  the oldest-`lastTraversedTs` `READY` chunk after every successful download, never touching classic
  offline areas (disjoint ownership, disjoint eviction policy). A user who travels widely will see
  older corridors silently evicted to make room for newer ones rather than the app growing without
  bound or refusing new downloads.
- **Corridor content is theme-independent**: both OpenFreeMap styles (`liberty`/`dark`) resolve to
  the same vector source, so `CorridorPrefetchManager` resolves one tile URL template
  (`MapStyles.LIGHT_STYLE_URL`) and a single download serves both 3D themes — switching theme never
  triggers a re-download.
- Two independent SQLite stores (`files/dem/dem_tiles.db`, `files/vector/vector_tiles.db`) now carry
  corridor-chunk ownership rows interleaved with classic-offline-area ownership rows, coordinated
  only by the shared `CORRIDOR_AREA_ID_OFFSET` convention rather than by separate tables or
  databases; a bug in either manager's reconcile-bound could in principle GC the other's rows; the
  offset and each manager's bounded `reconcile()` are the only guard, so any future manager touching
  either store's `tile_owners` table must keep that convention, not invent a third id space.
- `BROWSE_FILL_AREA_ID`'s own GC story (nothing currently evicts it) is an open point, not yet
  covered by the eviction policy above — flagged in `Terrain3dWebView.kt` as needing sign-off
  before it sees real traffic at scale.
