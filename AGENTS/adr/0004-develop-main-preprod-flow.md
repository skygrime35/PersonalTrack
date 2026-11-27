# ADR 0004 — `develop`/`main` flow with a side-by-side `preprod` build type

Date: 2026-09-01 · Status: accepted; the download pages (retired), ports, containers, served directory and
`version.json` described below are superseded by ADR 0008 (GitHub Releases); the host is a placeholder. The branch flow stands.

## Context

Until 0.17.4 the repository had a single branch, `main`, which both developed and deployed: any
push shipped, and the download page always served whatever was last built. There was no place to
try a build before the owner's own phone got it, and no way to install a candidate next to the
working app — the `release` APK carries `applicationId com.personaltrack`, so installing a test
build overwrites the production one and, worse, exposes the **only copy of the user's data** (the
Room database lives on the phone, there is no server-side backup) to an untested Room migration.

The app is single-user and non-distributed, so the risk is not "users see a regression": it is
"the owner loses his own recording history because a migration was tried straight on the real
database".

## Decision

Two branches, two environments, two installable apps.

- **`main` = production.** Page `https://<host>` (local port 6401,
  container `personaltrack-web`), APK `personaltrack.apk`, `applicationId com.personaltrack`.
- **`develop` = preproduction.** Page `https://preprod.<host>` (local
  port 6403, container `personaltrack-preprod`), APK `personaltrack-preprod.apk`.
- **A dedicated `preprod` build type** with `applicationId com.personaltrack.preprod`, app name
  "PersonalTrack Preprod" and `versionName X.Y.Z-preprod`, signed with the same release key. It
  installs **beside** production: a preprod test never touches the production Room database.
- **Deployment stays a manual, explicit act**: `scripts/deploy.sh preprod` from a clean, pushed
  `develop`; `scripts/deploy.sh prod` from a clean `main` equal to `origin/main` and containing
  `develop`, which then creates and pushes the annotated tag `vX.Y.Z` itself. Version bumps go
  through `scripts/bump.sh X.Y.Z` (refused on `main`), which also promotes the
  `## [Unreleased]` section of `CHANGELOG.md`.
- **Served files live outside the git checkout**, under `/srv/personaltrack/{prod,preprod}/public/`,
  so a deploy is a file copy and a rollback is a file swap (`.rollback`), never a git operation.

## Consequences

- A change reaches production only after being installed and used on the real phone as the
  preprod app — including its Room migration, replayed on a copy of real data restored through
  the app's own backup/restore feature.
- Two apps coexist on the phone; their data are fully independent. The preprod app is disposable:
  wiping it costs nothing.
- Promotion is gated by `AGENTS/PRE_MAIN_MERGE_CHECKLIST.md` and merged `--no-ff`, so `main`'s
  history shows one merge commit per release.
- `version.json` published next to each page (`{"env","version","versionCode","sha","date"}`)
  makes "which commit is actually served" a `curl` away, for humans and for the `/safe-merge` and
  `/full-test` skills.
- Cost: two containers and two vhosts on a shared host, plus one more build per release
  (`assemblePreprod` then `assembleRelease`). Accepted.

## Alternatives considered

- **GitHub-hosted runner building and deploying on push.** Rejected: the deploy host is the same
  shared 11 GB machine that runs other live services, the Android SDK and keystore already live
  there, and the release keystore must not leave it. CI (`.github/workflows/ci.yml`) stays limited
  to lint and unit tests on `main` and `develop`.
- **A `post-merge` git hook auto-deploying `develop`.** Rejected: a deploy that fires as a side
  effect of a merge is exactly the failure mode this ADR removes. The point is that shipping is a
  decision, not a consequence.
- **Same `applicationId` for preprod, with a version suffix only.** Rejected: it makes the test
  build overwrite production and, on downgrade or migration failure, destroys the only copy of
  the user's data. The whole value of the preprod app is being installable *next to* production.
- **Keeping the single-branch flow and relying on tags.** Rejected: a tag documents what shipped,
  it does not prevent an untested commit from shipping.
