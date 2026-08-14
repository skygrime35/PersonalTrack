# True-3D terrain screen + corridor downloads — PARKED (removed in 0.4.1)

Status: **removed from the app in 0.4.1** at the owner's request ("works too poorly for now"),
after shipping in 0.3.0–0.4.0. This document exists so reinstatement starts from the complete
0.4.0 state and its lessons, not from zero.

## Where the code lives

- Git tag **`terrain3d-v0.4.0`** = the last commit containing the complete, working feature
  (quality loop green, emulator-validated). `git diff terrain3d-v0.4.0..<removal-commit>` shows
  exactly what was removed; `git checkout terrain3d-v0.4.0 -- <path>` resurrects any file.
- The removal commit(s) immediately after the tag are the reverse map of every integration point.

## What the feature was

1. **True-3D screen** (`ui/terrain3d/`, `assets/terrain3d/`): a WebView hosting vendored MapLibre
   GL JS 6.3.0 (ESM, 3 chunks + css) rendering real 3D terrain (`setTerrain` on Terrarium DEM),
   the altitude-colored track draped on it, opened from the Map tab and trip detail via the
   actions menu. Native-side: `Terrain3dScreen` (Compose state machine LOADING/READY/ERROR/
   WEBVIEW_UNAVAILABLE + first-access dialog + diagnostic overlay), `Terrain3dWebView` (settings,
   JS bridge, request interception), `TerrainRequestRouter` (pure, fully tested URL routing),
   `TerrainGeoJson`/`ChunkManifestGeoJson`/`AltitudeColorScale` (pure serializers), `DemTileDiskCache`.
2. **Corridor chunk downloads** (0.4.0): tile-grid chunks (z13 default) auto-downloaded ±1 km
   along tracks (live while recording + on trip completion + history backfill), or manually via a
   tappable placeholder grid in the 3D view. Engine: `map/corridor/CorridorPrefetchManager`
   (eager app-scoped; persistent Room queue `corridor_chunks`, connectivity/mode-gated drain,
   `lastTraversedTs` eviction under a configurable cap), `map/CorridorChunks` (pure corridor→
   chunks math), `map/vector/VectorTileStore|Downloader` (refcounted SQLite mirror of the DEM
   pair, + `meta` kv for the resolved TileJSON template), `map/ConnectivityMonitor`, six
   DataStore settings (mode ASK/AUTO/MANUAL, wifi-only/any, radius, chunk size, relief quality
   10..14, storage cap), a full Settings section with an Advanced block, and typed router routes
   serving style JSON / TileJSON / vector tiles / glyphs / sprites to the WebView from local
   stores (never blocking, async cache-aside fills).

## Why it was parked

Field experience on the owner's device (Android 16, WebView Chrome 150) stayed poor despite the
engineering below: slow first loads (network-bound DEM+vector streaming; the corridor system was
the fix but arrived last), and a long tail of device-specific fragility. Each individual bug was
found and fixed — the accumulated UX never became good enough to keep.

## THE HARD-WON LESSONS (do not relearn these)

1. **Dedicated-worker script fetches bypass `shouldInterceptRequest`.** MapLibre GL JS spawns
   module workers; their script URL on the synthetic `appassets.androidplatform.net` host hits
   real DNS and dies silently — nothing renders while `map.on("load")`/onMapReady still fire.
   Fix: fetch worker+shared chunk from the page (interception works there), patch the import
   specifier, feed a blob URL to `maplibregl.setWorkerUrl()`. Probe strategies at first run,
   cache the winner in localStorage (probes cost ≥900 ms each).
2. **`loadUrl` on a detached WebView freezes %/vh heights at 0.** Compose attaches the WebView
   after `create()` has loaded the page; Blink never re-resolves percentage heights. The map
   container was 0×0 for four releases. Fix: `syncViewportSize()` sets explicit pixel sizes from
   `window.innerWidth/Height` (kept fresh on resize).
3. **The first composited frame after an instant camera set never reaches the screen** on this
   WebView; a sustained animated transition (600 ms fitBounds) does. Also: `gl.readPixels`
   proves *painting*, `Page.captureScreenshot`/`adb screencap` prove *display* — validating the
   wrong layer cost several "fixed but not fixed" releases. Always validate with screencap.
4. **Never block in `shouldInterceptRequest`.** A synchronous OkHttp fetch there (10 s timeout ×
   burst of tiles on mobile network) starves the small shared interceptor thread pool: assets,
   style, everything queues, the screen dies. Local reads only; fill caches asynchronously
   (deduped `enqueue`), return `null` to let the WebView network the miss.
5. **JS-bridge callback properties must not share names with the `@JavascriptInterface` methods.**
   Kotlin resolves a bare `name(args)` call inside the class to the member FUNCTION (beats a
   same-name property's invoke convention) → the bridge method self-reposts forever, silently.
   This muted onError and diagnostics for a full release.
6. **WebGL context loss under memory pressure blanks the canvas without any error.** Listen for
   `webglcontextlost/restored`, rebuild the map from cached style/track/bounds (camera preserved,
   bounded rebuild counter). The watchdog that detects a dead worker pool must re-check 3× on the
   LIVE map reference and never show its full-screen panel after a rebuild (false alarms covered
   a working map), and the panel must be dismissible.
7. **Per-tile simplification erases 2-point mini-features at low zoom** (altitude-colored track =
   pairs). Same bug and same cure as the native SPEED layer: geojson source `tolerance: 0`,
   `buffer: 16`, tiling `maxzoom: 14`.
8. **OpenFreeMap facts (verified live):** glyphs are on `tiles.openfreemap.org/fonts/…` (the
   `glyphs.` subdomain does not resolve); the vector tile template embeds a volatile snapshot
   segment (`/planet/20260802_…/{z}/{x}/{y}.pbf`) — wildcard it; liberty and dark share sprites
   and glyphs (only the two style JSONs are per-theme); vector tiles/glyphs arrive gzipped —
   decompress at storage (3-arg WebResourceResponse everywhere, no gzip headers).
9. **Two independent AUTOINCREMENT id spaces must not share a refcount store.** `offline_areas`
   and `corridor_chunks` ids both own tiles in `DemTileStore`/`VectorTileStore` — corridor ids
   are offset by `CORRIDOR_AREA_ID_OFFSET = 1e12`, both GC loops bounded to their half, id `0L`
   reserved for browse-time opportunistic fills (never GC'd).
10. **Cross-language contracts (Kotlin manifest ↔ app.js) drift silently.** `chunkKey/status` vs
    `key/state` shipped once: grid invisible, taps dead, zero errors anywhere. Only emulator E2E
    caught it. Contract literals are documented at both write sites — keep them paired.

## What was kept in 0.4.1 (still in the app, reusable)

- Native 3D mode on the classic maps (camera pitch + `HillshadeRenderer` DEM hillshade) — untouched.
- `map/dem/` entirely: `DemTileStore` (offline areas' terrain), `DemDownloader` incl. the
  general `downloadTiles(areaId, tiles)` non-throwing API, `DemSpec`, fetchers.
- Offline areas UI with per-content (base map / terrain) selection, progress, retry.
- `TileMath` incl. `tileBounds` (half-open), `Geo.boundsAround`, `TrackRenderer.TrackPoint.altitude`.
- Room stays at the removal-time version with `corridor_chunks` dropped by migration — DO NOT
  reuse version numbers when reinstating; add a new migration recreating the table.

## Reinstatement runbook

1. `git show terrain3d-v0.4.0 --stat` for the full inventory; restore `ui/terrain3d/`,
   `assets/terrain3d/`, `map/corridor/`, `map/vector/`, `map/ConnectivityMonitor.kt`,
   `map/TerrainGeoJson.kt` and tests via `git checkout terrain3d-v0.4.0 -- <paths>`.
2. Re-add: the corridor settings keys in `SettingsRepository`, the Settings "3D map downloads"
   section, the "Open 3D terrain view" menu items (GlobalMapScreen/TripDetailScreen actions
   menus), `AppContainer` wiring (manager EAGER, shared OkHttpClient), `Terrain3dScreen` call
   sites (`container` parameter).
3. New Room migration recreating `corridor_chunks` (copy the dropped one, bump version forward).
4. Re-run the emulator E2E script (first-access dialog → Manual → grid → tap → DB row) — the
   recipes live in the 0.4.0 session journal and are encoded in the tests.
5. The parked UX problems to solve BEFORE re-shipping: first-load latency without a downloaded
   corridor (needs either progressive fallback rendering or corridor-first onboarding), and
   real-device validation of the download pipeline end to end (never proven on Wi-Fi).
