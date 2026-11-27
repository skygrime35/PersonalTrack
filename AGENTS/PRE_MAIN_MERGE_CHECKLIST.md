# Pre-merge checklist `develop → main`

> Referenced from `AGENTS.md`. Follow it in full before merging `develop` into `main`, every
> time. Update it if the pipeline changes (`scripts/deploy.sh`, `scripts/bump.sh`,
> `.github/workflows/ci.yml`) or if a new class of risky Room migration appears.

## Why this document exists

`main` is production. Merging into it does not ship by itself — `scripts/deploy.sh prod` does —
but merging is the point of no return in practice: after it, the next deploy sends this code to
the only phone that runs the app.

There is no safety net downstream of it. There is **no server-side database and no server-side
backup**: the Room database on the phone is the single copy of every trip ever recorded. An APK
rollback restores the download page, not the phone (`AGENTS/DEPLOYMENT.md` § 5). A Room migration
that drops or mangles data is irreversible unless a backup was taken beforehand.

CI (`.github/workflows/ci.yml`) runs the guardrail scripts, lint, unit tests and a debug build
on `push` to `main` and `develop` and on pull requests. A green run on `develop` is a
precondition, not a proof: it says nothing about recording, the tile, background survival or a
real migration — those are only exercised by the manual preprod pass, step 5. Everything below
also runs locally, so the promotion never waits on GitHub.

## Step 1 — Audit the diff `main..develop`

```bash
git log --oneline develop..main          # must be EMPTY: main has nothing develop lacks (else a hotfix escaped)
git log --oneline main..develop          # what is being promoted
git diff main..develop --stat            # size and shape of the batch

# Room schema and database code
git diff main..develop --stat -- 'app/schemas/**' 'app/src/main/kotlin/**/data/db/**'

# Build and packaging config (versionCode/versionName, buildTypes, signing, dependencies)
git diff main..develop -- 'app/build.gradle.kts' 'gradle/libs.versions.toml' 'gradle.properties'

# Permissions and components (a new permission or a changed service type is a release risk)
git diff main..develop -- 'app/src/main/AndroidManifest.xml'

# Deploy pipeline
git diff main..develop --stat -- 'scripts/**' '.github/workflows/**'
```

Read every changed file under `app/schemas/com.personaltrack.data.db.PersonalTrackDatabase/` and
every migration added to `app/src/main/kotlin/com/personaltrack/data/db/Migrations.kt` and
registered in `PersonalTrackDatabase` (`addMigrations(...)`, currently `MIGRATION_1_2` …
`MIGRATION_5_6`, schema version 6). Flag: a dropped or renamed column or table, a column type
change, a `NOT NULL` column added without a default, a recreate-copy-drop of a populated table
(the `MIGRATION_4_5` pattern), and — worst of all — a version bump with **no** matching
migration: this database declares no `fallbackToDestructiveMigration`, so Room throws on open
and the app is dead on every launch until a fixed build ships. A pure
`CREATE TABLE` / `ADD COLUMN … DEFAULT` is the routine case.

## Step 2 — Back up the real data before anything else

The production database lives on the phone and nowhere else.

- [ ] On the phone, run the app's own backup/export (Settings screen →
      `SettingsViewModel.exportBackup`, `data/backup/BackupManager.kt`): one ZIP holding
      `personaltrack.db`, `photos/`, `videos/` and a `manifest.json`. The DEM tile store is
      deliberately excluded — it is re-downloadable, not user data.
- [ ] Copy that archive **off the phone** (USB, or any transfer that does not go through a cloud
      account — the on-device guardrail is about the app, the owner's own file handling is his
      call, but the copy must exist somewhere other than the device being upgraded).
- [ ] Keep it until the new production build has been used for a few real trips.

Mandatory when the diff touches `app/schemas/` or the Room code. Cheap enough to do every time.

## Step 3 — Rehearse the migration on a copy of real data

Only meaningful if step 1 flagged a schema change; skip explicitly otherwise.

- [ ] Install the preprod app (`personaltrack-preprod-X.Y.Z.apk` from the pre-release, `applicationId
      com.personaltrack.preprod`) — it sits **beside** production and never touches its database.
- [ ] Restore the backup from step 2 into the preprod app through the in-app restore.
- [ ] Confirm the app starts (the migration runs at first database access, not at install) and
      that History, a trip detail, the heatmap and Stats all render the restored data.
- [ ] Check the counts that matter: number of trips, and points on the longest trip. A migration
      that silently empties a table looks fine on an empty screen.

A crash here is the whole point of the exercise. Fix on `develop`, redeploy preprod, restart at
step 3 with a fresh restore — never with the database the failed migration already touched.

## Step 4 — Confirm the preprod pre-release is `develop`

```bash
git rev-parse develop
gh release list --limit 5
gh release view v<X.Y.Z>-preprod.<versionCode> --json targetCommitish,isPrerelease,assets
```

- [ ] `targetCommitish` equals the SHA of `develop` and `isPrerelease` is `true`. If not, the
      pre-release is stale: `bash scripts/deploy.sh preprod` (after a `scripts/bump.sh` or a
      `gh release delete <tag> --cleanup-tag`, as `AGENTS/DEPLOYMENT.md` § 7 says) and check again.
- [ ] The build served is the one that was installed and used on the phone in step 3 — not a
      later commit that nobody tried.

## Step 5 — Manual pass on the phone (the real gate)

With the preprod app installed:

- [ ] Start recording from the Quick Settings tile, screen off, walk or drive a few minutes, stop
      from the tile. The trip is saved, continuous, with no stray points while stationary.
- [ ] Open the trip: map, waypoints, stats are coherent.
- [ ] Exercise every feature the batch touched, and the features next to it.
- [ ] Offline check if the batch touched the map: airplane mode, a downloaded area still renders
      with its tracks.
- [ ] GPX export and full backup still produce a readable file if the batch touched `data/`.

## Step 6 — Local checks

```bash
./gradlew ktlintCheck lintDebug
./gradlew testDebugUnitTest
python3 scripts/check_no_todos.py
python3 scripts/check_no_stubs.py
python3 scripts/check_file_size.py
python3 scripts/check_errors_registry.py
python3 scripts/check_no_emoji.py
```

- [ ] All green. `pre-commit run --all-files` covers the guardrail scripts in one call.
- [ ] `CHANGELOG.md` has a `## [X.Y.Z]` section for this release (`scripts/bump.sh` promotes
      `## [Unreleased]`), and `versionCode`/`versionName` in `app/build.gradle.kts` match it.
- [ ] Documentation touched by the batch was updated in the same commits (`AGENTS/`, `TODO.md`,
      an `AGENTS/errors/` record for every non-trivial error fixed on the way).

**Go/no-go**: one red check stops the promotion. Fix on `develop`, redeploy preprod, restart at
step 4.

## Step 7 — Merge and push, from a dedicated release worktree

The main checkout `/home/ubuntu/projects/PersonalTrack` stays on `develop` and **never changes
branch** (other sessions may be using it). The promotion runs in a temporary worktree on `main`;
`main` must not be checked out anywhere else.

```bash
cd /home/ubuntu/projects/PersonalTrack && git fetch origin
git worktree add ../PersonalTrack-release main
cd /home/ubuntu/projects/PersonalTrack-release
git merge --ff-only origin/main               # no-op when local main is current; stop if it fails
ln -s /home/ubuntu/projects/PersonalTrack/{keystore.properties,release.keystore,local.properties} .
git merge --no-ff develop -m "merge(main): release X.Y.Z — <one-line summary>"
git push origin main
```

The three symlinks bring the gitignored signing and SDK config into the worktree (gitignored
names, so the tree stays clean for `deploy.sh`). Without `keystore.properties` the release APK
would be unsigned: `scripts/deploy.sh prod` refuses before building.

`--no-ff` is required: one merge commit per release is what makes `main`'s history readable and
what `scripts/deploy.sh prod` checks against (`develop` must be an ancestor of HEAD).

**Do not create the tag by hand.** `scripts/deploy.sh prod` creates and pushes the annotated
`vX.Y.Z` itself, from the `versionName` in `app/build.gradle.kts`. A tag you place yourself on a
different commit makes the deploy refuse.

## Step 8 — Deploy production

From the release worktree (its first Gradle build is cold, so expect a longer run; check
`free -m` first, `TODO.md` § 5):

```bash
cd /home/ubuntu/projects/PersonalTrack-release
bash scripts/deploy.sh prod --dry-run     # read what it will do (git fetch and read-only gh queries)
bash scripts/deploy.sh prod
```

The script refuses unless the checkout is on `main`, clean, equal to `origin/main`, contains
`develop` and holds `keystore.properties`, and unless the tag `vX.Y.Z` is either absent or already
on HEAD, and the GitHub release `vX.Y.Z` is absent. It pushes the tag, then publishes the
GitHub Release (latest) with the APK and its `.sha256`. This step is public and permanent: go/no-go
is decided before it.

## Step 9 — Post-deployment verification

- [ ] `gh release view vX.Y.Z --json tagName,isLatest,isPrerelease,targetCommitish,assets` →
      `isLatest` true, `isPrerelease` false, `targetCommitish` = `git rev-parse main`, the assets
      `personaltrack-X.Y.Z.apk` and its `.sha256`; the notes are the CHANGELOG section.
- [ ] Download the APK from the Releases page and `sha256sum -c` it against the `.sha256` asset.
- [ ] Install it on the phone over the existing production app. It starts, the existing history is
      intact, trip and point counts match what step 3 predicted.
- [ ] Record one short trip end to end from the tile.
- [ ] Remove the release worktree (the symlinks are gitignored, so it counts as clean):
      `cd /home/ubuntu/projects/PersonalTrack && git worktree remove ../PersonalTrack-release`.
- [ ] Remove the task worktree: `git worktree remove ../PersonalTrack-<task>`.

## Step 10 — If something breaks

- **Bad release, nothing installed yet**: `bash scripts/deploy.sh rollback` (marks the previous
  release latest, demotes the bad one to a pre-release).
- **Bad APK already installed, no migration involved**: reinstall the previous version from its
  release asset.
- **Bad APK already installed, migration applied**: the schema on the phone has moved. Downgrading
  will fail or crash. Restore the step 2 backup into a clean install, then fix forward on
  `develop`. This is the scenario steps 2 and 3 exist to prevent.
- **Any non-trivial error met along the way**: write its record in `AGENTS/errors/<domain>/` in
  the same commit as the fix (`AGENTS/errors/README.md`).

## Links

- `AGENTS/DEPLOYMENT.md` — pipeline detail, GitHub Releases, scripts, rollback limits
- `AGENTS/adr/0004-develop-main-preprod-flow.md` — why this flow exists
- `AGENTS/COMMANDS.md` — full command reference
- `AGENTS/errors/README.md` — fixed-error registry
