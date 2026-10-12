#!/usr/bin/env bash
#
# scripts/deploy.sh preprod|prod|rollback [options]
#
# Builds and publishes PersonalTrack's signed APK plus its static download page to one of the
# two nginx-served directories under $PT_SRV_ROOT (default /srv/personaltrack, entirely
# outside this git checkout — see deploy/docker-compose.yml and
# AGENTS/adr/0004-develop-main-preprod-flow.md):
#   preprod -> $PT_SRV_ROOT/preprod/public  (port 6403, container personaltrack-preprod)
#   prod    -> $PT_SRV_ROOT/prod/public     (port 6401, container personaltrack-web)
#
# Usage:
#   scripts/deploy.sh preprod  [--allow-branch] [--allow-unpushed] [--no-curl] [--dry-run]
#   scripts/deploy.sh prod     [--allow-unpushed] [--no-curl] [--dry-run]
#   scripts/deploy.sh rollback [--dry-run]
#
# preprod:
#   - requires branch 'develop', unless --allow-branch (explicit test escape hatch)
#   - requires a clean working tree
#   - requires HEAD to match origin/develop, unless --allow-unpushed
#   - builds `./gradlew assemblePreprod -PgitSha=<short HEAD sha>`
#   - verifies the APK is signed (apksigner verify if the SDK has it, else a META-INF probe)
#   - publishes personaltrack-preprod.apk + index.html (rendered from deploy/preprod/index.html)
#     + qr.png (deploy/preprod/qr.png, the preprod URL) + version.json to $PT_SRV_ROOT/preprod/public/
#   - never commits, tags, or pushes anything to git
#
# prod:
#   - requires branch 'main' (run it from a dedicated release worktree on main: the main
#     checkout stays on develop; see AGENTS/PRE_MAIN_MERGE_CHECKLIST.md step 7)
#   - requires keystore.properties at the root of the checkout it runs from (gitignored: a
#     fresh worktree has none, symlink it and release.keystore from the main checkout)
#   - requires a clean working tree
#   - requires HEAD to match origin/main, unless --allow-unpushed
#   - requires 'develop' (local branch, else origin/develop) to be an ancestor of HEAD — main
#     only receives merges from develop, never a direct commit
#   - requires tag vX.Y.Z (X.Y.Z read from app/build.gradle.kts) to not exist yet, or to
#     already point at HEAD (re-running a deploy for the same already-tagged version is fine;
#     a tag pointing anywhere else means the version wasn't bumped and is refused)
#   - builds `./gradlew assembleRelease -PgitSha=<short HEAD sha>`
#   - backs up the previous personaltrack.apk / version.json to *.rollback before overwriting
#   - publishes personaltrack.apk + index.html (rendered from deploy/prod/index.html) + qr.png
#     + version.json to $PT_SRV_ROOT/prod/public/
#   - creates and pushes an annotated tag vX.Y.Z (skipped if it already points at HEAD)
#
# rollback:
#   - restores $PT_SRV_ROOT/prod/public/{personaltrack.apk,version.json} from the *.rollback
#     backups written by the previous 'prod' deploy. Preprod carries no such backup: it is
#     disposable and always rebuilt from develop's tip, so there is nothing to roll back to —
#     the fix for a bad preprod build is simply the next preprod deploy.
#
# --dry-run prints the plan (branch/tree checks, build command, target paths, tag) and exits
# before building, copying, tagging or pushing anything.
#
# $PT_SRV_ROOT overrides the /srv/personaltrack root, for local testing without root and
# before that directory exists on the real host, e.g.:
#   PT_SRV_ROOT=/tmp/srv scripts/deploy.sh preprod --allow-branch --allow-unpushed --no-curl
#
# After publishing, the script probes http://127.0.0.1:<port>/version.json to confirm nginx
# is actually serving the new files. --no-curl skips the probe outright (e.g. no network, or
# the containers aren't up yet in this environment). A probe failure is reported as a warning
# but is never fatal in any mode: the files are already published by that point, and aborting
# would leave prod's git tag pushed (or preprod silently stale) with no way to "undo" a warning.
#
# shellcheck was not available in the environment this script was authored in; review with
# shellcheck before relying on it in CI if that matters to you.

set -euo pipefail

usage() {
  cat >&2 <<'EOF'
Usage:
  scripts/deploy.sh preprod  [--allow-branch] [--allow-unpushed] [--no-curl] [--dry-run]
  scripts/deploy.sh prod     [--allow-unpushed] [--no-curl] [--dry-run]
  scripts/deploy.sh rollback [--dry-run]
EOF
  exit 2
}

die() {
  echo "error: $*" >&2
  exit 1
}

[ "$#" -ge 1 ] || usage
MODE="$1"
shift
case "$MODE" in
  preprod | prod | rollback) ;;
  *) usage ;;
esac

ALLOW_BRANCH=0
ALLOW_UNPUSHED=0
NO_CURL=0
DRY_RUN=0
for arg in "$@"; do
  case "$arg" in
    --allow-branch) ALLOW_BRANCH=1 ;;
    --allow-unpushed) ALLOW_UNPUSHED=1 ;;
    --no-curl) NO_CURL=1 ;;
    --dry-run) DRY_RUN=1 ;;
    *)
      echo "error: unknown argument '$arg'" >&2
      usage
      ;;
  esac
done

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
GRADLE_FILE="$REPO_ROOT/app/build.gradle.kts"
PT_SRV_ROOT="${PT_SRV_ROOT:-/srv/personaltrack}"

[ -f "$GRADLE_FILE" ] || die "$GRADLE_FILE not found"
VERSION_NAME="$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' "$GRADLE_FILE" | head -n1)"
VERSION_CODE="$(sed -n 's/^[[:space:]]*versionCode = \([0-9][0-9]*\).*/\1/p' "$GRADLE_FILE" | head -n1)"
[ -n "$VERSION_NAME" ] && [ -n "$VERSION_CODE" ] || die "could not read versionName/versionCode from $GRADLE_FILE"
SHORT_SHA="$(git rev-parse --short HEAD)"

find_build_tool() {
  local name="$1" sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" dir
  [ -n "$sdk" ] || return 0
  dir="$(ls -d "$sdk"/build-tools/*/ 2>/dev/null | sort -V | tail -n1)"
  [ -n "$dir" ] || return 0
  [ -x "${dir}${name}" ] && echo "${dir}${name}"
  return 0
}

verify_signed() {
  local apk="$1" apksigner
  apksigner="$(find_build_tool apksigner)"
  if [ -n "$apksigner" ]; then
    "$apksigner" verify "$apk" >/dev/null || die "apksigner verify failed for $apk"
    echo "  signature       : OK (apksigner verify)"
  else
    unzip -l "$apk" | grep -q 'META-INF/.*\.\(RSA\|DSA\|EC\)$' \
      || die "no META-INF signature block found in $apk (apksigner unavailable for a full check)"
    echo "  signature       : OK (META-INF probe only — apksigner not found under \$ANDROID_HOME/build-tools)"
  fi
}

render_template() {
  local src="$1" dst="$2" version="$3" sha="$4" date
  date="$(date +%Y-%m-%d)"
  [ -f "$src" ] || die "template $src not found"
  sed -e "s/{{VERSION}}/${version}/g" -e "s/{{SHA}}/${sha}/g" -e "s/{{DATE}}/${date}/g" "$src" > "$dst"
}

write_version_json() {
  local path="$1" env="$2" version="$3" versioncode="$4" sha="$5" date
  date="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  cat > "$path" <<JSON
{
  "env": "$env",
  "version": "$version",
  "versionCode": $versioncode,
  "sha": "$sha",
  "date": "$date"
}
JSON
}

probe() {
  local port="$1"
  [ "$NO_CURL" -eq 1 ] && return 0
  if curl -fsS "http://127.0.0.1:${port}/version.json" >/dev/null; then
    echo "  probe           : OK (http://127.0.0.1:${port}/version.json)"
  else
    echo "warning: probe of http://127.0.0.1:${port}/version.json failed — files are published;" >&2
    echo "         this only means nginx isn't answering yet (container down / not started)." >&2
  fi
}

require_clean_tree() {
  [ -z "$(git status --porcelain)" ] || die "working tree is not clean"
}

require_pushed() {
  local branch="$1"
  [ "$ALLOW_UNPUSHED" -eq 1 ] && return 0
  git fetch --quiet origin "$branch" 2>/dev/null || true
  local local_head remote_head
  local_head="$(git rev-parse HEAD)"
  remote_head="$(git rev-parse "origin/$branch" 2>/dev/null || true)"
  [ -n "$remote_head" ] || die "origin/$branch not found (fetch failed?); pass --allow-unpushed to override"
  [ "$local_head" = "$remote_head" ] \
    || die "HEAD ($local_head) does not match origin/$branch ($remote_head) — push first, or pass --allow-unpushed"
}

require_srv_root() {
  [ -d "$PT_SRV_ROOT" ] || die "$PT_SRV_ROOT does not exist. Create it (and its prod/public,
       preprod/public subdirectories) before deploying — this script deliberately does not
       provision the root itself. See AGENTS/adr/0004-develop-main-preprod-flow.md."
}

deploy_preprod() {
  local branch target_dir apk_src display_version
  branch="$(git rev-parse --abbrev-ref HEAD)"
  if [ "$branch" != "develop" ] && [ "$ALLOW_BRANCH" -ne 1 ]; then
    die "must be on branch 'develop' (got '$branch'); pass --allow-branch to override for testing"
  fi
  require_clean_tree
  require_pushed develop

  display_version="${VERSION_NAME}-preprod"
  target_dir="$PT_SRV_ROOT/preprod/public"

  echo "Deploy plan (preprod):"
  echo "  branch          : $branch"
  echo "  version         : $display_version (versionCode $VERSION_CODE)"
  echo "  sha             : $SHORT_SHA"
  echo "  build           : ./gradlew assemblePreprod -PgitSha=$SHORT_SHA"
  echo "  target          : $target_dir"
  if [ "$DRY_RUN" -eq 1 ]; then
    echo "[dry-run] stopping before build/publish."
    exit 0
  fi

  require_srv_root
  mkdir -p "$target_dir"

  ./gradlew assemblePreprod -PgitSha="$SHORT_SHA"
  apk_src="$REPO_ROOT/app/build/outputs/apk/preprod/app-preprod.apk"
  [ -f "$apk_src" ] || die "build did not produce $apk_src"
  verify_signed "$apk_src"

  cp "$apk_src" "$target_dir/personaltrack-preprod.apk"
  render_template "$REPO_ROOT/deploy/preprod/index.html" "$target_dir/index.html" "$display_version" "$SHORT_SHA"
  cp "$REPO_ROOT/deploy/preprod/qr.png" "$target_dir/qr.png"
  write_version_json "$target_dir/version.json" preprod "$display_version" "$VERSION_CODE" "$SHORT_SHA"

  probe 6403
  echo "Deployed preprod $display_version to $target_dir"
}

deploy_prod() {
  local branch target_dir apk_src tag develop_ref tag_sha head_sha
  branch="$(git rev-parse --abbrev-ref HEAD)"
  [ "$branch" = "main" ] || die "must be on branch 'main' (got '$branch')"
  [ -f "$REPO_ROOT/keystore.properties" ] \
    || die "$REPO_ROOT/keystore.properties not found: the release APK would be unsigned. In a worktree,
       symlink keystore.properties and release.keystore from the main checkout first."
  require_clean_tree
  require_pushed main

  if git show-ref --verify --quiet refs/heads/develop; then
    develop_ref=develop
  elif git show-ref --verify --quiet refs/remotes/origin/develop; then
    develop_ref=origin/develop
  else
    die "no local 'develop' branch or 'origin/develop' remote-tracking ref found"
  fi
  git merge-base --is-ancestor "$develop_ref" HEAD \
    || die "$develop_ref is not an ancestor of HEAD — main must only receive merges from develop"

  tag="v$VERSION_NAME"
  if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then
    tag_sha="$(git rev-parse "refs/tags/$tag^{commit}")"
    head_sha="$(git rev-parse HEAD)"
    [ "$tag_sha" = "$head_sha" ] \
      || die "tag $tag already exists and points elsewhere ($tag_sha != HEAD $head_sha) — bump the version first"
  fi

  target_dir="$PT_SRV_ROOT/prod/public"

  echo "Deploy plan (prod):"
  echo "  branch          : $branch"
  echo "  version         : $VERSION_NAME (versionCode $VERSION_CODE)"
  echo "  sha             : $SHORT_SHA"
  echo "  build           : ./gradlew assembleRelease -PgitSha=$SHORT_SHA"
  echo "  target          : $target_dir"
  echo "  tag             : $tag"
  if [ "$DRY_RUN" -eq 1 ]; then
    echo "[dry-run] stopping before build/publish/tag."
    exit 0
  fi

  require_srv_root
  mkdir -p "$target_dir"

  ./gradlew assembleRelease -PgitSha="$SHORT_SHA"
  apk_src="$REPO_ROOT/app/build/outputs/apk/release/app-release.apk"
  [ -f "$apk_src" ] || die "build did not produce $apk_src"
  verify_signed "$apk_src"

  [ -f "$target_dir/personaltrack.apk" ] && cp "$target_dir/personaltrack.apk" "$target_dir/personaltrack.apk.rollback"
  [ -f "$target_dir/version.json" ] && cp "$target_dir/version.json" "$target_dir/version.json.rollback"

  cp "$apk_src" "$target_dir/personaltrack.apk"
  render_template "$REPO_ROOT/deploy/prod/index.html" "$target_dir/index.html" "$VERSION_NAME" "$SHORT_SHA"
  cp "$REPO_ROOT/deploy/prod/qr.png" "$target_dir/qr.png"
  write_version_json "$target_dir/version.json" prod "$VERSION_NAME" "$VERSION_CODE" "$SHORT_SHA"

  if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then
    echo "  tag             : $tag already points at HEAD, not re-creating"
  else
    git tag -a "$tag" -m "Release $VERSION_NAME"
    git push origin "$tag"
  fi

  probe 6401
  echo "Deployed prod $VERSION_NAME to $target_dir"
}

deploy_rollback() {
  local target_dir="$PT_SRV_ROOT/prod/public"
  [ -f "$target_dir/personaltrack.apk.rollback" ] || die "no rollback backup at $target_dir/personaltrack.apk.rollback"

  echo "Rollback plan (prod):"
  echo "  restore         : $target_dir/personaltrack.apk.rollback -> personaltrack.apk"
  [ -f "$target_dir/version.json.rollback" ] && echo "  restore         : $target_dir/version.json.rollback -> version.json"
  if [ "$DRY_RUN" -eq 1 ]; then
    echo "[dry-run] stopping before restore."
    exit 0
  fi

  mv -f "$target_dir/personaltrack.apk.rollback" "$target_dir/personaltrack.apk"
  [ -f "$target_dir/version.json.rollback" ] && mv -f "$target_dir/version.json.rollback" "$target_dir/version.json"

  probe 6401
  echo "Rolled back prod to the previous APK."
}

case "$MODE" in
  preprod) deploy_preprod ;;
  prod) deploy_prod ;;
  rollback) deploy_rollback ;;
esac
