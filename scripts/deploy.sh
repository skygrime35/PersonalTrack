#!/usr/bin/env bash
#
# scripts/deploy.sh preprod|prod|rollback [options]
#
# Builds PersonalTrack's signed APK and publishes it as a GitHub Release of the repository the
# `origin` remote points at (see AGENTS/adr/0008-distribute-through-github-releases.md):
#   preprod -> pre-release  tag vX.Y.Z-preprod.<versionCode> on develop's HEAD
#              asset personaltrack-preprod-X.Y.Z.apk (+ .sha256)
#   prod    -> normal release (marked latest)  tag vX.Y.Z on main's HEAD
#              asset personaltrack-X.Y.Z.apk (+ .sha256), title "PersonalTrack X.Y.Z",
#              notes = the CHANGELOG.md section of X.Y.Z
#
# Usage:
#   scripts/deploy.sh preprod  [--allow-branch] [--allow-unpushed] [--dry-run]
#   scripts/deploy.sh prod     [--allow-unpushed] [--dry-run]
#   scripts/deploy.sh rollback [--to vX.Y.Z] [--dry-run]
#
# preprod:
#   - requires branch 'develop', unless --allow-branch (explicit test escape hatch)
#   - requires a clean working tree
#   - requires HEAD to match origin/develop, unless --allow-unpushed (the release tag is created
#     by GitHub on the pushed commit, so an unpushed HEAD cannot be released)
#   - requires the release tag to not exist yet
#   - builds `./gradlew assemblePreprod -PgitSha=<short HEAD sha>`, verifies the signature
#   - `gh release create --prerelease`; notes = CHANGELOG [Unreleased] (else the current version
#     section) + the commit sha. Never commits or pushes anything to git.
#
# prod:
#   - requires branch 'main' (run it from a dedicated release worktree on main: the main
#     checkout stays on develop; see AGENTS/PRE_MAIN_MERGE_CHECKLIST.md step 7)
#   - requires keystore.properties at the root of the checkout it runs from (gitignored: a
#     fresh worktree has none, symlink it and release.keystore from the main checkout)
#   - requires a clean working tree
#   - requires HEAD to match origin/main, unless --allow-unpushed
#   - requires 'develop' (local branch, else origin/develop) to be an ancestor of HEAD
#   - requires tag vX.Y.Z (X.Y.Z read from app/build.gradle.kts) to not exist yet, or to
#     already point at HEAD; and the GitHub release vX.Y.Z to not exist yet
#   - builds `./gradlew assembleRelease -PgitSha=<short HEAD sha>`, verifies the signature
#   - creates and pushes an annotated tag vX.Y.Z (skipped if it already points at HEAD), then
#     `gh release create --latest --verify-tag`. If the release creation fails after the tag was
#     pushed, fix the cause and re-run: the tag already points at HEAD, so the run resumes there.
#
# rollback (production only):
#   - re-marks the previous normal release (or --to <tag>) as latest and demotes the current
#     latest to a pre-release, so the default download link serves the older APK. Preprod has no
#     rollback: the fix for a bad pre-release is the next preprod deploy. It changes the GitHub
#     page only: an APK already installed on a phone is not affected.
#
# --dry-run prints the plan (checks, build command, tag, asset names, notes) and exits before
# building, tagging, pushing or touching GitHub. It still runs read-only `gh` queries.
#
# Requires the GitHub CLI (`gh`), authenticated with write access to the repository.

set -euo pipefail

usage() {
  cat >&2 <<'USAGE'
Usage:
  scripts/deploy.sh preprod  [--allow-branch] [--allow-unpushed] [--dry-run]
  scripts/deploy.sh prod     [--allow-unpushed] [--dry-run]
  scripts/deploy.sh rollback [--to vX.Y.Z] [--dry-run]
USAGE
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
DRY_RUN=0
ROLLBACK_TO=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --allow-branch) ALLOW_BRANCH=1 ;;
    --allow-unpushed) ALLOW_UNPUSHED=1 ;;
    --dry-run) DRY_RUN=1 ;;
    --to)
      [ "$#" -ge 2 ] || usage
      ROLLBACK_TO="$2"
      shift
      ;;
    *)
      echo "error: unknown argument '$1'" >&2
      usage
      ;;
  esac
  shift
done

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
GRADLE_FILE="$REPO_ROOT/app/build.gradle.kts"
CHANGELOG_FILE="$REPO_ROOT/CHANGELOG.md"

[ -f "$GRADLE_FILE" ] || die "$GRADLE_FILE not found"
VERSION_NAME="$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' "$GRADLE_FILE" | head -n1)"
VERSION_CODE="$(sed -n 's/^[[:space:]]*versionCode = \([0-9][0-9]*\).*/\1/p' "$GRADLE_FILE" | head -n1)"
[ -n "$VERSION_NAME" ] && [ -n "$VERSION_CODE" ] || die "could not read versionName/versionCode from $GRADLE_FILE"
SHORT_SHA="$(git rev-parse --short HEAD)"
FULL_SHA="$(git rev-parse HEAD)"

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
    echo "  signature       : OK (META-INF probe only; apksigner not found under \$ANDROID_HOME/build-tools)"
  fi
}

require_gh() {
  command -v gh >/dev/null 2>&1 || die "the GitHub CLI 'gh' is required (https://cli.github.com)"
  gh auth status >/dev/null 2>&1 || die "'gh' is not authenticated: run 'gh auth login'"
}

release_exists() {
  gh release view "$1" >/dev/null 2>&1
}

require_clean_tree() {
  [ -z "$(git status --porcelain)" ] || die "working tree is not clean"
}

require_pushed() {
  local branch="$1"
  [ "$ALLOW_UNPUSHED" -eq 1 ] && return 0
  git fetch --quiet origin "$branch" 2>/dev/null || true
  local remote_head
  remote_head="$(git rev-parse "origin/$branch" 2>/dev/null || true)"
  [ -n "$remote_head" ] || die "origin/$branch not found (fetch failed?); pass --allow-unpushed to override"
  [ "$FULL_SHA" = "$remote_head" ] \
    || die "HEAD ($FULL_SHA) does not match origin/$branch ($remote_head): push first, or pass --allow-unpushed"
}

# Body of the "## [<heading>]" section of CHANGELOG.md, up to the next "## [" line.
changelog_section() {
  [ -f "$CHANGELOG_FILE" ] || return 0
  awk -v h="## [$1]" '
    index($0, h) == 1 { on = 1; next }
    on && /^## \[/ { exit }
    on { print }
  ' "$CHANGELOG_FILE" | sed -e :a -e '/^[[:space:]]*$/{$d;N;ba' -e '}' | sed '/./,$!d'
}

# Stage "<apk> as <asset name>" and its .sha256 in a temp dir; sets STAGE_DIR and APK_ASSET.
stage_assets() {
  local apk_src="$1" asset_name="$2"
  STAGE_DIR="$(mktemp -d)"
  trap 'rm -rf "$STAGE_DIR"' EXIT
  APK_ASSET="$STAGE_DIR/$asset_name"
  cp "$apk_src" "$APK_ASSET"
  (cd "$STAGE_DIR" && sha256sum "$asset_name" > "$asset_name.sha256")
  echo "  asset           : $asset_name ($(cut -c1-16 "$APK_ASSET.sha256")...)"
}

deploy_preprod() {
  local branch tag asset_name notes_file apk_src notes
  branch="$(git rev-parse --abbrev-ref HEAD)"
  if [ "$branch" != "develop" ] && [ "$ALLOW_BRANCH" -ne 1 ]; then
    die "must be on branch 'develop' (got '$branch'); pass --allow-branch to override for testing"
  fi
  require_clean_tree
  require_pushed develop
  require_gh

  tag="v${VERSION_NAME}-preprod.${VERSION_CODE}"
  asset_name="personaltrack-preprod-${VERSION_NAME}.apk"
  release_exists "$tag" && die "GitHub release $tag already exists (delete it, or bump versionCode)"

  notes="$(changelog_section Unreleased)"
  [ -n "$notes" ] || notes="$(changelog_section "$VERSION_NAME")"

  echo "Deploy plan (preprod):"
  echo "  branch          : $branch"
  echo "  version         : ${VERSION_NAME}-preprod (versionCode $VERSION_CODE)"
  echo "  sha             : $SHORT_SHA"
  echo "  build           : ./gradlew assemblePreprod -PgitSha=$SHORT_SHA"
  echo "  release         : $tag (pre-release, target $FULL_SHA)"
  echo "  asset           : $asset_name (+ .sha256)"
  if [ "$DRY_RUN" -eq 1 ]; then
    echo "[dry-run] stopping before build/release."
    exit 0
  fi

  ./gradlew assemblePreprod -PgitSha="$SHORT_SHA"
  apk_src="$REPO_ROOT/app/build/outputs/apk/preprod/app-preprod.apk"
  [ -f "$apk_src" ] || die "build did not produce $apk_src"
  verify_signed "$apk_src"
  stage_assets "$apk_src" "$asset_name"

  notes_file="$STAGE_DIR/notes.md"
  printf 'Preproduction build of develop at `%s`. Installs beside the production app.\n\n%s\n' \
    "$SHORT_SHA" "$notes" > "$notes_file"
  printf '\nSHA-256 of the APK: `%s`\n' "$(cut -d' ' -f1 "$APK_ASSET.sha256")" >> "$notes_file"
  gh release create "$tag" "$APK_ASSET" "$APK_ASSET.sha256" --target "$FULL_SHA" --prerelease \
    --title "PersonalTrack ${VERSION_NAME} preprod (${VERSION_CODE})" --notes-file "$notes_file"
  echo "Published pre-release $tag"
}

require_prod_gates() {
  local branch develop_ref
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
    || die "$develop_ref is not an ancestor of HEAD: main must only receive merges from develop"
}

deploy_prod() {
  local tag tag_sha apk_src asset_name notes notes_file
  require_prod_gates
  require_gh

  tag="v$VERSION_NAME"
  if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then
    tag_sha="$(git rev-parse "refs/tags/$tag^{commit}")"
    [ "$tag_sha" = "$FULL_SHA" ] \
      || die "tag $tag already exists and points elsewhere ($tag_sha != HEAD $FULL_SHA): bump the version first"
  fi
  release_exists "$tag" && die "GitHub release $tag already exists (use 'rollback' to re-mark an older one as latest)"
  notes="$(changelog_section "$VERSION_NAME")"
  [ -n "$notes" ] || die "CHANGELOG.md has no '## [$VERSION_NAME]' section (run scripts/bump.sh on develop)"
  asset_name="personaltrack-${VERSION_NAME}.apk"

  echo "Deploy plan (prod):"
  echo "  branch          : main"
  echo "  version         : $VERSION_NAME (versionCode $VERSION_CODE)"
  echo "  sha             : $SHORT_SHA"
  echo "  build           : ./gradlew assembleRelease -PgitSha=$SHORT_SHA"
  echo "  tag             : $tag"
  echo "  release         : PersonalTrack $VERSION_NAME (latest)"
  echo "  asset           : $asset_name (+ .sha256)"
  if [ "$DRY_RUN" -eq 1 ]; then
    echo "[dry-run] stopping before build/tag/release."
    exit 0
  fi

  ./gradlew assembleRelease -PgitSha="$SHORT_SHA"
  apk_src="$REPO_ROOT/app/build/outputs/apk/release/app-release.apk"
  [ -f "$apk_src" ] || die "build did not produce $apk_src"
  verify_signed "$apk_src"
  stage_assets "$apk_src" "$asset_name"

  if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then
    echo "  tag             : $tag already points at HEAD, not re-creating"
  else
    git tag -a "$tag" -m "Release $VERSION_NAME"
  fi
  git push origin "$tag"

  notes_file="$STAGE_DIR/notes.md"
  printf '%s\n\nSHA-256 of the APK: `%s`\n' "$notes" "$(cut -d' ' -f1 "$APK_ASSET.sha256")" > "$notes_file"
  gh release create "$tag" "$APK_ASSET" "$APK_ASSET.sha256" --verify-tag --latest \
    --title "PersonalTrack $VERSION_NAME" --notes-file "$notes_file"
  echo "Published release $tag (latest)"
}

deploy_rollback() {
  local current target
  require_gh
  current="$(gh release list --exclude-pre-releases --exclude-drafts --limit 10 \
    --json tagName,isLatest --jq '.[] | select(.isLatest) | .tagName')"
  [ -n "$current" ] || die "no latest release found"
  if [ -n "$ROLLBACK_TO" ]; then
    target="$ROLLBACK_TO"
  else
    target="$(gh release list --exclude-pre-releases --exclude-drafts --limit 10 \
      --json tagName,isLatest --jq '[.[] | select(.isLatest | not)][0].tagName // empty')"
  fi
  [ -n "$target" ] || die "no previous release to roll back to"
  [ "$target" != "$current" ] || die "$target is already the latest release"
  release_exists "$target" || die "GitHub release $target not found"

  echo "Rollback plan (prod):"
  echo "  mark latest     : $target"
  echo "  demote          : $current (becomes a pre-release, stays downloadable)"
  if [ "$DRY_RUN" -eq 1 ]; then
    echo "[dry-run] stopping before editing the releases."
    exit 0
  fi

  gh release edit "$target" --latest
  gh release edit "$current" --prerelease
  echo "Rolled back: $target is now the latest release."
}

case "$MODE" in
  preprod) deploy_preprod ;;
  prod) deploy_prod ;;
  rollback) deploy_rollback ;;
esac
