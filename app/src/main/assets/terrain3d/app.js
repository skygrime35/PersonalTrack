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
function probeModuleWorkerSupport(timeoutMs = 1500) {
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
function probeWorkerCandidate(url, timeoutMs = 1500) {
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
 * Probes strategies (a)/(b)/(c) in order and commits to the first one that passes — stops probing once a
 * candidate wins rather than exhausting all three, since each probe can cost up to its full timeout (a
 * passing candidate is only known-good once the timeout elapses with no error). Always reports a
 * diagnostic via the `onWorkerDiagnostic` bridge call, success or failure, so this screen never fails
 * silently on a real device again. Returns the diagnostic object (also consumed by the post-ready
 * watchdog below).
 */
async function installBundledWorker() {
  const diagnostic = { moduleWorker: false, strategies: {}, chosen: null, ua: navigator.userAgent };

  diagnostic.moduleWorker = await probeModuleWorkerSupport();
  if (diagnostic.moduleWorker) {
    const candidates = await buildWorkerCandidates();
    for (const key of ["a", "b", "c"]) {
      const { ok, detail } = await probeWorkerCandidate(candidates[key]);
      diagnostic.strategies[key] = ok ? "ok" : `error: ${detail}`;
      if (ok) {
        diagnostic.chosen = key;
        maplibregl.setWorkerUrl(candidates[key]);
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
 */
function scheduleWorkerWatchdog(map, diagnostic) {
  if (!diagnostic || diagnostic.chosen === null) return;
  setTimeout(() => {
    let trackSourceLoaded = true;
    try {
      trackSourceLoaded = map.isSourceLoaded("track");
    } catch (_error) {
      trackSourceLoaded = false;
    }
    if (trackSourceLoaded) return;
    bridgeCall("onWorkerDiagnostic", false, JSON.stringify({ ...diagnostic, trackSourceLoaded: false }));
  }, 8000);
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

async function main() {
  const workerDiagnostic = await installBundledWorker();
  const style = await resolveStyle(styleUrl);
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

  // Bounds computed once the track loads, shared with the module-level resetView below.
  let bounds = null;

  map.on("load", async () => {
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

    const track = await (await fetch("/data/track.geojson")).json();
    map.addSource("track", { type: "geojson", data: track });
    const altScale = validAltScale(track.altScale);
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
      paint: { "line-color": altitudeLineColor(altScale), "line-width": 4 },
    });

    bounds = computeBounds(track);
    if (bounds) {
      // Animated, not an instant snap (`duration: 0`, the original behavior): confirmed on-device
      // via CDP, reproducibly and independent of DevTools being attached — an instant camera set
      // can leave this WebView's compositor showing nothing at all, even though the canvas is
      // correctly sized and genuinely painted underneath (`gl.readPixels` confirms real content).
      // A single `resize()`/`triggerRepaint()` call — or several, across many `requestAnimationFrame`
      // passes — does not reliably fix it either; only a sustained animated transition (MapLibre's
      // own `fitBounds` easing, driving many consecutive rendered frames end-to-end) does, matching
      // exactly what the FAB's `resetView()` below already relies on. Same duration for consistency.
      map.fitBounds(bounds, { padding: 64, pitch: +pitch, bearing: 0, duration: 600 });
    }
    // Empty FeatureCollection (no trips passed in): skip fitBounds and keep the style's default
    // camera rather than fitting to a degenerate/undefined box.
    showAltitudeLegend(altScale);
    bridgeCall("onMapReady");
    scheduleWorkerWatchdog(map, workerDiagnostic);
  });

  // Exposed for Terrain3dWebView's FAB (`webView.evaluateJavascript("resetView()", null)`).
  window.resetView = () => {
    if (!bounds) return;
    map.fitBounds(bounds, { padding: 64, pitch: +pitch, bearing: 0, duration: 600 });
  };
}

main().catch((error) => reportError(error?.message || String(error)));
