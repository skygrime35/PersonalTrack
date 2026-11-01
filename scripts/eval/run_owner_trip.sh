#!/usr/bin/env bash
# Owner-trip replay, one command: build and run OwnerTripReplayTest (a PersonalTrack GPX export through today's code:
# the stored trip as the app shows it, and the recorder replayed with a settings schedule), then the revised stop
# criterion and the images of scripts/eval/owner_trip.py. Private data: the GPX and every output stay under
# /home/ubuntu/data/owner-trips/ (never in the repository); only aggregates go into commits and reports.
#
# Usage: scripts/eval/run_owner_trip.sh <export.gpx> <out-dir> [schedule.txt]
#   schedule.txt  one line per settings change: "<ISO-8601 UTC or epoch ms> interval=<3|7|12> autopause=<on|off> ultra=<on|off>";
#                 without it the schedule is inferred from the stored cadence and stops (reported in schedule.txt).
# Environment (all optional):
#   OWNER_VENV     Python venv for the criterion and renderer   (/home/ubuntu/data/owner-trips/venv)
#   OWNER_TILES    OSM tile cache directory                     (/home/ubuntu/data/owner-trips/tile-cache)
#   OWNER_RENDER   all | offsets | none: images to render       (offsets)
#   GRADLE_LOCK    lock file to serialize Gradle runs with flock (none)
set -euo pipefail

gpx="$(realpath "${1:?usage: run_owner_trip.sh <export.gpx> <out-dir> [schedule.txt]}")"
out="$(realpath -m "${2:?usage: run_owner_trip.sh <export.gpx> <out-dir> [schedule.txt]}")"
schedule="${3:+$(realpath "$3")}"
repo="$(cd "$(dirname "$0")/../.." && pwd)"
venv="${OWNER_VENV:-/home/ubuntu/data/owner-trips/venv}"
case "$out/" in "$repo"/*) echo "refusing to write owner outputs inside the repository: $out" >&2; exit 1 ;; esac

umask 077
mkdir -p "$out"
gradle=("$repo/gradlew" --no-daemon -q -p "$repo" :app:testDebugUnitTest --tests com.personaltrack.eval.OwnerTripReplayTest
    "-Powner.gpx=$gpx" "-Powner.out=$out/replay" "-Powner.schedule=${schedule:-}")
started=$(date +%s)
if [[ -n "${GRADLE_LOCK:-}" ]]; then flock "$GRADLE_LOCK" "${gradle[@]}"; else "${gradle[@]}"; fi
echo "owner trip: replay done in $(( $(date +%s) - started )) s"
[[ -f "$out/replay/metrics.json" ]] || { echo "no metrics.json: the replay did not run" >&2; exit 1; }

if [[ ! -x "$venv/bin/python" ]]; then
    uv venv -q "$venv" && uv pip install -q --python "$venv/bin/python" matplotlib numpy pillow requests
fi
"$venv/bin/python" "$repo/scripts/eval/owner_trip.py" "$out" \
    --tile-cache "${OWNER_TILES:-/home/ubuntu/data/owner-trips/tile-cache}" --render "${OWNER_RENDER:-offsets}"
echo "owner trip: $out"
