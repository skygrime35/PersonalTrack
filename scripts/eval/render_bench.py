#!/usr/bin/env python3
"""Render a GNSS bench run as maps: one PNG per case in <run>/images/.

Each image: the whole trace on an OpenStreetMap background (main panel) and six zoomed insets, the
three worst corners and the three worst zigzag windows of results.json. Truth is a thin black line,
the delivered fixes grey dots, the drawn (smoothed) trace a coloured line with its stored points.

OSM tiles are fetched at dev time only, with an identifying User-Agent, one request at a time, and
cached forever under --tile-cache (tile usage policy: low volume, cache aggressively). Synthetic
traces live on an abstract plane and get no background.

Needs matplotlib, numpy, pillow and requests (run_bench.sh uses a venv in /home/ubuntu/data/gnss-bench).

Usage: render_bench.py <run-dir> [--only SUBSTRING] [--tile-cache DIR] [--no-tiles] [--real-only]
"""

import argparse
import csv
import io
import json
import math
import sys
import time
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
import numpy as np  # noqa: E402
import requests  # noqa: E402
from PIL import Image  # noqa: E402

TILE_URL = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
USER_AGENT = "PersonalTrack-gnss-bench/1.0 (personal GPS-trace evaluation; low volume, cached)"
EARTH = 6378137.0
TILE_SIZE = 256
MAX_ZOOM = 18
DRAWN_COLOR = "#d6336c"
RAW_COLOR = "#8a8a8a"
INSET_REACH_M = 250.0
TRUTH_HOLE_MS = 2500  # same as the bench: the truth is not drawn across its holes


def mercator(lat, lon):
    lat = np.clip(np.asarray(lat, dtype=float), -85.0, 85.0)
    x = EARTH * np.radians(np.asarray(lon, dtype=float))
    y = EARTH * np.log(np.tan(np.pi / 4 + np.radians(lat) / 2))
    return x, y


class Tiles:
    def __init__(self, cache: Path, enabled: bool):
        self.cache = cache
        self.enabled = enabled
        self.session = requests.Session()
        self.session.headers["User-Agent"] = USER_AGENT
        self.fetched = 0

    def tile(self, z: int, x: int, y: int):
        path = self.cache / "osm" / str(z) / str(x) / f"{y}.png"
        if not path.exists():
            if not self.enabled:
                return None
            path.parent.mkdir(parents=True, exist_ok=True)
            response = self.session.get(TILE_URL.format(z=z, x=x, y=y), timeout=30)
            if response.status_code != 200:
                return None
            path.write_bytes(response.content)
            self.fetched += 1
            time.sleep(0.05)
        return Image.open(io.BytesIO(path.read_bytes())).convert("RGB")

    def background(self, ax, x0, x1, y0, y1, pixels: int) -> None:
        """Paints the tiles covering the mercator box on ax, at the zoom fitting `pixels` across."""
        extent = max(x1 - x0, y1 - y0, 1.0)
        z = int(max(3, min(MAX_ZOOM, math.floor(math.log2(2 * math.pi * EARTH * pixels / (TILE_SIZE * extent))))))
        n = 2**z
        span = 2 * math.pi * EARTH / n

        def index(x, y):
            return int((x + math.pi * EARTH) // span), int((math.pi * EARTH - y) // span)

        tx0, ty0 = index(x0, y1)
        tx1, ty1 = index(x1, y0)
        if (tx1 - tx0 + 1) * (ty1 - ty0 + 1) > 120:
            return
        mosaic = Image.new("RGB", ((tx1 - tx0 + 1) * TILE_SIZE, (ty1 - ty0 + 1) * TILE_SIZE), (240, 240, 240))
        for tx in range(tx0, tx1 + 1):
            for ty in range(ty0, ty1 + 1):
                image = self.tile(z, tx % n, ty)
                if image is not None:
                    mosaic.paste(image, ((tx - tx0) * TILE_SIZE, (ty - ty0) * TILE_SIZE))
        left = tx0 * span - math.pi * EARTH
        top = math.pi * EARTH - ty0 * span
        ax.imshow(np.asarray(mosaic), extent=(left, left + (tx1 - tx0 + 1) * span, top - (ty1 - ty0 + 1) * span, top),
                  interpolation="bilinear", zorder=0, alpha=0.75)


def read_csv(path: Path) -> dict[str, np.ndarray]:
    with path.open() as handle:
        rows = list(csv.DictReader(handle))
    columns = {}
    for key in rows[0].keys():
        values = [r[key] for r in rows]
        columns[key] = np.array([float(v) if v != "" else np.nan for v in values])
    return columns


def draw_layers(ax, truth, track, t0=None, t1=None, inset=False) -> None:
    def window(ts):
        if t0 is None:
            return np.ones(len(ts), dtype=bool)
        margin = 30_000
        return (ts >= t0 - margin) & (ts <= t1 + margin)

    tw = window(truth["ts_ms"])
    tx, ty = mercator(truth["lat"][tw], truth["lon"][tw])
    holes = np.where(np.diff(truth["ts_ms"][tw]) > TRUTH_HOLE_MS)[0] + 1
    tx, ty = np.insert(tx, holes, np.nan), np.insert(ty, holes, np.nan)
    ax.plot(tx, ty, color="black", linewidth=0.9 if inset else 0.6, zorder=3, label="truth")
    kw = window(track["ts_ms"])
    rx, ry = mercator(track["raw_lat"][kw], track["raw_lon"][kw])
    ax.scatter(rx, ry, s=9 if inset else 1.5, color=RAW_COLOR, zorder=2, linewidths=0, label="delivered fixes")
    # stored 1: a stored fix's drawn position; stored 2: a vertex the map's curves insert between two.
    line = kw & (track["stored"] >= 1)
    dx, dy = mercator(track["drawn_lat"][line], track["drawn_lon"][line])
    segments = track["segment"][line]
    for segment in np.unique(segments):
        mask = segments == segment
        ax.plot(dx[mask], dy[mask], color=DRAWN_COLOR, linewidth=1.8 if inset else 1.0, zorder=4,
                label="drawn" if segment == segments[0] else None)
    if inset:
        stored = kw & (track["stored"] == 1)
        sx, sy = mercator(track["drawn_lat"][stored], track["drawn_lon"][stored])
        ax.scatter(sx, sy, s=7, color=DRAWN_COLOR, zorder=5, linewidths=0)


def frame(ax, xs, ys, tiles, pixels, min_size, background: bool):
    x0, x1, y0, y1 = np.nanmin(xs), np.nanmax(xs), np.nanmin(ys), np.nanmax(ys)
    size = max(x1 - x0, y1 - y0, min_size) * 1.1
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    box = (cx - size / 2, cx + size / 2, cy - size / 2, cy + size / 2)
    if background:
        tiles.background(ax, *box, pixels)
    ax.set_xlim(box[0], box[1])
    ax.set_ylim(box[2], box[3])
    ax.set_aspect("equal")
    ax.set_xticks([])
    ax.set_yticks([])


def inset(ax, spot, kind, truth, track, tiles, background):
    t0, t1 = spot["ts0"], spot["ts1"]
    tw = (truth["ts_ms"] >= t0) & (truth["ts_ms"] <= t1)
    if not tw.any():
        ax.set_axis_off()
        return
    xs, ys = mercator(truth["lat"][tw], truth["lon"][tw])
    # Widen the frame to the drawn points of the same span (a far-off drawing is the point of the
    # inset), within INSET_REACH_M of the truth window so one wild fix does not shrink everything.
    kw = (track["ts_ms"] >= t0) & (track["ts_ms"] <= t1) & (track["stored"] >= 1)
    dx, dy = mercator(track["drawn_lat"][kw], track["drawn_lon"][kw])
    cx, cy = np.nanmean(xs), np.nanmean(ys)
    near = np.hypot(dx - cx, dy - cy) <= INSET_REACH_M
    xs, ys = np.concatenate([xs, dx[near]]), np.concatenate([ys, dy[near]])
    frame(ax, xs, ys, tiles, 420, 70.0, background)
    draw_layers(ax, truth, track, t0, t1, inset=True)
    frame(ax, xs, ys, tiles, 420, 70.0, False)
    label = f"corner {spot['turn_deg']:.0f} deg: {spot['value']:.1f} m" if kind == "corner" else f"zigzag {spot['value']:+.1f} %"
    ax.set_title(label, fontsize=9)


def render_case(run: Path, case: dict, tiles: Tiles, out: Path) -> None:
    track = read_csv(run / case["track_csv"])
    truth_path = Path(case["truth_csv"])
    truth = read_csv(truth_path if truth_path.is_absolute() else run / truth_path)
    background = case["set"] != "SYNTHETIC"
    figure = plt.figure(figsize=(16, 11), dpi=100)
    grid = figure.add_gridspec(3, 4)
    main = figure.add_subplot(grid[0:3, 0:2])
    xs, ys = mercator(truth["lat"], truth["lon"])
    frame(main, xs, ys, tiles, 900, 200.0, background)
    draw_layers(main, truth, track)
    frame(main, xs, ys, tiles, 900, 200.0, False)
    main.legend(loc="lower left", fontsize=8, markerscale=4)
    m = case["metrics"]
    main.set_title(
        f"{case['key']}  ({case['activity']}, {case['environment']}, {case['phone']}, {case['provider']})\n"
        f"cross-track p95 {fmt(m['cross_p95_m'])} m (raw {fmt(m['raw_cross_p95_m'])}), corners mean {fmt(m['corner_mean_m'])} m, "
        f"zigzag {fmt(m['zigzag_index_pct'])} %, distance {fmt(m['distance_err_pct'], '+.1f')} %, segments {m['segments']}",
        fontsize=10,
    )
    spots = [("corner", s) for s in case["worst_corners"]] + [("zigzag", s) for s in case["worst_zigzags"]]
    for index in range(6):
        ax = figure.add_subplot(grid[index // 2, 2 + index % 2])
        if index < len(spots):
            inset(ax, spots[index][1], spots[index][0], truth, track, tiles, background)
        else:
            ax.set_axis_off()
    if background:
        figure.text(0.99, 0.005, "Map data (c) OpenStreetMap contributors", ha="right", fontsize=8)
    figure.tight_layout()
    buffer = io.BytesIO()
    figure.savefig(buffer, format="png")
    plt.close(figure)
    # A 256-colour palette keeps the maps legible at about a third of the size (runs pile up).
    Image.open(buffer).convert("RGB").quantize(colors=256).save(out, optimize=True)


def fmt(value, spec: str = ".1f") -> str:
    return "-" if value is None else format(value, spec)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("run")
    parser.add_argument("--only", default=None)
    parser.add_argument("--tile-cache", default="/home/ubuntu/data/gnss-bench/tile-cache")
    parser.add_argument("--no-tiles", action="store_true", help="never fetch: use cached tiles only")
    parser.add_argument("--real-only", action="store_true")
    args = parser.parse_args()
    run = Path(args.run)
    results = json.loads((run / "results.json").read_text())
    tiles = Tiles(Path(args.tile_cache), enabled=not args.no_tiles)
    out_dir = run / "images"
    out_dir.mkdir(exist_ok=True)
    count = 0
    for case in results["cases"]:
        if args.only and args.only not in case["key"]:
            continue
        if args.real_only and case["set"] == "SYNTHETIC":
            continue
        render_case(run, case, tiles, out_dir / f"{case['key']}.png")
        count += 1
    print(f"rendered {count} images into {out_dir} ({tiles.fetched} tiles fetched)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
