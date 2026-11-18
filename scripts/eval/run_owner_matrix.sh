#!/usr/bin/env bash
# Owner-trip regression matrix, one command: build a worktree, replay every owner trip under every settings variant its
# fixes allow (OwnerTripMatrixTest, one JVM, cells in parallel), then judge each cell (revised stop criterion and ground
# truth) and tabulate (scripts/eval/owner_matrix.py). Private data: the exports, the ground truth and every output stay
# under /home/ubuntu/data/owner-trips/ (never in the repository); only aggregates go into commits and reports.
#
# Usage: scripts/eval/run_owner_matrix.sh <label> [gradle worktree]     replay + summary into $OWNER_MATRIX/<label>/
#        scripts/eval/run_owner_matrix.sh --compare <labelA> <labelB>   B against A, cell by cell (exit 1 on a regression)
#   gradle worktree  the checkout whose code is replayed (default: the one holding this script); the scripts and the
#                    judging always come from this script's checkout, so two labels are judged alike.
# Environment (all optional):
#   OWNER_TRIPS      directory of the GPX exports            (/home/ubuntu/data/owner-trips/preprod)
#   OWNER_SCHEDULES  reference schedules, <trip>.txt          (/home/ubuntu/data/owner-trips/schedules)
#   OWNER_TRUTH      ground truth, <trip>.json                (/home/ubuntu/data/owner-trips/ground-truth)
#   OWNER_MATRIX     root of the labels                       (/home/ubuntu/data/owner-trips/matrix)
#   OWNER_THREADS    cells replayed at once in the JVM        (2)
#   OWNER_JOBS       cells judged at once by Python           (2)
#   OWNER_CELLS      comma-separated <trip>/<variant> filters (all cells)
#   OWNER_PERIODS    comma-separated preprod field logs (trip archive .zip or bare .ndjson): every logged settings
#                    period is a trip of its own, replayed under its setting and every other one (FieldLogPeriods);
#                    OWNER_TRIPS=none then leaves the GPX exports out
#   OWNER_VENV       Python venv                              (/home/ubuntu/data/owner-trips/venv)
#   GRADLE_LOCK      lock file to serialize Gradle runs with flock (none)
set -euo pipefail

here="$(cd "$(dirname "$0")/../.." && pwd)"
root="${OWNER_MATRIX:-/home/ubuntu/data/owner-trips/matrix}"
venv="${OWNER_VENV:-/home/ubuntu/data/owner-trips/venv}"
usage="usage: run_owner_matrix.sh <label> [gradle worktree] | --compare <labelA> <labelB>"
umask 077
if [[ ! -x "$venv/bin/python" ]]; then
    uv venv -q "$venv" && uv pip install -q --python "$venv/bin/python" matplotlib numpy pillow requests
fi

if [[ "${1:-}" == "--compare" ]]; then
    exec "$venv/bin/python" "$here/scripts/eval/owner_matrix.py" compare "$root/${2:?$usage}" "$root/${3:?$usage}"
fi

label="${1:?$usage}"
[[ "$label" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "label: letters, digits, . _ - only" >&2; exit 1; }
repo="$(cd "${2:-$here}" && pwd)"
out="$root/$label"
case "$out/" in "$repo"/*|"$here"/*) echo "refusing to write owner outputs inside a repository: $out" >&2; exit 1 ;; esac
[[ -e "$out" ]] && { echo "label exists: $out (remove it or pick another label)" >&2; exit 1; }
mkdir -p "$out"

started=$(date +%s)
gradle=("$repo/gradlew" --no-daemon -q -p "$repo" :app:testDebugUnitTest --tests com.personaltrack.eval.OwnerTripMatrixTest
    "-Powner.matrix=$( [[ "${OWNER_TRIPS:-}" == none ]] || echo "${OWNER_TRIPS:-/home/ubuntu/data/owner-trips/preprod}")" "-Powner.out=$out"
    "-Powner.periods=${OWNER_PERIODS:-}"
    "-Powner.schedules=${OWNER_SCHEDULES:-/home/ubuntu/data/owner-trips/schedules}"
    "-Powner.threads=${OWNER_THREADS:-2}" "-Powner.cells=${OWNER_CELLS:-}")
if [[ -n "${GRADLE_LOCK:-}" ]]; then flock "$GRADLE_LOCK" "${gradle[@]}"; else "${gradle[@]}"; fi
replayed=$(date +%s)
[[ -f "$out/matrix.json" ]] || { echo "no matrix.json: the replay did not run" >&2; exit 1; }
{
    echo "label $label"
    echo "worktree $repo"
    echo "commit $(git -C "$repo" rev-parse --short HEAD)$(git -C "$repo" diff --quiet HEAD -- app || echo ' (uncommitted changes)')"
    echo "date $(date -u +%Y-%m-%dT%H:%M:%SZ)"
} > "$out/source.txt"

status=0
"$venv/bin/python" "$here/scripts/eval/owner_matrix.py" summarize "$out" \
    --truth "${OWNER_TRUTH:-/home/ubuntu/data/owner-trips/ground-truth}" --jobs "${OWNER_JOBS:-2}" || status=$?
done_at=$(date +%s)
echo "owner matrix $label: build + replay $(( replayed - started )) s, judging $(( done_at - replayed )) s, total $(( done_at - started )) s"
echo "owner matrix: $out/summary.md"
chmod -R go-rwx "$out"
exit "$status"
