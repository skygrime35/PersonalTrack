# PersonalTrack

A personal, fully offline GPS tracking app for Android — record your movements with one tap, review them on a map, and never send a byte off the device.

- Start/stop recording from a Quick Settings tile, no need to open the app
- Offline maps: download packs or custom drawn areas, view position and tracks with no network at all
- Heatmap and per-trip map view, plus stats (distance, duration, records, rhythms, exploration)
- GPX import/export and full local backup/restore — all data stays on-device, no account, no cloud

## Install on your phone

Two builds are published, both behind the same basic auth:

| Basic auth | Value |
|---|---|
| User | `romain` |
| Password | `Ptrack-2026-preprod` |

WARNING **Security**: these credentials are in plaintext in the README by the owner's explicit
decision (**private** repository, single user, download page only). To rotate: on the host,
`printf 'romain:%s\n' "$(openssl passwd -apr1 '<new>')" | sudo tee /etc/nginx/htpasswd-personaltrack`
(`htpasswd` is not installed there), then update this table. Git history keeps old values.


| | Page | App on the phone |
|---|---|---|
| Production | `https://personaltrack.51-178-48-244.nip.io` | PersonalTrack |
| Preproduction | `https://preprod-personaltrack.51-178-48-244.nip.io` | PersonalTrack Preprod |

They have different application ids, so **they install side by side** and keep entirely separate
data. The preprod app is where a new version is tried before it is promoted; the production app
is the one that holds your real history. Install production if you just want to use the app.

1. Open the page on the phone and download the APK.
2. Android will refuse to install an APK from outside the Play Store until you allow it: when prompted, enable **install from this source** (or **unknown sources** for your browser/file manager) and confirm the install.
3. On first launch, grant permissions:
   - Location: choose **Allow all the time** (not just "while using the app") — the recording service needs it to keep tracking with the screen off.
   - Notifications: allow them — the foreground recording notification (duration + distance) is how Android keeps the service alive.
4. Disable battery optimization for the app (Settings → Apps → PersonalTrack → Battery → Unrestricted, or equivalent on your OEM's skin). Some manufacturers (Xiaomi, Samsung, etc.) aggressively kill background services otherwise, which would cut recordings short.
   The **Make recording reliable** card at the top of Settings walks through these steps (and, on Xiaomi/Redmi/POCO, Autostart and battery saver) and shows what is still to do; lock the app in the recent apps screen too.
5. Add the tile to your Quick Settings panel: open the panel, tap the pencil/edit icon, then drag the PersonalTrack tile into your active tiles. Both apps publish a tile — while testing the preprod build, keep only the one you mean to use.

Each page also serves `version.json`, which says exactly which commit it is offering.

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
- The branch is merged into `develop` (`--no-ff`), then `scripts/deploy.sh preprod` publishes the preprod APK and page.
- The build is installed on the phone as the preprod app and used for real — that manual pass is the project's only end-to-end test.
- Promotion follows `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md`: merge `develop` into `main`, push, then `scripts/deploy.sh prod` (which creates and pushes the `vX.Y.Z` tag itself).
- Nothing deploys on push: both deploys are explicit script runs, and `scripts/deploy.sh rollback` restores the previous production APK.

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
- Attribution (OpenStreetMap/ODbL, Mapzen/Tilezen) is centralized in Settings > About.

## Hosting

Both download pages are static sites served by nginx (`deploy/docker-compose.yml`, compose project `personaltrack`), bound to `127.0.0.1:6401` (production) and `127.0.0.1:6403` (preproduction) and exposed through nginx vhosts with basic auth. Served files live outside the git checkout, under `/srv/personaltrack/{prod,preprod}/public/`. The pages only serve the APK and installation notes — they have no access to and never receive any of the app's data. Detail: `AGENTS/DEPLOYMENT.md`.

## License

MIT — see [LICENSE](LICENSE).
