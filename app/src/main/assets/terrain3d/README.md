# Vendored MapLibre GL JS

This directory vendors [MapLibre GL JS](https://maplibre.org/maplibre-gl-js/) 6.3.0
for offline use in the 3D terrain WebView surface.

## Provenance

- Source: `https://registry.npmjs.org/maplibre-gl/-/maplibre-gl-6.3.0.tgz`
- Version: 6.3.0
- License: BSD-3-Clause (MapLibre contributors) — see `LICENSE.maplibre-gl.txt`

## Vendored files

- `maplibre-gl.mjs` — ESM production bundle, extracted from `package/dist/maplibre-gl.mjs`
  in the npm tarball. Imports `./maplibre-gl-shared.mjs` and loads `./maplibre-gl-worker.mjs`
  at runtime.
- `maplibre-gl-shared.mjs` — code shared between the main bundle and the worker bundle,
  extracted from `package/dist/maplibre-gl-shared.mjs`. Required for `maplibre-gl.mjs` to
  load; without it the 3D terrain view fails with "couldn't load the 3D view".
- `maplibre-gl-worker.mjs` — the web worker bundle (tile parsing, etc.), extracted from
  `package/dist/maplibre-gl-worker.mjs`. Loaded at runtime by `maplibre-gl.mjs`; imports
  `./maplibre-gl-shared.mjs` in turn.
- `maplibre-gl.css` — stylesheet, extracted from `package/dist/maplibre-gl.css`.
- `LICENSE.maplibre-gl.txt` — full BSD-3-Clause license text, extracted from
  `package/LICENSE.txt`.

## Update procedure

1. Download the new version's tarball:
   `curl -sL https://registry.npmjs.org/maplibre-gl/-/maplibre-gl-<version>.tgz -o maplibre-gl-<version>.tgz`
2. Extract it and replace the five files above with the corresponding files from
   `package/dist/` and `package/LICENSE.txt`. All three ESM bundles
   (`maplibre-gl.mjs`, `maplibre-gl-shared.mjs`, `maplibre-gl-worker.mjs`) must be
   updated together — the ESM import graph must stay closed on files present in this
   directory, or the 3D terrain view breaks at runtime with no build-time error.
3. Update the version number and tarball URL in this README.

## Not vendored

`index.html`, `app.js`, and `fallback-style.json` in this directory (if present) are
in-house code written for this app's 3D terrain feature, not vendored third-party code.
