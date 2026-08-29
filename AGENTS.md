# PersonalTrack — agent instructions

Native Android app (Kotlin 2.1 / Jetpack Compose, minSdk 29, targetSdk 35): personal GPS
movement tracker, 100 % on-device. Quick Settings tile toggles a foreground recording
service; history, heatmap, stats and offline maps read from a local Room database.

## Agent behaviour

- Establish the current branch before the first change; this repo has a single
  `main` branch that both develops and deploys, so any push here ships.
- Stage only the files you modified for the task at hand — don't fold in unrelated
  drift from files another concern touched.
- Touch only what the request implies; no anticipated flexibility, no incidental
  refactors riding along with a fix.

## Multi-agent orchestration

Token economy rule: never let a costly model handle a simple task. Order of
capability (and cost), highest first: Opus, Sonnet.

**The orchestrator is a role, not a model**: it is the agent in direct dialogue
with the user, whatever model runs it. Its job is to decompose the request and
delegate each subtask to the cheapest model capable of doing it correctly. An
orchestrator does not itself do work a lower model would do as well, and does
not downgrade a task that demands the higher capability. This distribution is
decided at planning time, before execution starts, not improvised along the way.

The orchestrator may mobilize as many agents as needed, without arbitrary limit,
and must launch them in parallel as soon as they are independent, subject to the
isolation required below, which is its precondition, not an optional precaution.

Within Sonnet and Opus, a second axis complements model choice: reasoning depth
(effort), calibrated via dedicated subagent types defined in `~/.claude/agents/`
(machine-local configuration, absent if this repo is cloned elsewhere):
`sonnet-quick` (low effort, mechanical bounded edits), `sonnet-standard` (medium
effort, default delegation), `sonnet-deep` (high effort, heavy context or
non-trivial debugging), `opus-deep` (xhigh effort, complex and critical work
beyond Sonnet's capacity). If these types are not available on the executing
machine, fall back to model selection alone (the `model` parameter of the Agent
tool) and the default session effort.

The main agent, the one in continuous dialogue with the user, delegates code
modifications to a dedicated agent it prompts itself with the necessary context,
rather than reading files, iterating and writing directly. Main lever: a file
read by the main agent is re-billed on every following turn of the session; read
by a subagent, it is paid once then discarded.

**Threshold.** Delegating costs a context prompt, an agent startup and a report.
Below that cost (editing one or two lines in a file already in context, a
trivial fix with no exploration) the main agent does it itself. Delegation
becomes mandatory as soon as the task requires exploring, iterating, or touching
several files. If delegation is unavailable (harness restricting agent launch,
permission denied), the main agent executes itself and says so — an optimization
rule never blocks the task. The delegated agent's tier follows the calibration
above; context economy does not exempt from token economy, the two combine.

If the user makes a request unrelated to the previous one while an agent is
still working, launch a second agent in parallel rather than queueing. Never
make an independent request wait because another is in progress.

**Isolation is mandatory: it is the precondition of parallelization, not an
optional precaution.** Two agents writing in the same working tree destroy each
other's work (a known failure mode: one agent's `git stash` carrying away
another's changes, leaving an orphan migration with no error anywhere). Impose
one of the two forms:

- disjoint file sets, enumerated in each agent's prompt, forbidden to leave;
  sufficient if no agent commits;
- isolated git worktrees, one per agent; mandatory as soon as perimeters may
  overlap, an agent commits or stashes, or a Room migration is in play.

Absolute bans on a shared tree: `git stash`, `git add -A`, `git checkout`,
`git reset`. Telling each agent what the others are doing remains necessary,
but that is declarative coordination — it does not replace isolation.

Before decomposing a request and distributing it to agents, the orchestrator
asks the user questions without restraint, as many as needed, whenever doubt
remains about the real intent. Better to clear the ambiguity upstream than to
hand subagents a misread instruction they would execute faithfully but beside
the need.

The session label of a dispatched agent describes the task in a few words (for
example "Rename variable X", "Debug JWT refresh race"), without prefixing model
or effort: the agent panel already shows them as a badge via
`~/.claude/subagent-statusline.sh`, a machine-local configuration. If that
configuration is absent (repo cloned elsewhere), fall back to the format
`<model>(<effort>): <task>` so the information survives at a glance.

Dispatched agents report findings, not execution narratives: result first, no
restatement of the task, no play-by-play. Density applies to the prose, never
to the work — no shortcut on tests, verification, or flagged risks.

## Guardrails (absolute)

- **All user data stays on the device.** Never add a network call except map-tile
  traffic: OpenFreeMap base styles, AWS elevation-tiles-prod Terrarium DEM tiles for
  the 3D hillshade, — SATELLITE map mode only, owner's-choice decision (0.5.0) —
  Esri World Imagery (`server.arcgisonline.com` `World_Imagery/MapServer`), and — IGN
  map mode only, owner's-choice decision (0.6.0) — Géoplateforme Plan IGN
  (`data.geopf.fr` WMTS) — four endpoints total — no telemetry, no accounts, no cloud
  sync of any kind.
- **Never commit secrets**: `release.keystore`, `keystore.properties`,
  `.keystore-pass.txt`, `local.properties` are gitignored and must stay out of git.
- **Do not raise Gradle memory settings** in `gradle.properties`. This project builds on
  a shared 11 GB host running other live services; the frugal values are deliberate.
- **Docs are updated in the same commit as the code that obsoletes them.**
- OSM/ODbL and Mapzen/Tilezen attribution is centralized in Settings > About
  (owner's decision for this personal, non-distributed app) — keep that section
  accurate; on-map attribution must be restored before any public distribution.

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
- Source language is English (`res/values/`); every translatable string also lives in
  `values-fr/`, `values-es/`, `values-de/` — lint treats `MissingTranslation` /
  `ExtraTranslation` as errors. Language and units are user settings: never call
  `Locale.getDefault()` for display, take the locale from `AppLocale.locale(context)` /
  `LocalConfiguration`, and format measures through `MeasureFormatter` (`stats/`, pure)
  via `rememberMeasureFormatter()`. ktlint with `max_line_length = 140` (see `.editorconfig`).
- MapLibre callbacks that must survive a `callbackFlow`'s `close()` run in
  `NonCancellable` — see `OfflineAreaManager` before imitating that pattern.
- Engines (`recording/`, `stats/`, `data/gpx`) keep their logic in pure, JVM-testable
  classes; Android glue stays thin. New logic follows that split.

## Known, accepted UX limitations (do not re-flag in audits)

- **MapLibre content is invisible to TalkBack** (tracks, waypoint pins, chevrons render as
  native GL layers with no accessibility nodes). Structural to MapLibre; waypoints stay
  reachable through the History/TripDetail lists. A map-side fallback would be a feature,
  not a fix.
- **Default waypoint pin colors are theme-invariant** (`WaypointPinBitmaps` rasterizes fixed
  slate tones): dataviz choice so pins read on light, dark and satellite base maps alike.
- **No tablet/expanded-width adaptation** (no NavigationRail/WindowSizeClass): deliberate for
  this single-user, phone-first app.
- **Bottom bar stays visible on stacked screens** (History/Stats/OfflineMaps keep the
  Settings tab highlighted): owner's quick-access choice over strict M3 top-level-only.

## Deployment

`deploy/docker-compose.yml` serves the APK download page on `127.0.0.1:6401` behind the
host nginx (`personaltrack.51-178-48-244.nip.io`, basic auth). Teardown:
`/new-project --teardown=personaltrack` from Claude Code. Never edit other projects'
nginx vhosts or containers on this host.

`deploy/public/` is the only directory nginx serves — it is the sole source to edit
for the download page. `site/` is a pre-`deploy/` scaffold with no build or deploy
link to `deploy/public/`; edits there never reach the live page and it has already
drifted out of sync. Treat it as dead until removed.

## Knowledge index (load on demand)

- `AGENTS/ARCHITECTURE.md` — package map, data flow, process-death recovery model.
- `AGENTS/adr/0001-offline-maps.md` — why OfflineManager + OpenFreeMap (not PMTiles).
- `AGENTS/adr/0002-dem-offline-store.md` — why DEM (relief) gets its own SQLite store + OkHttp
  downloader instead of OfflineManager.
- `AGENTS/adr/0003-corridor-3d-chunks.md` — why 3D-corridor prefetch uses a persistent chunk queue +
  two refcounted stores instead of on-open downloads. (Feature parked — see below.)
- `AGENTS/terrain3d-parked.md` — the true-3D screen + corridor downloads were removed in 0.4.1;
  full inventory, hard-won lessons, and the reinstatement runbook (git tag `terrain3d-v0.4.0`).
- `SPECS.md` — original brief, must-haves with acceptance criteria, orchestration table.
