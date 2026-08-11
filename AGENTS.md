# PersonalTrack — agent instructions

Native Android app (Kotlin 2.1 / Jetpack Compose, minSdk 29, targetSdk 35): personal GPS
movement tracker, 100 % on-device. Quick Settings tile toggles a foreground recording
service; history, heatmap, stats and offline maps read from a local Room database.

## Guardrails (absolute)

- **All user data stays on the device.** Never add a network call except map-tile
  traffic (OpenFreeMap) — no telemetry, no accounts, no cloud sync of any kind.
- **Never commit secrets**: `release.keystore`, `keystore.properties`,
  `.keystore-pass.txt`, `local.properties` are gitignored and must stay out of git.
- **Do not raise Gradle memory settings** in `gradle.properties`. This project builds on
  a shared 11 GB host running other live services; the frugal values are deliberate.
- **Docs are updated in the same commit as the code that obsoletes them.**
- OSM/ODbL attribution on every map surface is a legal requirement, not decoration.

## Verified commands

```bash
./gradlew ktlintCheck lintDebug          # lint — must stay at zero errors
./gradlew testDebugUnitTest              # JVM unit tests (JUnit + Robolectric)
./gradlew assembleDebug                  # debug APK
./gradlew assembleRelease                # signed release APK (needs keystore.properties)
./gradlew ktlintFormat                   # auto-format before committing
```

## Conventions

- Commits: conventional (`feat:`/`fix:`/`test:`/`chore:`/`docs:`), atomic per concern.
- UI language is English; ktlint with `max_line_length = 140` (see `.editorconfig`).
- MapLibre callbacks that must survive a `callbackFlow`'s `close()` run in
  `NonCancellable` — see `OfflineAreaManager` before imitating that pattern.
- Engines (`recording/`, `stats/`, `data/gpx`) keep their logic in pure, JVM-testable
  classes; Android glue stays thin. New logic follows that split.

## Deployment

`deploy/docker-compose.yml` serves the APK download page on `127.0.0.1:6401` behind the
host nginx (`personaltrack.51-178-48-244.nip.io`, basic auth). Teardown:
`/new-project --teardown=personaltrack` from Claude Code. Never edit other projects'
nginx vhosts or containers on this host.

## Knowledge index (load on demand)

- `AGENTS/ARCHITECTURE.md` — package map, data flow, process-death recovery model.
- `AGENTS/adr/0001-offline-maps.md` — why OfflineManager + OpenFreeMap (not PMTiles).
- `SPECS.md` — original brief, must-haves with acceptance criteria, orchestration table.
