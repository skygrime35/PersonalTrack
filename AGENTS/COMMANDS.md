# COMMANDS — full reference

> Every command an agent needs on this project, in one place. `AGENTS.md` lists only the vital
> subset. Keep this file up to date whenever a script, task or check is added.
>
> **Bash CWD persists between calls**: prefix commands with an absolute path
> (`cd /home/ubuntu/projects/PersonalTrack && ...`, or the worktree path) rather than assuming
> where the shell is.

## Gradle

```bash
./gradlew ktlintCheck lintDebug          # lint — must stay at zero errors
./gradlew ktlintFormat                   # auto-format, run before committing
./gradlew testDebugUnitTest              # JVM unit tests (JUnit + Robolectric)
./gradlew assembleDebug                  # debug APK
./gradlew assemblePreprod                # preprod APK -> app/build/outputs/apk/preprod/app-preprod.apk
./gradlew assembleRelease                # signed release APK (needs keystore.properties)
```

Run part of the suite (JVM tests live in `app/src/test/kotlin/`, Robolectric where Android is
needed; there is no instrumented `androidTest` suite):

```bash
./gradlew testDebugUnitTest --tests 'com.personaltrack.stats.MeasureFormatterTest'   # one class
./gradlew testDebugUnitTest --tests 'com.personaltrack.stats.smoothing.*'            # one package
```

`assemblePreprod` and `assembleRelease` both need `keystore.properties` at the project root
(gitignored, never committed). Android Lint treats `MissingTranslation` and `ExtraTranslation` as
errors: a string added to `res/values/` must land in `values-fr/`, `values-es/` and `values-de/`
in the same commit.

**Never raise the Gradle memory settings in `gradle.properties`** to make a build pass — the
frugal values are deliberate on this shared host (absolute guardrail).

## Guardrail scripts

Python standard library only, exit 1 on violation. Run from the repository root.

```bash
python3 scripts/check_no_todos.py        # no TODO/FIXME/XXX/HACK/OPTIMIZE/REVIEW (exempt: "TODO §N", TODO.md)
python3 scripts/check_no_stubs.py        # no TODO(), NotImplementedError, "not implemented" throw
python3 scripts/check_file_size.py       # file <= 400 LOC, function <= 75 LOC (allowlist: 600, or its max=N ceiling)
python3 scripts/check_errors_registry.py # AGENTS/errors/ frontmatter, domains, sections, index
python3 scripts/check_no_emoji.py        # no emoji in the scanned .md, strings.xml, app/src/main .kt, *.gradle.kts
python3 .claude/orchestration/check_agent_refs.py --doc AGENTS.md --agents-dir ~/.claude/agents \
  --agents-dir .claude/agents --config .claude/orchestration.yml   # orchestration doc vs installed subagent types
```

All of them run through pre-commit (`.pre-commit-config.yaml`). The five `scripts/check_*.py` also
run as the first step of `.github/workflows/ci.yml` (before lint, unit tests and the debug build),
on `push` to `main` and `develop` and on pull requests; `check_agent_refs.py` is pre-commit only
(it reads the machine-local `~/.claude/agents`, absent on CI runners).

## Developer tools (one-off, output committed)

```bash
python3 scripts/gen_egm96_grid.py                    # download the NGA EGM96 15' grid, write the resource
python3 scripts/gen_egm96_grid.py --source FILE.pgm   # use an already-downloaded egm96-15.pgm instead
```

Regenerates `app/src/main/res/raw/egm96_15min.bin` (~2 MB), the bundled geoid undulation grid
`stats/elevation/Geoid` reads to convert stored GNSS altitude (WGS84 ellipsoid) to mean sea level.
Not part of any build step: a **developer-run, one-off generator** — its output is a committed
binary asset, regenerated only if the source grid or the on-disk format changes (see the script's
own docstring for both). Fetches the public-domain NGA EGM96 15-arc-minute grid, redistributed by
GeographicLib, from the first of three mirrors that responds
(`https://downloads.sourceforge.net/project/geographiclib/geoids-distrib/egm96-15.tar.bz2`, a
SourceForge project-files fallback, and a GitLab mirror) — developer tooling only, like the GNSS
bench below, never at app runtime (see the no-network guardrail in `AGENTS.md`).

## GNSS evaluation bench (dev tooling; data and runs outside the repo)

```bash
python3 scripts/eval/fetch_datasets.py         # once: real phone fixes + ground truth -> /home/ubuntu/data/gnss-datasets/raw (~90 MB)
python3 scripts/eval/convert_datasets.py       # once: common CSVs + manifest.json (TUNING / HOLDOUT split)
scripts/eval/run_bench.sh <label>              # build + replay + maps -> /home/ubuntu/data/gnss-bench/runs/<UTC stamp>-<label>/
BENCH_SETS=TUNING BENCH_INTERVALS=7 BENCH_RENDER=none scripts/eval/run_bench.sh quick   # subset, no images
GRADLE_LOCK=/path/to/lock scripts/eval/run_bench.sh <label>                            # serialize with other Gradle users
BENCH_BASELINE=<run dir>[,<run dir>] scripts/eval/run_bench.sh <label>                  # also print the composite score vs that baseline
python3 scripts/eval/score_bench.py <run dir> <baseline run dir>...              # composite score only (definition: DOCS/research/tracking-precision-2/bench.md)
```

Replays real smartphone traces (Android Location API fixes with a reference-receiver truth) and
the synthetic scenarios (`PipelineEvaluationTest`, `BadBearingScenarios`, `BreakPatternScenarios`)
through the production recording pipeline (`recording/PipelineReplay.replayCurrent`: `FixPipeline`,
auto-pause purge, `TripFinalizer`, `TrackPresenter`), at 1 s, 3 s and 7 s (`BENCH_INTERVALS`); a *prerecorded* scenario (a
trip as the pre-0.21 recorder stored it) is presented as stored (`presentStored`) instead. Entry point `app/src/test/kotlin/com/personaltrack/eval/
BenchRunnerTest`, which skips itself unless `-Pbench.runDir` is given, so `testDebugUnitTest` stays
offline. Writes `results.json`, `summary.md`, one CSV per case and, with
`scripts/eval/render_bench.py`, one PNG per case on an OpenStreetMap background (tiles cached in
`/home/ubuntu/data/gnss-bench/tile-cache`). Datasets, licences, metric definitions and the split:
`DOCS/research/tracking-precision-2/bench.md`. Network at dev time only (Zenodo, GitHub LFS, OSM
tiles); the renderer runs in a venv at `/home/ubuntu/data/gnss-bench/venv` (created by
`run_bench.sh` with `uv` if missing).

## Owner-trip replay (dev tooling; private data and outputs under /home/ubuntu/data/owner-trips/)

```bash
GRADLE_LOCK=/path/to/lock scripts/eval/run_owner_trip.sh <export.gpx> <out dir> [schedule.txt]   # build + replay + criterion + images
GRADLE_LOCK=/path/to/lock scripts/eval/run_owner_trip.sh <trip-archive.zip> <out dir>              # same, from a preprod field-log export
python3 scripts/eval/owner_trip.py <out dir> [--path recorder|stored|both] [--render offsets|all|none]   # criterion (and images) only
python3 scripts/eval/owner_trip_render.py <out dir> <recorder|stored> <t0> <t1> <name>             # one window as an image
```

Replays one of the owner's PersonalTrack GPX exports through today's code: the trip as stored, presented the way the app
shows it now, and the recorder (`FixPipeline` with auto-pause and purge, `TripFinalizer`, `TrackPresenter`) fed the
same fixes under a settings schedule (`schedule.txt`: one line per change, `<ISO-8601 UTC or epoch ms>
interval=<3|7|12> autopause=<on|off> ultra=<on|off>`; inferred from the stored cadence and stops when absent, the
inference written to `replay/schedule.txt`). Entry point `app/src/test/kotlin/com/personaltrack/eval/OwnerTripReplayTest`,
skipped unless `-Powner.gpx` is given (`app/build.gradle.kts` forwards `-Powner.*`); it refuses an output directory inside
the repository. `scripts/eval/owner_trip.py` computes the revised stop criterion (`criterion.json`, `criterion.md`) and
renders every drawn offset over 15 m on an OpenStreetMap background (tiles by z/x/y, cached in
`/home/ubuntu/data/owner-trips/tile-cache`; venv `/home/ubuntu/data/owner-trips/venv`, created with `uv` if missing).
Privacy rules and the criterion: `DOCS/research/tracking-precision-2/bench.md`, "Owner trips".

Given a preprod trip archive (trip detail > "export with field log": `trip.gpx` + `fieldlog.ndjson` + `manifest.json`;
`-Powner.fieldlog`), the recorder replays every fix the phone delivered (not only the stored ones) under the settings
timeline the log recorded, and `replay/fieldlog_compare.csv` plus the `fieldlog` block of `metrics.json` (and of
`criterion.md`) compare its decisions with the app's, fix by fix. A `schedule.txt` still overrides the logged timeline.
Format and details: `bench.md`, "Field log".

### Owner-trip regression matrix

```bash
GRADLE_LOCK=/path/to/lock scripts/eval/run_owner_matrix.sh <label> [gradle worktree]   # build + every trip x variant + summary
scripts/eval/run_owner_matrix.sh --compare <labelA> <labelB>                            # B against A, exit 1 on a regression
python3 scripts/eval/owner_matrix_truth.py propose <cell dir> [--exclude ISO/ISO ...]   # candidate departures for a ground truth
```

Replays every export of `/home/ubuntu/data/owner-trips/preprod/` under every settings variant its fixes allow (its
recorded schedule from `schedules/<trip>.txt`, then forced 3 / 7 / 12 s and ultra-precision, each with auto-pause on and
off, never upsampled) in one JVM (`OwnerTripMatrixTest`, skipped unless `-Powner.matrix`; `OWNER_THREADS` cells at once,
default 2), then judges each cell with the revised criterion and the private ground truth
(`/home/ubuntu/data/owner-trips/ground-truth/<trip>.json`: still windows, real departures, walk-ins) and writes
`/home/ubuntu/data/owner-trips/matrix/<label>/summary.{md,json}`. The gradle worktree is the code replayed (default this
checkout); the judging scripts always come from the checkout holding the script, so two labels are judged alike. An
existing label is never overwritten. Same privacy rules as the replay; details in `bench.md`, "Regression matrix".

### Global map memory probe

```bash
./gradlew testDebugUnitTest --tests 'com.personaltrack.eval.GlobalMapMemoryProbeTest' -i \
  -Powner.mapmem=/home/ubuntu/data/owner-trips/preprod [-Powner.mapmem.scale=5]
```

Heap the global map's "all periods" load keeps and peaks at over the owner's exports (one trip a file), and the check
that the streamed load shows what the whole-history load did (HUD totals, 2 m lines identical, HALO within 1 cm); with
`scale`, every trip loaded N times over. Prints sizes and counts only (`probe:` lines), never a coordinate; skipped
without `-Powner.mapmem`.

`OWNER_PERIODS=<log.zip>[,...]` adds every logged settings period of preprod field logs (trip archives, or bare
`.ndjson` from "export all") as a trip of its own, replayed under its own setting and every other one its delivered
fixes can stand for (`FieldLogPeriods`, `-Powner.periods`); `OWNER_TRIPS=none` leaves the GPX exports out.

## pre-commit

```bash
pre-commit install                       # once per clone or worktree — wires .pre-commit-config.yaml
pre-commit run --all-files               # run every hook over the whole repository
pre-commit run <hook-id> --all-files     # run one hook
git commit --no-verify                   # bypass — only with an explicit reason, never routine
```

## Version and release

```bash
bash scripts/bump.sh X.Y.Z --dry-run     # show the version bump and the CHANGELOG promotion
bash scripts/bump.sh X.Y.Z               # versionCode +1, versionName, CHANGELOG, commit "chore: bump to X.Y.Z"
```

Refused on `main`. Run it on `develop`.

## Deploy

```bash
scripts/deploy.sh preprod  [--allow-branch] [--allow-unpushed] [--no-curl] [--dry-run]
scripts/deploy.sh prod     [--allow-unpushed] [--no-curl] [--dry-run]
scripts/deploy.sh rollback [--dry-run]
```

`preprod`: from a clean `develop` matching `origin/develop`. `prod`: from the release worktree, a
clean `main` matching `origin/main`, containing `develop` and holding `keystore.properties` — it creates and pushes the tag `vX.Y.Z` itself, so never
tag by hand. `rollback` is production-only (preprod has no rollback by design).

`--allow-branch` (preprod only) skips the branch guard and `--allow-unpushed` the remote check:
both exist to test the script, not to deploy. `--no-curl` skips the post-publish probe.
`PT_SRV_ROOT=/tmp/srv` retargets the served root for a local rehearsal.

## Environments

```bash
# which commit is actually served (basic auth on both pages)
curl -fsS -u '<user>:<pass>' https://preprod-personaltrack.51-178-48-244.nip.io/version.json
curl -fsS -u '<user>:<pass>' https://personaltrack.51-178-48-244.nip.io/version.json

# compare with the branch
git rev-parse --short develop
git rev-parse --short main
```

A `401` means the credentials are missing, not that the environment is down.

## Containers (host)

Compose project `personaltrack`, two nginx services, files served from
`/srv/personaltrack/{prod,preprod}/public/`.

```bash
cd /home/ubuntu/projects/PersonalTrack/deploy
docker compose -p personaltrack ps
docker compose -p personaltrack logs --tail 50 preprod
docker compose -p personaltrack up -d
docker compose -p personaltrack restart preprod
```

Shared host: never a global `docker system|volume|container prune`, never another project's
containers or vhosts. Safe: `docker image prune -f`.

## Git worktrees

One session = one worktree, branched from `develop`.

```bash
cd /home/ubuntu/projects/PersonalTrack
git worktree add ../PersonalTrack-<task> -b <type>/<task> develop
git worktree list
git worktree remove ../PersonalTrack-<task>       # once the branch is merged
```

Inside a worktree, before the first change: `git branch --show-current` then
`git status --short`. On a tree shared with other agents: never `git stash`, `git add -A`,
`git checkout`, `git reset`.

## Merge and promotion

In a dedicated release worktree; the main checkout stays on `develop` and never switches branch.

```bash
cd /home/ubuntu/projects/PersonalTrack && git fetch origin
git worktree add ../PersonalTrack-release main
cd /home/ubuntu/projects/PersonalTrack-release
git merge --ff-only origin/main
ln -s /home/ubuntu/projects/PersonalTrack/{keystore.properties,release.keystore,local.properties} .
git merge --no-ff develop -m "merge(main): release X.Y.Z — <summary>"
git push origin main
bash scripts/deploy.sh prod             # no manual tag: it creates and pushes vX.Y.Z
cd /home/ubuntu/projects/PersonalTrack && git worktree remove ../PersonalTrack-release
```

Full gate: `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md` (steps 7 to 9).

## Searching the repository

```bash
grep -ril "<symptom keyword>" AGENTS/errors/      # before debugging anything
grep -rn "<term>" app/src/main/kotlin             # exclude app/build/ and .gradle/ from any wide search
```
