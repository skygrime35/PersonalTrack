# DEPLOYMENT — branches, environments, scripts, host

> Read before touching `scripts/deploy.sh`, `scripts/bump.sh` or the GitHub Releases.
> Update in the same commit as any change to the pipeline.
> Decision records: `AGENTS/adr/0004-develop-main-preprod-flow.md` (flow),
> `AGENTS/adr/0008-distribute-through-github-releases.md` (distribution). Gate before promoting to
> production: `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md`.

## 1. The two environments

| | Preproduction | Production |
|---|---|---|
| Branch | `develop` | `main` |
| Published as | GitHub **pre-release** | GitHub **Release**, marked latest |
| Tag | `vX.Y.Z-preprod.<versionCode>` (on `develop` HEAD) | `vX.Y.Z` (on `main` HEAD) |
| Release title | `PersonalTrack X.Y.Z preprod (<versionCode>)` | `PersonalTrack X.Y.Z` |
| Assets | `personaltrack-preprod-X.Y.Z.apk` + `.sha256` | `personaltrack-X.Y.Z.apk` + `.sha256` |
| Notes | CHANGELOG `[Unreleased]` (else the current section) + sha | CHANGELOG `[X.Y.Z]` section + sha256 |
| `applicationId` | `com.personaltrack.preprod` | `com.personaltrack` |
| App name on the phone | PersonalTrack Preprod | PersonalTrack |
| `versionName` | `X.Y.Z-preprod` | `X.Y.Z` |
| Gradle task | `./gradlew assemblePreprod` | `./gradlew assembleRelease` |
| Deploy command | `bash scripts/deploy.sh preprod` | `bash scripts/deploy.sh prod` |

Releases live at `https://github.com/skygrime35/PersonalTrack/releases`. Both APKs are signed with
the same release keystore, so an install can be upgraded in place; the differing `applicationId` is
what lets the two apps live side by side on the phone. The build and the signing happen on the
host: the keystore never leaves it.

**Nothing deploys by itself.** No push, no merge and no CI job ships anything: a deploy is a
human running a script on the host, which needs the GitHub CLI (`gh`) authenticated with write
access to the repository (`gh auth status`). `.github/workflows/ci.yml` runs the guardrail
scripts, lint, unit tests and a debug build, on `push` to `main` and `develop` and on every pull
request, and never releases. The same guardrail scripts run locally through pre-commit
(`.pre-commit-config.yaml`) and in `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md` § 6.

## 2. The flow, end to end

1. **Branch from `develop`, in its own worktree**:
   `git worktree add ../PersonalTrack-<task> -b <type>/<task> develop`.
   One session = one worktree. Never modify `main` or `develop` directly.
2. **Work, then merge into `develop`** with `git merge --no-ff`. Push `develop`.
3. **Bump when the batch is worth a version**: `bash scripts/bump.sh X.Y.Z` on `develop`
   (refused on `main`) — increments `versionCode`, sets `versionName`, promotes the
   `## [Unreleased]` section of `CHANGELOG.md` to `## [X.Y.Z] - <date>`, and commits
   `chore: bump to X.Y.Z`. Dry run: `--dry-run`.
4. **Deploy preproduction**: `bash scripts/deploy.sh preprod`, from a clean `develop` that is
   pushed. Builds the `preprod` APK and publishes it as a GitHub pre-release. No commit.
5. **Test on the phone**, for real, with the preprod app installed next to production. This is
   the project's only end-to-end coverage — see § 6.
6. **Promote**: follow `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md`, then, in a dedicated release
   worktree on `main` (`git worktree add ../PersonalTrack-release main`; the main checkout stays
   on `develop` and never switches branch), merge `develop` with `--no-ff` and push `main`.
   **Do not tag by hand** — step 7 does it.
7. **Deploy production**: `bash scripts/deploy.sh prod`, from the release worktree. It refuses
   unless the checkout is on `main`, clean, equal to `origin/main`, contains `develop` and holds
   `keystore.properties` (gitignored: symlinked from the main checkout, checklist step 7); then it
   builds, **creates and pushes the annotated tag `vX.Y.Z`** read from `app/build.gradle.kts`, and
   publishes the GitHub Release marked latest.
8. **Verify** with `gh release view vX.Y.Z`, then remove the release worktree and the task worktree
   (`git worktree remove ../PersonalTrack-release`, `git worktree remove ../PersonalTrack-<task>`).

## 3. Scripts

### `scripts/bump.sh X.Y.Z [--dry-run]`

Version source of truth is `app/build.gradle.kts`. Run it on `develop`. It increments
`versionCode` by 1, sets `versionName` to `X.Y.Z`, moves every entry under `## [Unreleased]` in
`CHANGELOG.md` into a new `## [X.Y.Z] - YYYY-MM-DD` section (Keep a Changelog format), recreates
an empty `## [Unreleased]` above it, and commits both files as `chore: bump to X.Y.Z`. It does
not push, and **tagging is not its job** — `deploy.sh prod` creates the tag.

It refuses when: the current branch is `main`; the working tree is dirty (so the commit contains
only the two bump files — skipped under `--dry-run`); `X.Y.Z` is not strictly greater than the
current `versionName`; or the tag `vX.Y.Z` already exists. `--dry-run` prints the full plan
(versions before and after, the `CHANGELOG.md` diff, the commit message) and writes nothing.

### `scripts/deploy.sh <preprod|prod|rollback> [options]`

```
scripts/deploy.sh preprod  [--allow-branch] [--allow-unpushed] [--dry-run]
scripts/deploy.sh prod     [--allow-unpushed] [--dry-run]
scripts/deploy.sh rollback [--to vX.Y.Z] [--dry-run]
```

- `preprod` — requires branch `develop` (escape hatch `--allow-branch`), a clean tree, HEAD
  matching `origin/develop` (`--allow-unpushed` to skip; the tag is created by GitHub on the
  pushed commit) and the release `vX.Y.Z-preprod.<versionCode>` not existing yet. Builds
  `./gradlew assemblePreprod -PgitSha=<short HEAD sha>`, verifies the APK is signed
  (`apksigner verify`, else a `META-INF` probe), then `gh release create --prerelease --target
  <HEAD>` with the APK, its `.sha256`, and notes. Never commits, tags locally or pushes.
- `prod` — requires branch `main` (run from the release worktree, the main checkout never
  switches branch), `keystore.properties` at the checkout root (else the APK would be unsigned), a
  clean tree, HEAD matching `origin/main` (`--allow-unpushed` to skip), and `develop` being an
  ancestor of HEAD (`main` only ever receives merges). The tag `vX.Y.Z` must either not exist yet
  or already point at HEAD (else the version was not bumped: refused); the GitHub release
  `vX.Y.Z` must not exist; `CHANGELOG.md` must have a `## [X.Y.Z]` section. Builds
  `./gradlew assembleRelease -PgitSha=<short HEAD sha>`, verifies the signature, **creates and
  pushes the annotated tag**, then `gh release create --verify-tag --latest`. If the release
  creation fails after the push, fix the cause and re-run: the tag points at HEAD, so the run
  resumes. There is no `--allow-branch` here: production has no branch escape hatch.
- `rollback` — **production only**: marks the previous normal release (or `--to <tag>`) as
  latest and demotes the current latest to a pre-release (`gh release edit`), so the default
  download serves the older APK. Preprod has no rollback by design: the fix for a bad
  pre-release is the next preprod deploy. Rollback changes **the download only**: an APK already
  installed on a phone, and any Room migration it applied, are not affected (§ 5). By hand:
  `gh release edit vX.Y.Z --latest`.
- `--dry-run` prints the plan (checks, build command, tag, asset names) and exits before
  building, tagging, pushing or editing GitHub. It still runs read-only `gh` queries
  (`auth status`, `release view`, `release list`).

`bump.sh` makes exactly one commit and never pushes; `deploy.sh` never commits, and pushes only
the production tag.

### Which commit does a release hold

A release is tied to its tag, and the build carries the short sha through `-PgitSha=...`
(`BuildConfig.GIT_SHA`). Check with:

```bash
gh release view vX.Y.Z --json tagName,targetCommitish,isPrerelease,assets
git rev-parse --short main      # or develop for a pre-release
```

## 4. Host

The host is the owner's shared VPS, which also runs other projects; PersonalTrack only
uses it to build and sign (SDK in `/home/ubuntu/android-sdk`, keystore beside the checkout).
Nothing PersonalTrack serves runs there any more once § 8 is done. Never touch another project's
vhosts, containers or listeners.

**Host traps already met** (records in `AGENTS/errors/tooling/`): the `ubuntu` crontab runs
`/home/ubuntu/clean_disk.sh` every 30 minutes; it deletes `~/.gradle/caches` only when no
Gradle or Kotlin daemon is running (`pgrep GradleDaemon|GradleWrapperMain|KotlinCompileDaemon`)
and never touches `~/.gradle/wrapper/dists` (fixed 2026-09-02), so a build is no longer cut
mid-run, but the first build after an idle purge re-downloads its dependencies. And
`dl.google.com` answers 404 over IPv6, so SDK reinstalls must force IPv4 (`curl -4`,
`JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`). The SDK lives in `/home/ubuntu/android-sdk`,
found through `ANDROID_HOME` (exported in `~/.bashrc`) or a gitignored `local.properties`; a
worktree builds without the latter.

## 5. Rollback, and what it cannot undo

`bash scripts/deploy.sh rollback` (or `gh release edit vX.Y.Z --latest`) makes the previous
release the default download. It does **not** touch any phone. If a bad build was already
installed and applied a Room migration, the schema on the phone stays migrated: installing the
older APK will either fail or crash on a schema it does not know. The only recovery is a restore
from an in-app backup taken before the install, which is why
`AGENTS/PRE_MAIN_MERGE_CHECKLIST.md` requires one whenever the diff touches `app/schemas/` or
the Room code.

## 6. Installing preprod and production side by side

1. Open the Releases page on the phone, pick the newest **pre-release** (tag
   `vX.Y.Z-preprod.<n>`) and download `personaltrack-preprod-X.Y.Z.apk`.
2. Install it. It appears as a separate app, **PersonalTrack Preprod**, with an orange launcher
   icon background (`#C2410C`, set in the `preprod` source set) and its own empty database. The
   production app and its data are untouched.
3. Grant the same permissions as production (location "Allow all the time", notifications) and
   disable battery optimisation for it — otherwise a background-recording test proves nothing.
4. The Quick Settings tile: both apps publish one. The preprod tile is labelled "PersonalTrack
   Preprod"; add it while testing and remove it afterwards so the two are never confused.
5. To rehearse a migration, restore a copy of real data into the preprod app through the in-app
   restore, then exercise the migrated screens.
6. Uninstalling the preprod app deletes only its own data.

## 7. If preproduction is broken

- **The pre-release is missing or stale**: `gh release list` and
  `gh release view vX.Y.Z-preprod.<versionCode>`; its `targetCommitish` must be
  `git rev-parse develop`. A mismatch means the last deploy did not run or ran from another
  checkout. `deploy.sh preprod` refuses an existing tag: bump `versionCode`
  (`scripts/bump.sh`) or delete the stale pre-release and its tag with
  `gh release delete <tag> --cleanup-tag`, then re-run it.
- **`gh` fails**: `gh auth status`; the token needs write access to the repository.
- **The build fails**: never raise the Gradle memory settings in `gradle.properties` to get past
  it (absolute guardrail — this host is shared and the frugal values are deliberate). Free memory
  on the host instead, or build when it is quiet.
- **The preprod app misbehaves on the phone**: this is what preproduction is for. Fix on a
  worktree branched from `develop`, merge back, redeploy preprod. Production is untouched by
  definition — it only ever moves through `scripts/deploy.sh prod`.
- **Preproduction is unusable and production needs a fix now**: the checklist still applies. A
  hotfix branches from `main`, merges back into `main` **and** into `develop`, and ships through
  the same `scripts/deploy.sh prod`. Skipping the preprod pass is a deliberate decision, taken by
  the owner, not a shortcut an agent may choose.

## 8. Decommission runbook for the retired download pages (one-off, run by the owner, not by an agent)

Do it once the first GitHub Release is published and checked on a phone. Everything below is
scoped to PersonalTrack; confirm each path before running it on the shared host.

```bash
# 1. containers (stops personaltrack-web and personaltrack-preprod, removes the project network)
docker compose -p personaltrack down
docker ps -a --filter name=personaltrack      # expect nothing; else: docker rm -f <name>

# 2. nginx vhosts and basic-auth file
sudo rm /etc/nginx/sites-enabled/personaltrack.conf /etc/nginx/sites-enabled/preprod-personaltrack.conf
sudo rm /etc/nginx/sites-available/personaltrack.conf /etc/nginx/sites-available/preprod-personaltrack.conf
sudo rm /etc/nginx/htpasswd-personaltrack
sudo nginx -t && sudo systemctl reload nginx

# 3. certificates: take the two names containing "personaltrack" from `sudo certbot certificates`
sudo certbot certificates
sudo certbot delete --cert-name <personaltrack cert name>
sudo certbot delete --cert-name <preprod-personaltrack cert name>

# 4. served files (APKs, pages, .rollback copies)
sudo rm -rf /srv/personaltrack
```

The compose file lived in `deploy/`, removed from the repository with ADR 0008; on a Compose too old to
`down` a project by name alone, step 1's `docker ps` check shows what is left. The old basic
auth password stays in git history and must be considered public: it protected nothing but a page
that no longer exists.
