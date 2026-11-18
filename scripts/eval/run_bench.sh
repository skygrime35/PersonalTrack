#!/usr/bin/env bash
# GNSS evaluation bench, one command: build and run BenchRunnerTest (the production recording
# pipeline replayed on the real traces of the manifest and the synthetic scenarios), then render the
# maps. Prints the run directory and the aggregate table.
#
# Usage: scripts/eval/run_bench.sh <label>
# Environment (all optional):
#   GNSS_DATA        datasets root holding manifest.json   (/home/ubuntu/data/gnss-datasets)
#   GNSS_RUNS        where run directories are created     (/home/ubuntu/data/gnss-bench/runs)
#   GNSS_VENV        Python venv for the renderer          (/home/ubuntu/data/gnss-bench/venv)
#   BENCH_SETS       TUNING,HOLDOUT,SYNTHETIC subset       (all three)
#   BENCH_INTERVALS  request intervals in seconds          (1,3,7)
#   BENCH_ONLY       substring filter on trace ids         (none)
#   BENCH_RENDER     all | real | none                     (real)
#   BENCH_BASELINE   comma list of baseline run directories: print the composite score (score_bench.py)
#   GRADLE_LOCK      lock file to serialize Gradle runs with flock (none)
set -euo pipefail

label="${1:?usage: run_bench.sh <label>}"
repo="$(cd "$(dirname "$0")/../.." && pwd)"
data="${GNSS_DATA:-/home/ubuntu/data/gnss-datasets}"
runs="${GNSS_RUNS:-/home/ubuntu/data/gnss-bench/runs}"
venv="${GNSS_VENV:-/home/ubuntu/data/gnss-bench/venv}"
render="${BENCH_RENDER:-real}"

if [[ ! -f "$data/manifest.json" ]]; then
    echo "no $data/manifest.json: run scripts/eval/fetch_datasets.py then scripts/eval/convert_datasets.py" >&2
    exit 1
fi
commit="$(git -C "$repo" rev-parse --short HEAD)"
git -C "$repo" diff --quiet HEAD -- app/src || commit="$commit-dirty"
run="$runs/$(date -u +%Y%m%dT%H%M%SZ)-$label"
mkdir -p "$run"

gradle=("$repo/gradlew" --no-daemon -q -p "$repo" :app:testDebugUnitTest --tests com.personaltrack.eval.BenchRunnerTest
    "-Pbench.runDir=$run" "-Pbench.manifest=$data/manifest.json" "-Pbench.label=$label" "-Pbench.commit=$commit"
    "-Pbench.sets=${BENCH_SETS:-TUNING,HOLDOUT,SYNTHETIC}" "-Pbench.intervals=${BENCH_INTERVALS:-1,3,7}"
    "-Pbench.only=${BENCH_ONLY:-}")
started=$(date +%s)
if [[ -n "${GRADLE_LOCK:-}" ]]; then flock "$GRADLE_LOCK" "${gradle[@]}"; else "${gradle[@]}"; fi
echo "bench: replay done in $(( $(date +%s) - started )) s"

if [[ "$render" != "none" ]]; then
    if [[ ! -x "$venv/bin/python" ]]; then
        uv venv -q "$venv" && uv pip install -q --python "$venv/bin/python" matplotlib numpy pillow requests
    fi
    flags=()
    [[ "$render" == "real" ]] && flags+=(--real-only)
    "$venv/bin/python" "$repo/scripts/eval/render_bench.py" "$run" "${flags[@]}"
fi

sed -n '/^## Aggregates/,/^## Worst/p' "$run/summary.md" | grep -E '^\| (set|[A-Z]+ \| all \| all)' || true
sed -n '/^## Worst/,/^## Cases/p' "$run/summary.md" | grep '^- ' || true
if [[ -n "${BENCH_BASELINE:-}" ]]; then
    IFS=',' read -r -a baselines <<< "$BENCH_BASELINE"
    python3 "$repo/scripts/eval/score_bench.py" "$run" "${baselines[@]}" | tee "$run/score.md"
fi
echo "bench: $run"
