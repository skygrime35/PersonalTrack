// True-3D terrain screen: wires vendored MapLibre GL JS (see README.md in this folder) to the
// config Kotlin passes in via query params, the local track/DEM endpoints enforced on the native
// side by TerrainRequestRouter, and an offline-safe style fallback. In-house code, not vendored.
//
// Namespace import, not a default one: this build of maplibre-gl.mjs (v6.3.0's dist bundle) only
// exports named bindings — `export{... xp as Map, xp as MapLibreMap ...}` — no `export default`,
// so `import maplibregl from ...` would silently bind `undefined`. `maplibregl.Map` below reads
// the same either way.
import * as maplibregl from "./maplibre-gl.mjs";

const params = new URLSearchParams(location.search);
const dark = params.get("dark") === "1";
const styleUrl = params.get("style") || "";
const exaggeration = Number(params.get("exaggeration")) || 1;
const pitch = Number(params.get("pitch")) || 0;
const demUrl = params.get("demUrl") || "";
// Two independent attributions: the DEM data source's own credit, and the GL JS engine's — kept
// as separate Kotlin-supplied strings (Map3dSpec.ATTRIBUTION / Map3dSpec.MAPLIBRE_ATTRIBUTION) so
// neither literal is duplicated here.
const attribTerrain = params.get("attribTerrain") || "";
const attribLibre = params.get("attribLibre") || "";
const trackColor = params.get("trackColor") || "#ffffff";

/**
 * Workaround for a WebView-specific CSS bug found on-device (and on the emulator) via CDP:
 * `html, body, #map { height: 100% }` — and `100vh` too, tested the same way — resolve to a
 * real, laid-out 0px in this WebView, even though `window.innerHeight`/`innerWidth` stay live and
 * correct the whole time. Root cause: this page starts loading while the WebView still has zero
 * Android-side size (`Terrain3dWebView.create()` calls `loadUrl` before Compose's `AndroidView`
 * ever attaches/measures it) — Blink's initial-containing-block height for percentage/viewport-
 * unit resolution gets fixed at that 0 and is never invalidated once the WebView is actually laid
 * out full-screen. Explicit inline pixel styles win the cascade over both stylesheets and read
 * from the always-correct `window.innerWidth/innerHeight` instead, sidestepping the bug entirely
 * — this is what actually gives `#map` (and MapLibre's own ResizeObserver on it) a real, non-zero
 * box to render into. Re-run on `resize` (rotation, IME, multi-window) since nothing else keeps
 * these in sync once the percentage/vh approach is bypassed.
 */
function syncViewportSize() {
  const width = `${window.innerWidth}px`;
  const height = `${window.innerHeight}px`;
  for (const el of [document.documentElement, document.body, document.getElementById("map")]) {
    el.style.width = width;
    el.style.height = height;
  }
}
syncViewportSize();
window.addEventListener("resize", syncViewportSize);

// Injected by Terrain3dWebView before this page loads. Guarded so index.html also loads (with a
// broken map, harmlessly) in a desktop browser while iterating on this file.
const Bridge = window.TerrainBridge;
function bridgeCall(method, ...args) {
  if (Bridge && typeof Bridge[method] === "function") {
    Bridge[method](...args);
  }
}

/**
 * Fetches the OpenFreeMap style with a hard timeout. On any failure — network error, non-2xx,
 * or the 8s timeout — falls back to the bundled offline style so this screen never hangs on a
 * bad connection; it still renders terrain + track, just without a basemap.
 */
async function resolveStyle(url) {
  try {
    const response = await fetch(url, { signal: AbortSignal.timeout(8000) });
    if (response.ok) return await response.json();
  } catch (_error) {
    // network error / timeout / abort — fall through to the local fallback below
  }
  bridgeCall("onStyleFallback");
  const fallback = await (await fetch("./fallback-style.json")).json();
  const background = fallback.layers.find((layer) => layer.id === "background");
  if (background) {
    background.paint["background-color"] = getComputedStyle(document.documentElement)
      .getPropertyValue("--map-bg")
      .trim();
  }
  return fallback;
}

// Throttled to ~1/s: a bad style or DEM tile can otherwise fire many `error` events in a burst.
let lastErrorAt = 0;
function reportError(message) {
  const now = Date.now();
  if (now - lastErrorAt < 1000) return;
  lastErrorAt = now;
  bridgeCall("onError", String(message));
}

// Surfaces failures MapLibre itself never routes through `map.on("error")` — e.g. the worker
// bootstrap above throwing, or any other uncaught error/rejection on this page.
window.addEventListener("error", (e) => reportError(e.message));
window.addEventListener("unhandledrejection", (e) => reportError(e.reason));

/**
 * Validates the optional `altScale` foreign member emitted by `TerrainGeoJson` (see
 * `AltitudeColorScale.kt`): a finite min/max with max > min and at least 2 stops. Returns null on
 * anything malformed so a corrupt/foreign GeoJSON payload never crashes the paint expression.
 */
function validAltScale(altScale) {
  if (!altScale || typeof altScale !== "object") return null;
  const { min, max, stops } = altScale;
  if (!Number.isFinite(min) || !Number.isFinite(max) || max <= min) return null;
  if (!Array.isArray(stops) || stops.length < 2) return null;
  return altScale;
}

/**
 * MapLibre paint expression for the track line: the plain [trackColor] when there is no altitude
 * data to ramp against, otherwise an interpolation over each feature's `alt` property (features
 * missing it — e.g. both endpoints had a null GPS altitude — fall back to [trackColor] too).
 */
function altitudeLineColor(altScale) {
  if (!altScale) return trackColor;
  const stopArgs = altScale.stops.flatMap(([fraction, color]) => [altScale.min + fraction * (altScale.max - altScale.min), color]);
  return ["case", ["has", "alt"], ["interpolate", ["linear"], ["get", "alt"], ...stopArgs], trackColor];
}

/** Fills and reveals the on-screen altitude legend, or leaves it hidden when there is nothing to ramp. */
function showAltitudeLegend(altScale) {
  if (!altScale) return;
  const legend = document.getElementById("alt-legend");
  if (!legend) return;
  const bar = legend.querySelector(".alt-bar");
  const gradientStops = altScale.stops.map(([fraction, color]) => `${color} ${fraction * 100}%`).join(", ");
  bar.style.background = `linear-gradient(to top, ${gradientStops})`;
  legend.querySelector(".alt-max").textContent = `${Math.round(altScale.max)} m`;
  legend.querySelector(".alt-min").textContent = `${Math.round(altScale.min)} m`;
  legend.hidden = false;
}

/**
 * WebView limitation: a dedicated/module Worker's own script fetch does NOT go through
 * `shouldInterceptRequest` (unlike every `fetch()` this page makes, which IS intercepted). MapLibre
 * boots its worker pool with `new Worker("https://appassets.androidplatform.net/.../maplibre-gl-worker.mjs",
 * {type:"module"})`; that request leaves as a real network call to a synthetic, unresolvable host and
 * fails silently (no `error` event — an unhandled rejection internal to MapLibre). Every task MapLibre
 * offloads to a worker — vector tiles, DEM, this page's own track GeoJSON — then never renders, while
 * `map.on("load")` still fires because it doesn't depend on the worker pool being alive.
 *
 * The 0.3.2 fix below (strategy (a): fetch the worker + its shared chunk ourselves, patch the worker's
 * static import of the shared chunk to a blob: URL, hand that to `maplibregl.setWorkerUrl`) is confirmed
 * working on the emulator up to a painted framebuffer. It is NOT confirmed on every real device: one
 * real-device report showed `onMapReady` still firing (Map/WebGL/style all fine, so `map.on("load")`
 * doesn't help distinguish this) with nothing ever painted — the worker pool still dead there despite
 * (a)'s mechanism. Likely divergence: module-worker support itself on that WebView build, or a WebView
 * that specifically refuses a blob: module statically importing another blob: URL. `installBundledWorker`
 * below no longer assumes (a) always works: it probes module-worker support once, then probes each of
 * three worker-URL strategies in order and commits to the first one that doesn't error, and always reports
 * what it found via `onWorkerDiagnostic` (on the bridge) so a silent blue screen becomes an on-screen,
 * screenshot-able diagnostic instead of nothing.
 */

/**
 * One-time capability probe: does this WebView support ES module dedicated workers at all
 * (`new Worker(url, {type:"module"})`)? Uses a tiny self-contained blob worker that posts back
 * immediately, so pass/fail has an unambiguous positive signal (`onmessage`) — unlike the strategy
 * probes below, which have nothing to wait for and rely on absence-of-error instead.
 */
function probeModuleWorkerSupport(timeoutMs = 900) {
  return new Promise((resolve) => {
    const blobUrl = URL.createObjectURL(new Blob(["self.postMessage(1)"], { type: "text/javascript" }));
    let settled = false;
    let worker;
    const finish = (ok) => {
      if (settled) return;
      settled = true;
      try {
        worker?.terminate();
      } catch (_error) {
        // already gone
      }
      URL.revokeObjectURL(blobUrl);
      resolve(ok);
    };
    try {
      worker = new Worker(blobUrl, { type: "module" });
    } catch (_syncError) {
      finish(false);
      return;
    }
    worker.onerror = (event) => {
      event.preventDefault?.(); // don't also bubble this expected-possible failure to window.onerror
      finish(false);
    };
    worker.onmessage = () => finish(true);
    setTimeout(() => finish(false), timeoutMs);
  });
}

/**
 * Probes one worker-URL candidate. MapLibre's real worker never posts a message unprompted, so unlike
 * [probeModuleWorkerSupport] there is no positive signal to wait for — "no `error` event within
 * [timeoutMs]" is the only pass signal available, and only an explicit `error` event (bad MIME type,
 * blocked import, malformed script) counts as failure. That makes this probe weaker than the module-
 * support one — a worker that loaded but is otherwise broken could still pass it — which is why `main()`
 * still runs [scheduleWorkerWatchdog] after `onMapReady` to catch that residual case.
 */
function probeWorkerCandidate(url, timeoutMs = 900) {
  return new Promise((resolve) => {
    let settled = false;
    let worker;
    const finish = (ok, detail) => {
      if (settled) return;
      settled = true;
      try {
        worker?.terminate();
      } catch (_error) {
        // already gone
      }
      resolve({ ok, detail });
    };
    try {
      worker = new Worker(url, { type: "module" });
    } catch (syncError) {
      finish(false, String(syncError?.message || syncError));
      return;
    }
    worker.onerror = (event) => {
      event.preventDefault?.(); // expected for a losing candidate — don't also surface it as a page error
      finish(false, event?.message || "worker error event");
    };
    setTimeout(() => finish(true, "ok"), timeoutMs);
  });
}

/** UTF-8-safe base64 encoding, for the data: URL fallback in strategy (b) below. */
function toBase64Utf8(text) {
  const bytes = new TextEncoder().encode(text);
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary);
}

/**
 * Builds the three worker-URL candidates from the same fetched worker/shared source, differing only in
 * how the worker's static `./maplibre-gl-shared.mjs` import is resolved:
 *  (a) blob worker importing a blob: URL for the shared chunk — the original 0.3.2 fix; works whenever
 *      the WebView allows a blob: module to statically import another blob: URL.
 *  (b) blob worker importing a data: URL for the shared chunk — same idea as (a) but sidesteps a WebView
 *      that specifically refuses blob→blob static imports (the shared chunk is ~640KB of base64 as a
 *      data: URL; accepted as a one-time cost since this only runs once per screen open).
 *  (c) the worker's own asset-loader URL, unpatched — relies on the WebView actually intercepting a
 *      dedicated/module worker's own script fetch (and its subsequent static import) through
 *      `shouldInterceptRequest`, the behavior newer WebView builds are expected to have and the one
 *      that's absent in the original bug this file works around.
 */
async function buildWorkerCandidates() {
  const [sharedSrc, workerSrc] = await Promise.all([
    fetch("./maplibre-gl-shared.mjs").then((r) => r.text()),
    fetch("./maplibre-gl-worker.mjs").then((r) => r.text()),
  ]);
  const importRe = /(["'`])\.\/maplibre-gl-shared\.mjs\1/g;

  const blobSharedUrl = URL.createObjectURL(new Blob([sharedSrc], { type: "text/javascript" }));
  const blobWorkerSrc = workerSrc.replace(importRe, JSON.stringify(blobSharedUrl));
  const blobWorkerUrl = URL.createObjectURL(new Blob([blobWorkerSrc], { type: "text/javascript" }));

  const dataSharedUrl = `data:text/javascript;base64,${toBase64Utf8(sharedSrc)}`;
  const dataWorkerSrc = workerSrc.replace(importRe, JSON.stringify(dataSharedUrl));
  const dataWorkerUrl = URL.createObjectURL(new Blob([dataWorkerSrc], { type: "text/javascript" }));

  const directWorkerUrl = new URL("./maplibre-gl-worker.mjs", location.href).href;

  return { a: blobWorkerUrl, b: dataWorkerUrl, c: directWorkerUrl };
}

/**
 * localStorage key memorizing which worker-URL strategy last won the probe below (domStorage is
 * enabled on the Kotlin/WebView side). The probe costs >=900ms every time it runs — most of this
 * screen's "slow to open" complaint — so once a strategy is known good for this WebView build, every
 * later open skips straight to building and setting that one URL. [scheduleWorkerWatchdog] clears
 * this key if the cached strategy turns out to be silently dead, so a future open re-probes.
 */
const WORKER_STRATEGY_STORAGE_KEY = "terrain3d.workerStrategy";

/**
 * Probes strategies (a)/(b)/(c) in order and commits to the first one that passes — stops probing once a
 * candidate wins rather than exhausting all three, since each probe can cost up to its full timeout (a
 * passing candidate is only known-good once the timeout elapses with no error). Always reports a
 * diagnostic via the `onWorkerDiagnostic` bridge call, success or failure, so this screen never fails
 * silently on a real device again. Returns the diagnostic object (also consumed by the post-ready
 * watchdog below).
 *
 * Fast path: if a previous open already found a winning strategy (see [WORKER_STRATEGY_STORAGE_KEY]),
 * skip the probe entirely and just build+set that candidate's URL — `diagnostic.cached` marks this in
 * the bridged diagnostic. Falls back to the full probe if the cached strategy can't even be rebuilt
 * (e.g. an asset fetch failure), clearing the stale cache entry first.
 */
async function installBundledWorker() {
  const cachedStrategy = localStorage.getItem(WORKER_STRATEGY_STORAGE_KEY);
  if (cachedStrategy === "a" || cachedStrategy === "b" || cachedStrategy === "c") {
    try {
      const candidates = await buildWorkerCandidates();
      maplibregl.setWorkerUrl(candidates[cachedStrategy]);
      const diagnostic = {
        moduleWorker: true,
        strategies: { [cachedStrategy]: "cached" },
        chosen: cachedStrategy,
        cached: true,
        ua: navigator.userAgent,
      };
      bridgeCall("onWorkerDiagnostic", true, JSON.stringify(diagnostic));
      return diagnostic;
    } catch (_error) {
      localStorage.removeItem(WORKER_STRATEGY_STORAGE_KEY);
      // fall through to the full probe below
    }
  }

  const diagnostic = { moduleWorker: false, strategies: {}, chosen: null, cached: false, ua: navigator.userAgent };

  diagnostic.moduleWorker = await probeModuleWorkerSupport();
  if (diagnostic.moduleWorker) {
    const candidates = await buildWorkerCandidates();
    for (const key of ["a", "b", "c"]) {
      const { ok, detail } = await probeWorkerCandidate(candidates[key]);
      diagnostic.strategies[key] = ok ? "ok" : `error: ${detail}`;
      if (ok) {
        diagnostic.chosen = key;
        maplibregl.setWorkerUrl(candidates[key]);
        localStorage.setItem(WORKER_STRATEGY_STORAGE_KEY, key);
        break;
      }
    }
  }
  // else: no ESM worker support at all — none of (a)/(b)/(c), all module workers, could possibly work,
  // so skip straight to reporting instead of probing three candidates guaranteed to fail.

  bridgeCall("onWorkerDiagnostic", diagnostic.chosen !== null, JSON.stringify(diagnostic));
  return diagnostic;
}

/**
 * Covers the residual failure mode the probes above can't see: a candidate passed its "no error event"
 * check (so `diagnostic.chosen` is set) but the worker pool is still effectively dead — e.g. it loaded
 * fine but silently fails on its first real task instead of at script-parse time. `isSourceLoaded("track")`
 * needs a worker round-trip to add the GeoJSON source, so it never flips true if the pool is dead; wrapped
 * in try/catch because it isn't a stable/public MapLibre API guaranteed across versions. No-ops when no
 * strategy was chosen — that case was already reported (and displayed) by [installBundledWorker] itself.
 *
 * Re-checks every 8s (up to 3 times total) instead of a single 8s check: a lone check can land exactly
 * while a post-context-loss rebuild's "track" source is still (re)loading, which used to misreport a
 * live map as dead. Any passing check silences the watchdog for good; only 3 CONSECUTIVE failures are
 * a real verdict. Always reads [liveMap] (the current map, reassigned by [wireContextLossRecovery] on
 * every rebuild) rather than the `map` reference captured when this watchdog was scheduled — checking a
 * torn-down instance after a rebuild throws (caught below, counted as a failure) or reads stale state.
 *
 * `phase` distinguishes the screen's first-ever build ("initial") from a post-context-loss rebuild
 * ("rebuild-<n>"): a fresh screen that never painted is worth the blocking full-screen diagnostic panel
 * (`ok=false`), but a rebuild's watchdog failing behind a map that was already working once is only
 * worth a silent log entry (`ok=true`, with `trackSourceLoaded:false` and `phase` still in the detail)
 * so Kotlin doesn't cover an otherwise-alive map with an undismissable panel.
 */
function scheduleWorkerWatchdog(diagnostic, phase) {
  if (!diagnostic || diagnostic.chosen === null) return;
  const stepMs = 8000;
  const maxChecks = 3;
  let checkCount = 0;

  const runCheck = () => {
    checkCount++;
    let trackSourceLoaded = true;
    try {
      trackSourceLoaded = liveMap ? liveMap.isSourceLoaded("track") : false;
    } catch (_error) {
      trackSourceLoaded = false;
    }
    if (trackSourceLoaded) return; // success: stay silent, no further checks scheduled

    if (checkCount < maxChecks) {
      setTimeout(runCheck, stepMs);
      return;
    }

    // maxChecks consecutive failures: this is the final verdict for this build's watchdog. The
    // (possibly cached) strategy passed its probe but is silently dead in practice — drop the cache
    // entry so the next screen open re-probes from scratch instead of repeating this failure.
    localStorage.removeItem(WORKER_STRATEGY_STORAGE_KEY);
    const initial = phase === "initial";
    bridgeCall(
      "onWorkerDiagnostic",
      initial,
      JSON.stringify({ ...diagnostic, trackSourceLoaded: false, phase }),
    );
  };

  setTimeout(runCheck, stepMs);
}

/** Bounds over every LineString coordinate in the collection, or null if it has none. */
function computeBounds(featureCollection) {
  let bounds = null;
  for (const feature of featureCollection.features || []) {
    const coordinates = feature.geometry?.coordinates || [];
    for (const [lon, lat] of coordinates) {
      if (!bounds) {
        bounds = new maplibregl.LngLatBounds([lon, lat], [lon, lat]);
      } else {
        bounds.extend([lon, lat]);
      }
    }
  }
  return bounds;
}

// ---- Module-level state, populated once by main() and reused across WebGL-context-loss rebuilds:
// the resolved style and the fetched track never need refetching just because the GL context died. ----
let cachedStyle = null;
let cachedTrack = null;
let cachedAltScale = null;
let cachedBounds = null;
let cachedChunks = null; // last known chunk-download manifest (GeoJSON FeatureCollection) — see loadChunkManifest()
let workerDiagnostic = null;
let liveMap = null; // the current Map instance; reassigned by wireContextLossRecovery on rebuild

/** Beyond this many automatic rebuilds in one screen session, give up rather than loop forever
 * under memory pressure severe enough that the GL context dies again right after each rebuild. */
const MAX_CONTEXT_REBUILDS = 3;
let contextRebuildCount = 0;

// Rebuilds triggered by a chunk download completing (see rebuildMapPreservingCamera below) use a
// SEPARATE, uncapped counter: a burst of legitimate manual downloads must never eat into the
// context-loss safety net above, and vice versa (see the KDoc-style comment on
// rebuildMapPreservingCamera for the full rationale).
let manualDownloadRebuildCount = 0;
let manualRebuildTimer = null;

/**
 * Applies terrain/hillshade/track layers, the altitude legend and the initial camera fit to a
 * freshly created (or recreated) map — the `map.on("load")` body factored out so
 * [wireContextLossRecovery]'s rebuild path can replay it verbatim against [cachedTrack]/[cachedBounds]
 * without refetching anything.
 */
function applyMapContent(map, options = {}) {
  const { preserveCamera = null } = options;
  const demSourceSpec = {
    type: "raster-dem",
    tiles: [demUrl],
    tileSize: 256,
    maxzoom: 15,
    encoding: "terrarium",
  };
  // Two sources, not a shared one: `setTerrain` and the hillshade layer would otherwise fight
  // over the same source's implicit tile cache/paint state.
  map.addSource("terrain-dem", demSourceSpec);
  map.addSource("hillshade-dem", demSourceSpec);
  map.setTerrain({ source: "terrain-dem", exaggeration });
  map.addLayer({
    id: "hillshade",
    type: "hillshade",
    source: "hillshade-dem",
    paint: { "hillshade-exaggeration": 0.35 },
  });

  // ---- Chunk-download grid overlay (corridor prefetch, MANUAL/AUTO mode). Added here, above the
  // basemap/hillshade but BEFORE the track below, so add-order keeps the track drawn on top and
  // always legible. Fed by `/data/chunks.geojson`, a local route TerrainRequestRouter serves (see
  // the plan's A.1/B.1): a GeoJSON FeatureCollection with one Polygon Feature per chunk worth
  // showing, `properties: { key: "z/x/y", state: "READY"|"QUEUED"|"DOWNLOADING"|"FAILED"|"MISSING" }`.
  // This file does not know which download mode is active — Kotlin decides that by what it puts
  // (or omits) in the manifest; this layer just draws whatever it's given and reacts to taps on
  // whatever states are actually downloadable. `cachedChunks` is reused verbatim on every rebuild
  // (context-loss or manual-download) so a rebuild never regresses to a stale/empty grid.
  map.addSource("chunks", { type: "geojson", data: cachedChunks || { type: "FeatureCollection", features: [] } });
  // READY chunks don't need an overlay — the real relief/basemap already occupies that space —
  // and the contract explicitly allows Kotlin to omit them from the manifest entirely; this filter
  // is a defensive no-op in that case, and the actual hider in the omission case.
  const notReadyFilter = ["!=", ["get", "state"], "READY"];
  map.addLayer({
    id: "chunks-fill",
    type: "fill",
    source: "chunks",
    filter: notReadyFilter,
    paint: {
      // 0.15 slate over the beige/gray fallback background was measurably invisible on the
      // emulator (pixel analysis found no tint at all) even though hit-testing worked — the grid
      // must read as "something is here to tap", so opacity and the MISSING hue both carry more
      // contrast now, while staying translucent enough to never hide the basemap or the track.
      "fill-opacity": 0.28,
      "fill-color": [
        "match",
        ["get", "state"],
        "MISSING", dark ? "#64748b" : "#475569", // slate, theme-contrasted — nothing downloaded yet, tappable
        "QUEUED", "#38bdf8", // light accent — enqueued, not yet running, NOT tappable (no re-enqueue spam)
        "DOWNLOADING", "#0ea5e9", // stronger accent — visually distinct from queued, NOT tappable
        "FAILED", "#f87171", // reddish — needs a retry tap, tappable
        "#94a3b8", // fallback for any future/unknown state — same as MISSING, never invisible
      ],
    },
  });
  map.addLayer({
    id: "chunks-line",
    type: "line",
    source: "chunks",
    filter: notReadyFilter,
    paint: {
      "line-color": dark ? "#94a3b8" : "#334155",
      "line-width": 1.5,
      "line-opacity": 0.8,
    },
  });
  wireChunkInteractions(map);

  // tolerance: 0 — same fix, same reasoning as the native SPEED heatmap mode's
  // (map/SpeedTrackRenderer.kt, SPEED_SOURCE_BUFFER_PX/SPEED_SOURCE_MAX_ZOOM): the track is a
  // collection of tiny 2-point LineStrings (one per point pair, for altitude coloring), and
  // MapLibre's default per-tile simplification (tolerance 0.375) collapses features that small at
  // many zoom levels, making the whole track vanish while panning/zooming. buffer/maxzoom mirror
  // that native tuning: a small buffer is enough for a thin line's round-cap overshoot, and capping
  // the tiling maxzoom is free once tolerance 0 means overzooming past it loses no geometry.
  map.addSource("track", { type: "geojson", data: cachedTrack, tolerance: 0, buffer: 16, maxzoom: 14 });
  // Casing under the colored line, both rounded, so the line reads as one continuous ribbon
  // instead of a colored stripe with square-cut ends poking past a rounded outline.
  map.addLayer({
    id: "track-casing",
    type: "line",
    source: "track",
    layout: { "line-cap": "round", "line-join": "round" },
    paint: { "line-color": dark ? "#0f172a" : "#ffffff", "line-width": 6 },
  });
  map.addLayer({
    id: "track-line",
    type: "line",
    source: "track",
    layout: { "line-cap": "round", "line-join": "round" },
    paint: { "line-color": altitudeLineColor(cachedAltScale), "line-width": 4 },
  });

  if (preserveCamera) {
    // Manual-download-triggered rebuild (rebuildMapPreservingCamera below): put the camera back
    // exactly where the user left it instead of re-fitting to the track bounds — refitting here
    // would yank the view back to the trip overview every time a chunk finishes downloading,
    // a certain UX regression for anyone panning/zooming while chunks complete in the background.
    map.jumpTo(preserveCamera);
  } else if (cachedBounds) {
    // Animated, not an instant snap (`duration: 0`, the original behavior): confirmed on-device
    // via CDP, reproducibly and independent of DevTools being attached — an instant camera set
    // can leave this WebView's compositor showing nothing at all, even though the canvas is
    // correctly sized and genuinely painted underneath (`gl.readPixels` confirms real content).
    // A single `resize()`/`triggerRepaint()` call — or several, across many `requestAnimationFrame`
    // passes — does not reliably fix it either; only a sustained animated transition (MapLibre's
    // own `fitBounds` easing, driving many consecutive rendered frames end-to-end) does, matching
    // exactly what the FAB's `resetView()` below already relies on. Same duration for consistency.
    map.fitBounds(cachedBounds, { padding: 64, pitch: +pitch, bearing: 0, duration: 600 });
  }
  // Empty FeatureCollection (no trips passed in) and no preserved camera: skip fitBounds and keep
  // the style's default camera rather than fitting to a degenerate/undefined box.
  showAltitudeLegend(cachedAltScale);
}

/**
 * Tap-to-download affordance on the chunk grid. Only MISSING/FAILED chunks are downloadable, so
 * only those get the pointer cursor and forward a tap to `onChunkDownloadRequested`; QUEUED/
 * DOWNLOADING chunks stay visible (the grid remains informative) but intentionally inert — tapping
 * one would just spam the corridor manager with a request it can't act on twice. Re-wired on every
 * [applyMapContent] call (initial build, context-loss rebuild, or a manual-download-triggered
 * rebuild) since each is a fresh `Map` instance with its own event target — nothing here survives
 * a rebuild on its own.
 */
function wireChunkInteractions(map) {
  const downloadable = (feature) => {
    const state = feature?.properties?.state;
    return state === "MISSING" || state === "FAILED";
  };
  map.on("click", "chunks-fill", (e) => {
    const feature = e.features && e.features[0];
    const key = feature?.properties?.key;
    if (key && downloadable(feature)) {
      bridgeCall("onChunkDownloadRequested", key);
    }
  });
  // Discreet tap affordance: pointer cursor only over chunks that would actually do something.
  // No text label layer (e.g. "tap to download") — the cursor plus the grid's own state coloring
  // is the whole affordance, kept deliberately quiet so it never competes with the track.
  map.on("mousemove", "chunks-fill", (e) => {
    const feature = e.features && e.features[0];
    map.getCanvas().style.cursor = feature && downloadable(feature) ? "pointer" : "";
  });
  map.on("mouseleave", "chunks-fill", () => {
    map.getCanvas().style.cursor = "";
  });
}

/**
 * Recovers from Android reclaiming this WebView's GPU/WebGL context under memory pressure — the
 * on-device symptom reported as "the map disappears on its own after a while, back to a plain
 * background, no error": the canvas goes blank and MapLibre does not self-repair a lost context.
 *
 * `event.preventDefault()` on `webglcontextlost` is required for the WebView to ever restore the
 * context at all — without it the loss is permanent. Once `webglcontextrestored` fires, MapLibre's
 * own sources/layers/terrain are not reliably repainted; rather than trying to detect whether they
 * were (no practical signal for that from here), a short grace period is given and then the map is
 * unconditionally torn down and rebuilt via [createMap] from the already-cached style/track/bounds —
 * cheap relative to a silently blank screen. A filet covers WebViews that never fire
 * `webglcontextrestored` at all under sustained pressure: rebuild anyway ~3s after the loss.
 * [MAX_CONTEXT_REBUILDS] bounds the loop for memory pressure that keeps recurring.
 */
function wireContextLossRecovery(map) {
  const canvas = map.getCanvas();
  let handled = false; // guards the lost/restored/filet timers from all firing the same rebuild twice
  let timer = null;

  const rebuild = () => {
    if (handled) return;
    handled = true;
    clearTimeout(timer);
    if (contextRebuildCount >= MAX_CONTEXT_REBUILDS) {
      bridgeCall("onError", `webgl context lost: giving up after ${MAX_CONTEXT_REBUILDS} reconstructions`);
      return;
    }
    contextRebuildCount++;
    try {
      map.remove();
    } catch (_error) {
      // context already gone / map partially torn down — proceed to rebuild regardless
    }
    liveMap = createMap(cachedStyle);
  };

  canvas.addEventListener("webglcontextlost", (event) => {
    event.preventDefault();
    bridgeCall("onError", "webgl context lost");
    handled = false;
    timer = setTimeout(rebuild, 3000);
  });

  canvas.addEventListener("webglcontextrestored", () => {
    clearTimeout(timer);
    timer = setTimeout(rebuild, 1000);
  });
}

/** Creates (or, after a context loss or a manual-download rebuild, recreates) the map from an
 * already-resolved style. `options.preserveCamera`, when set, is threaded through to
 * [applyMapContent] so it can `jumpTo` instead of `fitBounds` — see rebuildMapPreservingCamera.
 * The watchdog phase label combines [contextRebuildCount] and [manualDownloadRebuildCount] (both
 * 0 means the screen's first-ever build, "initial"; otherwise "rebuild-<n>") even though the two
 * counters are kept separate for their own anti-loop/no-cap purposes — see [scheduleWorkerWatchdog]. */
function createMap(style, options = {}) {
  const { preserveCamera = null } = options;
  const rebuildIndex = contextRebuildCount + manualDownloadRebuildCount;
  const phase = rebuildIndex === 0 ? "initial" : `rebuild-${rebuildIndex}`;
  const map = new maplibregl.Map({
    container: "map",
    style,
    pitch,
    maxPitch: 70,
    bearing: 0,
    // Attribution now lives in the app's own settings screen instead of an on-map control; the
    // attribTerrain/attribLibre query params above are still read (harmless) so this file doesn't
    // need to know about that decision.
    attributionControl: false,
  });

  map.on("error", (event) => reportError(event?.error?.message || "Unknown map error"));
  map.on("load", () => {
    applyMapContent(map, { preserveCamera });
    bridgeCall("onMapReady");
    scheduleWorkerWatchdog(workerDiagnostic, phase);
  });
  wireContextLossRecovery(map);

  return map;
}

/**
 * Fetches the current chunk-download manifest from the local route TerrainRequestRouter serves
 * (`ChunkManifest`, plan A.1/B.1) — a GeoJSON FeatureCollection of chunk polygons, one per chunk
 * Kotlin considers worth drawing right now (READY chunks may be omitted once they no longer need
 * an overlay). Returns null on any fetch failure so callers can tell "nothing to show" apart from
 * "couldn't reach the route this time" and keep the last known manifest instead of blanking the
 * grid or misfiring the READY-transition diff below.
 */
async function loadChunkManifest() {
  try {
    const response = await fetch("/data/chunks.geojson");
    if (response.ok) return await response.json();
  } catch (_error) {
    // local route not ready yet / transient failure — caller keeps the last known manifest
  }
  return null;
}

/**
 * True if some chunk that was NOT ready in [previous] is ready in [next] — either because it is
 * now explicitly listed with `state: "READY"`, or because it simply disappeared from the manifest
 * (the contract allows Kotlin to stop listing READY chunks entirely once they need no overlay).
 * `previous` is null only before the very first manifest has ever loaded, nothing to diff against.
 */
function hasNewlyReadyChunk(previous, next) {
  if (!previous) return false;
  const nextStateByKey = new Map((next.features || []).map((f) => [f.properties?.key, f.properties?.state]));
  return (previous.features || []).some((f) => {
    const key = f.properties?.key;
    if (!key || f.properties?.state === "READY") return false;
    const nowState = nextStateByKey.get(key);
    return nowState === "READY" || nowState === undefined;
  });
}

/**
 * Applies a freshly fetched manifest: pushes it to the live `chunks` source via `setData` — a
 * cheap, public, non-violent update, unlike the DEM/vector tile refresh below — and, if the diff
 * reveals a chunk that just turned READY, schedules the camera-preserving rebuild that actually
 * refreshes the real terrain/vector tiles. Always updates [cachedChunks] first so any later
 * rebuild (context-loss or manual-download) re-adds the source with the latest known data instead
 * of the stale snapshot from this screen's initial load.
 */
function applyChunkManifest(manifest) {
  const previous = cachedChunks;
  cachedChunks = manifest;
  const source = liveMap && liveMap.getSource("chunks");
  if (source) source.setData(manifest);
  if (hasNewlyReadyChunk(previous, manifest)) {
    scheduleManualRebuild();
  }
}

/**
 * Rebuild triggered by a chunk download completing (MISSING/FAILED -> READY), not by WebGL
 * context loss. MapLibre GL JS has no public "reload this tile source" API for raster-dem/vector
 * sources, so the only way to make the map actually re-request the now-locally-cached DEM/vector
 * tiles is the same `map.remove()` + recreate [wireContextLossRecovery] already uses — but here
 * the camera must be preserved instead of re-fitting to the track bounds, or every completed
 * download would yank the user's view back to the trip overview mid-navigation.
 *
 * Uses [manualDownloadRebuildCount], deliberately SEPARATE from [contextRebuildCount] /
 * [MAX_CONTEXT_REBUILDS]: a burst of legitimate manual downloads must never exhaust the
 * context-loss safety net, and vice versa. No hard cap here — this is a rare, deliberate outcome
 * of user action, not a crash loop.
 */
function rebuildMapPreservingCamera() {
  if (!liveMap) return;
  const preserveCamera = {
    center: liveMap.getCenter(),
    zoom: liveMap.getZoom(),
    pitch: liveMap.getPitch(),
    bearing: liveMap.getBearing(),
  };
  manualDownloadRebuildCount++;
  try {
    liveMap.remove();
  } catch (_error) {
    // already gone — proceed to rebuild regardless, same defensive pattern as wireContextLossRecovery
  }
  liveMap = createMap(cachedStyle, { preserveCamera });
}

/**
 * Coalesces a burst of chunks completing close together into a single rebuild: if one is already
 * scheduled, later calls are no-ops rather than pushing the deadline out further (a debounce that
 * resets on every call could in theory never fire under a steady trickle of completions). This
 * guarantees at most one rebuild per ~2s window while still batching rapid-fire completions that
 * land inside it.
 */
function scheduleManualRebuild() {
  if (manualRebuildTimer !== null) return;
  manualRebuildTimer = setTimeout(() => {
    manualRebuildTimer = null;
    rebuildMapPreservingCamera();
  }, 2000);
}

async function main() {
  workerDiagnostic = await installBundledWorker();
  cachedStyle = await resolveStyle(styleUrl);
  cachedTrack = await (await fetch("/data/track.geojson")).json();
  cachedAltScale = validAltScale(cachedTrack.altScale);
  cachedBounds = computeBounds(cachedTrack);
  cachedChunks = (await loadChunkManifest()) || { type: "FeatureCollection", features: [] };

  liveMap = createMap(cachedStyle);

  // Exposed for Terrain3dWebView's FAB (`webView.evaluateJavascript("resetView()", null)`).
  window.resetView = () => {
    if (!cachedBounds || !liveMap) return;
    liveMap.fitBounds(cachedBounds, { padding: 64, pitch: +pitch, bearing: 0, duration: 600 });
  };

  // Exposed for Kotlin's debounced push (`webView.evaluateJavascript("terrainChunksUpdated()", null)`
  // after CorridorPrefetchManager's chunk-state flow emits, plan B.1 protocol step 2-3). Kotlin
  // only signals "something changed" — this pulls the actual manifest back over the local route.
  window.terrainChunksUpdated = async () => {
    const manifest = await loadChunkManifest();
    if (!manifest) return; // fetch failed this time — keep showing the last known manifest
    applyChunkManifest(manifest);
  };
}

main().catch((error) => reportError(error?.message || String(error)));
