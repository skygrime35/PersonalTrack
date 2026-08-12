# Vendored MapLibre GL JS

This directory vendors [MapLibre GL JS](https://maplibre.org/maplibre-gl-js/) 6.3.0
for offline use in the 3D terrain WebView surface.

## Provenance

- Source: `https://registry.npmjs.org/maplibre-gl/-/maplibre-gl-6.3.0.tgz`
- Version: 6.3.0
- License: BSD-3-Clause (MapLibre contributors) — see `LICENSE.maplibre-gl.txt`

## Vendored files

- `maplibre-gl.mjs` — ESM production bundle, extracted from `package/dist/maplibre-gl.mjs`
  in the npm tarball.
- `maplibre-gl.css` — stylesheet, extracted from `package/dist/maplibre-gl.css`.
- `LICENSE.maplibre-gl.txt` — full BSD-3-Clause license text, extracted from
  `package/LICENSE.txt`.

## Update procedure

1. Download the new version's tarball:
   `curl -sL https://registry.npmjs.org/maplibre-gl/-/maplibre-gl-<version>.tgz -o maplibre-gl-<version>.tgz`
2. Extract it and replace the three files above with the corresponding files from
   `package/dist/` and `package/LICENSE.txt`.
3. Update the version number and tarball URL in this README.

## Not vendored

`index.html`, `app.js`, and `fallback-style.json` in this directory (if present) are
in-house code written for this app's 3D terrain feature, not vendored third-party code.
