# PersonalTrack

A personal, fully offline GPS tracking app for Android — record your movements with one tap, review them on a map, and never send a byte off the device.

- Start/stop recording from a Quick Settings tile, no need to open the app
- Offline maps: download packs or custom drawn areas, view position and tracks with no network at all
- Heatmap and per-trip map view, plus stats (distance, duration, records, rhythms, exploration)
- GPX import/export and full local backup/restore — all data stays on-device, no account, no cloud

## Install on your phone

1. Open `https://personaltrack.51-178-48-244.nip.io` on the phone and download the APK. The page is behind basic auth; credentials are provided separately.
2. Android will refuse to install an APK from outside the Play Store until you allow it: when prompted, enable **install from this source** (or **unknown sources** for your browser/file manager) and confirm the install.
3. On first launch, grant permissions:
   - Location: choose **Allow all the time** (not just "while using the app") — the recording service needs it to keep tracking with the screen off.
   - Notifications: allow them — the foreground recording notification (duration + distance) is how Android keeps the service alive.
4. Disable battery optimization for PersonalTrack (Settings → Apps → PersonalTrack → Battery → Unrestricted, or equivalent on your OEM's skin). Some manufacturers (Xiaomi, Samsung, etc.) aggressively kill background services otherwise, which would cut recordings short.
5. Add the tile to your Quick Settings panel: open the panel, tap the pencil/edit icon, then drag the PersonalTrack tile into your active tiles.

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

Signed release build: create a `keystore.properties` file at the project root (never committed — see `.gitignore`) pointing to your own keystore:

```
storeFile=/path/to/your.keystore
storePassword=CHANGE_ME
keyAlias=CHANGE_ME
keyPassword=CHANGE_ME
```

Then:

```bash
./gradlew assembleRelease
```

## Architecture

Plain Kotlin + Jetpack Compose (Material 3), organized by domain rather than by layer. Each package below owns its own logic end to end (data, engine, or screens); `ui/` holds only Compose screens and view models, wired against the other packages.

```
app/src/main/kotlin/com/personaltrack/
├── recording/  # foreground location service, quick settings tile, auto-pause, trip finalization
├── map/        # MapLibre setup, styles, offline area download/management, track rendering
├── data/       # Room database, GPX import/export, full backup/restore, trip operations (split, trim, rename)
├── stats/      # pure Kotlin stats engine: periods, records, rhythms, exploration
└── ui/         # Compose screens per feature: record, history, map, stats, offline, settings, theme
```

## Tech notes

- Map rendering via **MapLibre Native** (`org.maplibre.gl:android-sdk`), tiles from **OpenFreeMap** — a free, keyless vector tile source. Attribution to OpenStreetMap contributors (ODbL) is displayed on the map, as required by the license.
- Offline maps use MapLibre's `OfflineManager` against the same OpenFreeMap style, for both predefined packs and custom bbox areas.
- Local persistence via **Room** (trips, points, waypoints, offline regions) and **DataStore** (settings/preferences).
- No network calls except fetching map tiles and, optionally, downloading offline packs — no backend, no analytics, no account. Everything the app produces (tracks, photos, stats) stays in local storage.

## Hosting / teardown

The download page is a static site served by nginx (`deploy/docker-compose.yml`), bound to `127.0.0.1:6401` and exposed through an nginx vhost with basic auth. It only serves the APK and installation notes — it has no access to and never receives any of the app's data.

To tear it down cleanly:

```
/new-project --teardown=personaltrack
```

(run via Claude Code)

## License

MIT — see [LICENSE](LICENSE).
