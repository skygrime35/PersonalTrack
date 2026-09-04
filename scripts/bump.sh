#!/usr/bin/env bash
#
# scripts/bump.sh X.Y.Z [--dry-run]
#
# Promotes develop to a new version: bumps versionCode (+1) and versionName in
# app/build.gradle.kts, promotes CHANGELOG.md's "## [Unreleased]" section into a dated
# "## [X.Y.Z] - YYYY-MM-DD" release section (Keep a Changelog: https://keepachangelog.com/),
# recreates an empty "## [Unreleased]" above it, and commits both files as
# "chore: bump to X.Y.Z". Run on develop, before `scripts/deploy.sh preprod` or the
# `main`-side `scripts/deploy.sh prod` (see AGENTS/adr/0004-develop-main-preprod-flow.md for
# the full flow this script is one step of).
#
# Refuses to run when:
#   - the current branch is main (bumps happen on develop; main only receives merges)
#   - the working tree is dirty (git status --porcelain is non-empty) — real run only, see below
#   - X.Y.Z is not strictly greater than the versionName already in app/build.gradle.kts
#   - tag vX.Y.Z already exists
#
# --dry-run prints the full plan (versionCode/versionName before/after, the CHANGELOG.md
# diff, the commit message) and exits 0 without writing or committing anything. The dirty-tree
# check is skipped in --dry-run: it exists to guarantee the real commit contains only the two
# bump files, which is moot when nothing is committed — so a dry run can be previewed against
# a work-in-progress tree (e.g. while other changes are still staged for a different commit).
#
# If CHANGELOG.md does not exist, one is created (empty [Unreleased] + a best-effort
# [<current versionName>] section derived from recent commit subjects) before the promotion
# above runs against it. This is a bootstrap fallback for a repo where CHANGELOG.md was
# deleted; the repo ships with a real CHANGELOG.md already, so this path is not the common
# case and its derived summary is best-effort only — review it.

set -euo pipefail

usage() {
  echo "Usage: $0 X.Y.Z [--dry-run]" >&2
  exit 2
}

[ "$#" -ge 1 ] || usage

NEW_VERSION="$1"
shift || true
DRY_RUN=0
for arg in "$@"; do
  case "$arg" in
    --dry-run) DRY_RUN=1 ;;
    *)
      echo "error: unknown argument '$arg'" >&2
      usage
      ;;
  esac
done

if ! [[ "$NEW_VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "error: version must be X.Y.Z (numeric), got '$NEW_VERSION'" >&2
  exit 1
fi

REPO_ROOT="$(git rev-parse --show-toplevel)"
GRADLE_FILE="$REPO_ROOT/app/build.gradle.kts"
CHANGELOG_FILE="$REPO_ROOT/CHANGELOG.md"
cd "$REPO_ROOT"

BRANCH="$(git rev-parse --abbrev-ref HEAD)"
if [ "$BRANCH" = "main" ]; then
  echo "error: refusing to bump on branch 'main' — bump on develop, main only receives merges" >&2
  exit 1
fi

if [ ! -f "$GRADLE_FILE" ]; then
  echo "error: $GRADLE_FILE not found" >&2
  exit 1
fi

CURRENT_VERSION_CODE="$(sed -n 's/^[[:space:]]*versionCode = \([0-9][0-9]*\).*/\1/p' "$GRADLE_FILE" | head -n1)"
CURRENT_VERSION_NAME="$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' "$GRADLE_FILE" | head -n1)"

if [ -z "$CURRENT_VERSION_CODE" ] || [ -z "$CURRENT_VERSION_NAME" ]; then
  echo "error: could not read current versionCode/versionName from $GRADLE_FILE" >&2
  exit 1
fi

HIGHER="$(printf '%s\n%s\n' "$CURRENT_VERSION_NAME" "$NEW_VERSION" | sort -V | tail -n1)"
if [ "$NEW_VERSION" = "$CURRENT_VERSION_NAME" ] || [ "$HIGHER" != "$NEW_VERSION" ]; then
  echo "error: $NEW_VERSION is not greater than current versionName $CURRENT_VERSION_NAME" >&2
  exit 1
fi

TAG="v$NEW_VERSION"
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  echo "error: tag $TAG already exists" >&2
  exit 1
fi

NEW_VERSION_CODE=$((CURRENT_VERSION_CODE + 1))
TODAY="$(date +%Y-%m-%d)"

echo "Bump plan:"
echo "  branch                : $BRANCH"
echo "  versionCode            : $CURRENT_VERSION_CODE -> $NEW_VERSION_CODE"
echo "  versionName             : $CURRENT_VERSION_NAME -> $NEW_VERSION"
echo "  CHANGELOG.md            : promote [Unreleased] -> [$NEW_VERSION] - $TODAY"
echo "  commit                  : chore: bump to $NEW_VERSION"

if [ ! -f "$CHANGELOG_FILE" ]; then
  echo "  CHANGELOG.md missing    : would bootstrap one (best-effort summary from git log)"
fi

if [ "$DRY_RUN" -eq 1 ]; then
  echo "[dry-run] no files written, nothing committed."
  exit 0
fi

if [ -n "$(git status --porcelain)" ]; then
  echo "error: working tree is not clean — commit or stash before bumping (the real run commits" >&2
  echo "       exactly app/build.gradle.kts + CHANGELOG.md, so nothing else may be pending)" >&2
  exit 1
fi

# --- CHANGELOG.md: bootstrap if missing --------------------------------------------------
if [ ! -f "$CHANGELOG_FILE" ]; then
  PREV_TAG="$(git tag -l 'v*' --sort=-v:refname | head -n1 || true)"
  if [ -n "$PREV_TAG" ]; then
    SUMMARY="$(git log --no-merges --pretty='- %s' "$PREV_TAG"..HEAD | grep -v '^- chore: \(bump\|deploy\)' || true)"
  else
    SUMMARY="$(git log --no-merges -n 10 --pretty='- %s' | grep -v '^- chore: \(bump\|deploy\)' || true)"
  fi
  [ -n "$SUMMARY" ] || SUMMARY="- See git log for changes up to this version."
  {
    echo "# Changelog"
    echo
    echo "All notable changes to this project are documented in this file."
    echo
    echo "The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)."
    echo "Versions track this app's own \`versionCode\`/\`versionName\` (see \`app/build.gradle.kts\`),"
    echo "bumped together by \`scripts/bump.sh\`."
    echo
    echo "## [Unreleased]"
    echo
    echo "## [$CURRENT_VERSION_NAME] - $TODAY"
    echo "$SUMMARY"
  } > "$CHANGELOG_FILE"
fi

if ! grep -q '^## \[Unreleased\]' "$CHANGELOG_FILE"; then
  echo "error: $CHANGELOG_FILE has no '## [Unreleased]' section to promote" >&2
  exit 1
fi

TMP_CHANGELOG="$(mktemp)"
trap 'rm -f "$TMP_CHANGELOG"' EXIT

awk -v newver="$NEW_VERSION" -v newdate="$TODAY" '
  BEGIN { done = 0 }
  !done && /^## \[Unreleased\]/ {
    print $0
    print ""
    print "## [" newver "] - " newdate
    done = 1
    next
  }
  { print }
' "$CHANGELOG_FILE" > "$TMP_CHANGELOG"
mv "$TMP_CHANGELOG" "$CHANGELOG_FILE"
trap - EXIT

# --- app/build.gradle.kts: bump versionCode / versionName --------------------------------
sed -i \
  -e "s/versionCode = ${CURRENT_VERSION_CODE}\$/versionCode = ${NEW_VERSION_CODE}/" \
  -e "s/versionName = \"${CURRENT_VERSION_NAME}\"/versionName = \"${NEW_VERSION}\"/" \
  "$GRADLE_FILE"

git add "$GRADLE_FILE" "$CHANGELOG_FILE"
git commit -m "chore: bump to $NEW_VERSION"

echo "Bumped to $NEW_VERSION (versionCode $NEW_VERSION_CODE), committed."
