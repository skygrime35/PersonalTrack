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
  const style = await resolveStyle(styleUrl);
  const map = new maplibregl.Map({
    container: "map",
    style,
    pitch,
    maxPitch: 70,
    bearing: 0,
    attributionControl: { compact: false, customAttribution: [attribTerrain, attribLibre] },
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
      paint: { "line-color": trackColor, "line-width": 4 },
    });

    bounds = computeBounds(track);
    if (bounds) {
      map.fitBounds(bounds, { padding: 64, pitch: +pitch, bearing: 0, duration: 0 });
    }
    // Empty FeatureCollection (no trips passed in): skip fitBounds and keep the style's default
    // camera rather than fitting to a degenerate/undefined box.
    bridgeCall("onMapReady");
  });

  // Exposed for Terrain3dWebView's FAB (`webView.evaluateJavascript("resetView()", null)`).
  window.resetView = () => {
    if (!bounds) return;
    map.fitBounds(bounds, { padding: 64, pitch: +pitch, bearing: 0, duration: 600 });
  };
}

main().catch((error) => reportError(error?.message || String(error)));
