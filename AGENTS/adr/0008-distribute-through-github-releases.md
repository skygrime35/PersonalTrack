# ADR 0008 — Distribute through GitHub Releases

Date: 2026-11-27 · Status: accepted · Supersedes the download-page part of ADR 0004

## Context

ADR 0004 served the APKs from two nginx-backed pages on a shared host (`*.nip.io`, basic auth,
`/srv/personaltrack`, `version.json`). That suited a private single-user app. The repository is
now public and the app is meant to be installable by anyone: a page behind shared basic-auth
credentials, tied to one VPS and one IP-derived hostname, does not fit, and it forced a plaintext
credential into the README.

## Decision

- **Production** = a normal GitHub Release tagged `vX.Y.Z`, titled "PersonalTrack X.Y.Z", marked
  latest, with the signed APK `personaltrack-X.Y.Z.apk` and its `.sha256`; notes are the
  `CHANGELOG.md` section of `X.Y.Z`.
- **Preproduction** = a GitHub pre-release tagged `vX.Y.Z-preprod.<versionCode>` on `develop`'s
  HEAD, with `personaltrack-preprod-X.Y.Z.apk` and its `.sha256`.
- `scripts/deploy.sh` still builds locally on the host (the keystore never leaves it) and
  publishes with `gh release create`. Every safety check of ADR 0004 is kept (branch, clean tree,
  equal to origin, `develop` ancestor, keystore present, signature verified). Nothing deploys on
  push.
- **Rollback** = `scripts/deploy.sh rollback`: re-mark the previous normal release as latest
  (`gh release edit --latest`) and demote the bad one to a pre-release. It changes what the
  download link serves, never what is already installed.
- **Map attribution is shown on the maps** (MapLibre attribution button), because the app is
  now distributed; Settings > About keeps the full list.
- The nip.io pages, the nginx vhosts, the `htpasswd` file, the containers `personaltrack-web` and
  `personaltrack-preprod` and `/srv/personaltrack` are decommissioned by hand following the
  runbook in `AGENTS/DEPLOYMENT.md` § 8. `deploy/` (compose file, page templates, QR codes) is
  removed with this change: nothing else used it.
- The `develop`/`main` flow, the side-by-side `preprod` build type and the promotion checklist of
  ADR 0004 are unchanged.

## Consequences

- No host to keep up, no credentials, no TLS renewal: the download URL is the GitHub Releases
  page, and "which commit is this" is the release's tag and notes.
- A published release is public and its tag is permanent: a release is created only from a gate
  that already passed, and a mistaken one is corrected by rollback or a new version, not by
  rewriting history.
- The release keystore still signs both variants on the host only; `gh` on the host needs write
  access to the repository.
- The post-deploy check moves from `curl version.json` to `gh release view <tag>`.

## Alternatives considered

- **GitHub Actions building and releasing on a tag.** Rejected for now: the release keystore
  must not leave the host (same reason as ADR 0004); signing in CI would need it as a secret.
- **Keep the pages and add Releases.** Rejected: two distribution channels to keep in step, and
  a VPS page that nobody else needs.
- **F-Droid or Play Store.** Out of scope; Releases keep the APK directly installable.
