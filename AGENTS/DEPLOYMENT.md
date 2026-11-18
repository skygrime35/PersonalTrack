# DEPLOYMENT — branches, environments, scripts, host

> Read before touching `scripts/deploy.sh`, `scripts/bump.sh`, `deploy/**`, the host nginx
> vhosts or the containers. Update in the same commit as any change to the pipeline.
> Decision record: `AGENTS/adr/0004-develop-main-preprod-flow.md`. Gate before promoting to
> production: `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md`.

## 1. The two environments

| | Preproduction | Production |
|---|---|---|
| Branch | `develop` | `main` |
| Page | `https://preprod-personaltrack.51-178-48-244.nip.io` | `https://personaltrack.51-178-48-244.nip.io` |
| Local port | `127.0.0.1:6403` | `127.0.0.1:6401` |
| Container | `personaltrack-preprod` | `personaltrack-web` |
| Served directory | `/srv/personaltrack/preprod/public/` | `/srv/personaltrack/prod/public/` |
| APK file | `personaltrack-preprod.apk` | `personaltrack.apk` |
| `applicationId` | `com.personaltrack.preprod` | `com.personaltrack` |
| App name on the phone | PersonalTrack Preprod | PersonalTrack |
| `versionName` | `X.Y.Z-preprod` | `X.Y.Z` |
| Gradle task | `./gradlew assemblePreprod` | `./gradlew assembleRelease` |
| Deploy command | `bash scripts/deploy.sh preprod` | `bash scripts/deploy.sh prod` |

Both pages sit behind the same nginx basic auth. Both APKs are signed with the same release
keystore, so an install can be upgraded in place; the differing `applicationId` is what lets the
two apps live side by side on the phone.

**Nothing deploys by itself.** No push, no merge and no CI job ships anything: a deploy is a
human running a script on the host. `.github/workflows/ci.yml` runs the guardrail scripts, lint, unit
tests and a debug build — on `push` to `main` and `develop` and on every pull request — and it
never deploys. The same guardrail scripts run locally through pre-commit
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
   pushed. Builds the `preprod` APK, copies it to `/srv/personaltrack/preprod/public/`,
   regenerates the page from `deploy/preprod/index.html` and writes `version.json`. No commit.
5. **Test on the phone**, for real, with the preprod app installed next to production. This is
   the project's only end-to-end coverage — see § 6.
6. **Promote**: follow `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md`, then, in a dedicated release
   worktree on `main` (`git worktree add ../PersonalTrack-release main`; the main checkout stays
   on `develop` and never switches branch), merge `develop` with `--no-ff` and push `main`.
   **Do not tag by hand** — step 7 does it.
7. **Deploy production**: `bash scripts/deploy.sh prod`, from the release worktree. It refuses
   unless the checkout is on `main`, clean, equal to `origin/main`, contains `develop` and holds
   `keystore.properties` (gitignored: symlinked from the main checkout, checklist step 7); then it
   builds, publishes, keeps the previous APK and `version.json` as `.rollback`, and **creates and
   pushes the annotated tag `vX.Y.Z`** read from `app/build.gradle.kts`.
8. **Verify**, then remove the release worktree and the task worktree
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
scripts/deploy.sh preprod  [--allow-branch] [--allow-unpushed] [--no-curl] [--dry-run]
scripts/deploy.sh prod     [--allow-unpushed] [--no-curl] [--dry-run]
scripts/deploy.sh rollback [--dry-run]
```

- `preprod` — requires branch `develop` (escape hatch `--allow-branch`), a clean tree, and HEAD
  matching `origin/develop` (`--allow-unpushed` to skip). Builds
  `./gradlew assemblePreprod -PgitSha=<short HEAD sha>`, verifies the APK is signed, then
  publishes `personaltrack-preprod.apk`, `index.html` (rendered from `deploy/preprod/index.html`),
  `qr.png` (`deploy/preprod/qr.png`) and `version.json` into `/srv/personaltrack/preprod/public/`.
  Never commits, tags or pushes.
- `prod` — requires branch `main` (run from the release worktree, the main checkout never
  switches branch), `keystore.properties` at the checkout root (else the APK would be unsigned), a
  clean tree, HEAD matching `origin/main` (`--allow-unpushed` to skip), and `develop` being an
  ancestor of HEAD (`main` only ever receives merges). The tag
  `vX.Y.Z` — `X.Y.Z` read from `app/build.gradle.kts` — must either not exist yet or already
  point at HEAD; a tag pointing anywhere else means the version was not bumped, and the deploy is
  refused. Builds `./gradlew assembleRelease -PgitSha=<short HEAD sha>`, copies the served
  `personaltrack.apk` and `version.json` aside as `*.rollback`, publishes the new files from
  `deploy/prod/index.html`, then **creates and pushes the annotated tag `vX.Y.Z`**. There is no
  `--allow-branch` here: production has no branch escape hatch.
- `rollback` — **production only**: restores `/srv/personaltrack/prod/public/personaltrack.apk`
  and `version.json` from the `*.rollback` copies left by the previous prod deploy. Preprod has
  no rollback by design — it is disposable and always rebuilt from the tip of `develop`, so the
  fix for a bad preprod build is the next preprod deploy. Rollback restores **the download page
  only**: an APK already installed on the phone, and any Room migration it applied, are not
  affected (§ 5).
- `--dry-run` prints the plan (checks, build command, target paths, tag) and exits before
  building, copying, tagging or pushing.
- `--no-curl` skips the post-publish probe. After publishing, the script probes
  `http://127.0.0.1:<port>/version.json` to confirm nginx serves the new files; a probe failure
  is a **warning, never fatal** — the files are already published and prod's tag already pushed.
- `PT_SRV_ROOT` overrides the `/srv/personaltrack` root, for testing without root:
  `PT_SRV_ROOT=/tmp/srv scripts/deploy.sh preprod --allow-branch --allow-unpushed --no-curl`.

`bump.sh` makes exactly one commit and never pushes; `deploy.sh` never commits, and pushes only
the production tag.

`qr.png` is per environment: `deploy/preprod/qr.png` and `deploy/prod/qr.png` (two distinct
images), each copied into its own environment's public directory.

### `version.json`

Written next to each page, served at `<page>/version.json`:

```json
{
  "env": "prod",
  "version": "0.17.4",
  "versionCode": 59,
  "sha": "9e4d2a8",
  "date": "2026-09-01T21:14:07Z"
}
```

`date` is an ISO-8601 UTC timestamp of the deploy. `sha` is the short SHA actually built — the same value the script injects into the APK through
`-PgitSha=...` (`BuildConfig.GIT_SHA`). It is the only reliable answer to "which commit is on the
page right now", used by the pre-merge checklist, by `/safe-merge` and by `/full-test`. Reading it
needs the basic-auth credentials:

```bash
curl -fsS -u '<user>:<pass>' https://preprod-personaltrack.51-178-48-244.nip.io/version.json
```

## 4. Host infrastructure

The host is the shared VPS `51.178.48.244`, which also runs other projects. Everything below is
scoped to PersonalTrack; nothing else on this host is ever touched.

- **Served files live outside the git checkout**, under `/srv/personaltrack/prod/public/` and
  `/srv/personaltrack/preprod/public/`. Each holds `index.html`, `qr.png`, `version.json`, the
  APK, and (production) the `.rollback` copy. A deploy is a file copy; a rollback is a file swap.
  Nothing in `deploy/` is served directly.
- **Page templates are versioned**: `deploy/prod/index.html` and `deploy/preprod/index.html`.
  Edit these, never the copies under `/srv` — the next deploy overwrites them.
- **Containers**: `deploy/docker-compose.yml`, compose project `personaltrack`, two `nginx:alpine`
  services bind-mounting the matching `public/` directory read-only, published on
  `127.0.0.1:6401` (prod) and `127.0.0.1:6403` (preprod).
- **Host nginx** terminates TLS and proxies each vhost to its loopback port:
  `/etc/nginx/sites-available/personaltrack.conf` → `127.0.0.1:6401` and
  `preprod-personaltrack.conf` → `127.0.0.1:6403` (both symlinked into `sites-enabled/`). Each
  redirects port 80 to 443 and puts `auth_basic` in front, pointing at the **same** file
  `/etc/nginx/htpasswd-personaltrack` — one set of credentials for both pages. Certificates are
  Let's Encrypt, issued and renewed by certbot on the host (the `# managed by Certbot` blocks:
  do not hand-edit them).
- **Shared-host rules**: never a global `docker system|volume|container prune`; always target the
  compose project (`docker compose -p personaltrack ...`). Never edit another project's vhost or
  containers.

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

`bash scripts/deploy.sh rollback` restores the previous production APK on the page. It does
**not** touch the phone. If a bad build was already installed and applied a Room migration, the
schema on the phone stays migrated: installing the older APK will either fail or crash on a
schema it does not know. The only recovery is a restore from an in-app backup taken before the
install — which is why `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md` requires one whenever the diff
touches `app/schemas/` or the Room code.

## 6. Installing preprod and production side by side

1. Open `https://preprod-personaltrack.51-178-48-244.nip.io` on the phone, authenticate, download
   `personaltrack-preprod.apk`.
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

- **The page does not answer**: `docker compose -p personaltrack ps` on the host, then
  `docker compose -p personaltrack logs preprod`. A 401 is not an outage — it is basic auth.
- **The page serves an old build**: compare `version.json`'s `sha` with
  `git rev-parse --short develop`. A mismatch means the last deploy did not run or ran from
  another checkout. Re-run `bash scripts/deploy.sh preprod`.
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
