# PersonalTrack

A personal, fully offline GPS tracking app for Android — record your movements with one tap, review them on a map, and never send a byte off the device.

- Start/stop recording from a Quick Settings tile, no need to open the app
- Offline maps: download packs or custom drawn areas, view position and tracks with no network at all
- Heatmap and per-trip map view, plus stats (distance, duration, records, rhythms, exploration)
- GPX import/export and full local backup/restore — all data stays on-device, no account, no cloud

## Install

Download the APK from the [Releases page](https://github.com/skygrime35/PersonalTrack/releases):

- **Latest release** (`PersonalTrack X.Y.Z`): the stable build, `personaltrack-X.Y.Z.apk`. Install this one if you just want to use the app. Its `.sha256` asset lets you check the download (`sha256sum -c personaltrack-X.Y.Z.apk.sha256`).
- **Pre-releases** (`vX.Y.Z-preprod.<n>`): preproduction builds of the next version, `personaltrack-preprod-X.Y.Z.apk`. They install as a separate app, **PersonalTrack Preprod**, **beside** the stable one with their own empty data, so trying one never touches your real history.

Then:

1. Open the APK on the phone. Android refuses APKs from outside the Play Store until you allow it: when prompted, enable **install from this source** (or **unknown sources** for your browser/file manager) and confirm the install.
2. On first launch, grant permissions:
   - Location: choose **Allow all the time** (not just "while using the app") — the recording service needs it to keep tracking with the screen off.
   - Notifications: allow them — the foreground recording notification (duration + distance) is how Android keeps the service alive.
3. Disable battery optimization for the app (Settings → Apps → PersonalTrack → Battery → Unrestricted, or equivalent on your OEM's skin). Some manufacturers (Xiaomi, Samsung, etc.) aggressively kill background services otherwise, which would cut recordings short.
   The **Make recording reliable** card at the top of Settings walks through these steps (and, on Xiaomi/Redmi/POCO, Autostart and battery saver) and shows what is still to do; lock the app in the recent apps screen too.
4. Add the tile to your Quick Settings panel: open the panel, tap the pencil/edit icon, then drag the PersonalTrack tile into your active tiles. Both apps publish a tile — while testing the preprod build, keep only the one you mean to use.

Requires Android 10 (API 29) or newer.

## Privacy

Everything the app records (tracks, waypoints, photos, stats) stays on your phone: no account, no backend, no analytics, no cloud sync. The only network traffic is map tiles, from exactly four endpoints:

| Endpoint | Used for |
|---|---|
| OpenFreeMap (`tiles.openfreemap.org`) | Base map styles and vector tiles |
| AWS elevation-tiles-prod (`s3.amazonaws.com/elevation-tiles-prod`) | Terrarium DEM tiles for the 3D hillshade |
| Esri World Imagery (`server.arcgisonline.com`) | Satellite map mode only |
| Géoplateforme (`data.geopf.fr`) | IGN map mode only |

Downloaded offline areas need no network at all.

## Build from source

Prerequisites:

- JDK 17
- Android SDK (platforms 35/36, build-tools) with a `local.properties` file at the project root pointing to it:

  ```
  sdk.dir=/path/to/android-sdk
  ```

Debug build:

```bash
./gradlew assembleDebug
```

Lint and tests:

```bash
./gradlew ktlintCheck lintDebug testDebugUnitTest
```

Signed builds: create a `keystore.properties` file at the project root (never committed — see `.gitignore`) pointing to your own keystore:

```
storeFile=/path/to/your.keystore
storePassword=CHANGE_ME
keyAlias=CHANGE_ME
keyPassword=CHANGE_ME
```

Then:

```bash
./gradlew assemblePreprod     # PersonalTrack Preprod, installs beside production
./gradlew assembleRelease     # production build
```

## Branch flow

- `main` is production, `develop` is preproduction; work happens on a `<type>/<task>` branch in its own git worktree created from `develop`.
- The branch is merged into `develop` (`--no-ff`), then `scripts/deploy.sh preprod` builds the preprod APK and publishes it as a GitHub pre-release.
- The build is installed on the phone as the preprod app and used for real — that manual pass is the project's only end-to-end test.
- Promotion follows `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md`: merge `develop` into `main`, push, then `scripts/deploy.sh prod` (which creates and pushes the `vX.Y.Z` tag itself and publishes the GitHub Release).
- Nothing deploys on push: both deploys are explicit script runs, and `scripts/deploy.sh rollback` re-marks the previous release as latest. Builds and signing happen on the maintainer's machine; the keystore is never published.

Versions are bumped by `scripts/bump.sh X.Y.Z`, which also promotes the `## [Unreleased]` section of `CHANGELOG.md`.

## Architecture

Plain Kotlin + Jetpack Compose (Material 3), organized by domain rather than by layer. Each package below owns its own logic end to end (data, engine, or screens); `ui/` holds only Compose screens and view models, wired against the other packages.

```
app/src/main/kotlin/com/personaltrack/
├── recording/  # foreground location service, quick settings tile, auto-pause, trip finalization
├── map/        # MapLibre setup, styles, offline area download/management, DEM relief, track rendering
├── data/       # Room database, GPX import/export, full backup/restore, trip operations (split, crop, rename)
├── stats/      # pure Kotlin stats engine: periods, records, rhythms, exploration
├── core/       # Android-free primitives: geodesy, segments, units
└── ui/         # Compose screens per feature: record, history, map, stats, offline, settings, theme
```

Detail: `AGENTS/ARCHITECTURE.md`. Domain vocabulary: `AGENTS/GLOSSARY.md`.

## Tech notes

- Map rendering via **MapLibre Native** (`org.maplibre.gl:android-sdk-opengl`), vector tiles from **OpenFreeMap** — a free, keyless source. Satellite and IGN modes use Esri World Imagery and the Géoplateforme WMTS respectively; 3D relief uses Terrarium DEM tiles.
- Offline maps use MapLibre's `OfflineManager` for the base map and a standalone tile store for the DEM, for both predefined packs and custom bbox areas.
- Local persistence via **Room** (trips, points, waypoints, waypoint media, offline areas) and **DataStore** (settings/preferences).
- No network calls except map tiles — no backend, no analytics, no account. Everything the app produces (tracks, photos, stats) stays in local storage.
- Map attribution (OpenStreetMap/ODbL, OpenMapTiles, Mapzen/Tilezen, Esri, IGN Géoplateforme) is shown on every map through MapLibre's attribution button, following the active style, and listed in full in Settings > About.

## License

MIT — see [LICENSE](LICENSE).

## Attribution

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) (ODbL), basemap by [OpenFreeMap](https://openfreemap.org) and [OpenMapTiles](https://openmaptiles.org), map engine [MapLibre Native](https://maplibre.org), terrain tiles by Mapzen/Tilezen (SRTM/NASA/USGS, GMTED, ETOPO1 and others) via AWS Open Data, satellite imagery by Esri, Maxar and Earthstar Geographics, Plan IGN © IGN — Géoplateforme.
