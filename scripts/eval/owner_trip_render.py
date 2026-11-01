#!/usr/bin/env python3
"""Images of an owner-trip replay (scripts/eval/owner_trip.py): a time window of one path on an OpenStreetMap background.

Each image: the stored fixes (dots, filled when the Doppler reads >= 0.5 m/s), the raw straight line between them (blue),
the drawn line as the app shows it (magenta, curves included: <path>_line.csv), highlighted fixes ringed red and segment
starts crossed. No coordinate is printed: no axis ticks, a scale bar, times in UTC.

Tiles are fetched by z/x/y only, one request at a time, with an identifying User-Agent, and cached forever under the
cache directory given (OSM tile usage policy: low volume, cache aggressively).

Usage (standalone): owner_trip_render.py <out-dir> <path> <t0 ISO|ms> <t1 ISO|ms> <name> [--tile-cache DIR]
"""

import argparse
import sys
from datetime import datetime, timezone
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
import numpy as np  # noqa: E402

sys.path.insert(0, str(Path(__file__).resolve().parent))
import render_bench as rb  # noqa: E402
from owner_trip import drawn_path, load  # noqa: E402

USER_AGENT = "PersonalTrack-owner-trip/1.0 (personal GPS-trace evaluation; low volume, cached)"


def tiles(cache: Path) -> rb.Tiles:
    t = rb.Tiles(cache, True)
    t.session.headers["User-Agent"] = USER_AGENT
    return t


def utc(ms) -> str:
    return datetime.fromtimestamp(int(ms) / 1000, timezone.utc).strftime("%Y-%m-%d %H:%M:%S")


def scalebar(ax):
    x0, x1 = ax.get_xlim()
    y0, y1 = ax.get_ylim()
    lat = np.degrees(2 * np.arctan(np.exp(((y0 + y1) / 2) / rb.EARTH)) - np.pi / 2)
    k = 1 / np.cos(np.radians(lat))
    ground = (x1 - x0) / k
    length = max([n for n in (5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000) if n <= ground / 4] or [5])
    bx, by = x0 + 0.05 * (x1 - x0), y0 + 0.05 * (y1 - y0)
    ax.plot([bx, bx + length * k], [by, by], color="black", linewidth=2.5, zorder=9)
    ax.text(bx, by + 0.015 * (y1 - y0), f"{length} m", fontsize=8, zorder=9)


class Window:
    """One path's stored points and drawn line, loaded once, rendered over any number of windows."""

    def __init__(self, out: Path, path: str, cache: Path):
        replay = out / "replay"
        self.out, self.path = out, path
        self.s = drawn_path(replay, path)
        self.line = load(replay / f"{path}_line.csv")
        self.tiles = tiles(cache)

    def render(self, t0: int, t1: int, name: str, title: str, highlight=None, min_size=80.0) -> Path:
        s, line = self.s, self.line
        m = (s["ts_ms"] >= t0) & (s["ts_ms"] <= t1)
        lt = line["ts_ms"]
        idx = np.where((lt >= t0) & (lt <= t1))[0]
        lm = np.zeros(len(lt), bool)
        if len(idx):
            lm[idx.min():idx.max() + 1] = True
        rx, ry = rb.mercator(s["lat"][m], s["lon"][m])
        sx, sy = rb.mercator(s["s_lat"][m], s["s_lon"][m])
        lx, ly = rb.mercator(line["lat"][lm], line["lon"][lm])
        still = ~(np.nan_to_num(s["speed_mps"][m], nan=0) >= 0.5)
        fig, ax = plt.subplots(figsize=(8, 8), dpi=110)
        xs, ys = np.r_[rx, sx], np.r_[ry, sy]
        if not len(xs):
            plt.close(fig)
            return None
        rb.frame(ax, xs, ys, self.tiles, 880, min_size, True)
        ax.plot(rx, ry, color="#1c7ed6", linewidth=0.8, alpha=0.8, zorder=3, label="raw (stored fixes, straight)")
        ax.scatter(rx[~still], ry[~still], s=8, color="#444444", linewidths=0, zorder=4, label="fix, Doppler >= 0.5")
        ax.scatter(rx[still], ry[still], s=16, facecolors="none", edgecolors="#444444", linewidths=0.7, zorder=4,
                   label="fix, Doppler < 0.5 / none")
        brk = np.where(np.diff(s["segment"][m]) != 0)[0]
        seg_line = line["segment"][lm]
        for v in np.unique(seg_line):
            q = seg_line == v
            ax.plot(lx[q], ly[q], color="#d6336c", linewidth=1.8, alpha=0.85, zorder=5)
        ax.plot([], [], color="#d6336c", linewidth=1.8, label="drawn line")
        if highlight is not None:
            h = highlight[m]
            ax.scatter(sx[h], sy[h], s=18, color="#d6336c", zorder=6, linewidths=0, label="drawn point of ringed fix")
            ax.scatter(rx[h], ry[h], s=70, facecolors="none", edgecolors="red", linewidths=1.2, zorder=6,
                       label=f"ringed fixes ({int(h.sum())})")
        if len(brk):
            ax.scatter(rx[brk + 1], ry[brk + 1], s=60, marker="x", color="black", zorder=8, label="segment start")
        rb.frame(ax, xs, ys, self.tiles, 880, min_size, False)
        scalebar(ax)
        ax.legend(loc="upper right", fontsize=6.5, framealpha=0.85)
        ax.set_title(title, fontsize=9)
        fig.tight_layout()
        dest = self.out / "images" / f"{name}.png"
        dest.parent.mkdir(parents=True, exist_ok=True)
        fig.savefig(dest)
        plt.close(fig)
        dest.chmod(0o600)
        return dest


def render_offsets(out: Path, path: str, offsets: list, cache: Path, max_images: int, pad_ms: int = 30000) -> list:
    """One image per offset episode of owner_trip.offsets, largest first, at most max_images."""
    w = Window(out, path, cache)
    done = []
    for n, e in enumerate(sorted(offsets, key=lambda o: -o["max_m"])[:max_images]):
        bad = np.zeros(len(w.s["ts_ms"]), bool)
        bad[e["i0"]:e["i1"] + 1] = True
        title = (f"{path} offset {n:02d}: max {e['max_m']:.1f} m at accuracy {e['acc_at_max']:.1f} m, {e['fixes']} fixes, "
                 f"Doppler {e['speed_at_max']}\n{utc(e['t0'])} UTC, window +-{pad_ms // 1000} s")
        dest = w.render(e["t0"] - pad_ms, e["t1"] + pad_ms, f"{path}_off{n:02d}", title, bad)
        if dest:
            done.append(dest)
    print(f"tiles fetched: {w.tiles.fetched}")
    return done


def parse_time(v: str) -> int:
    return int(v) if v.isdigit() else int(datetime.fromisoformat(v.replace("Z", "+00:00")).timestamp() * 1000)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("out", type=Path)
    ap.add_argument("path", choices=["recorder", "stored"])
    ap.add_argument("t0")
    ap.add_argument("t1")
    ap.add_argument("name")
    ap.add_argument("--tile-cache", type=Path, default=Path("/home/ubuntu/data/owner-trips/tile-cache"))
    a = ap.parse_args()
    t0, t1 = parse_time(a.t0), parse_time(a.t1)
    print(Window(a.out, a.path, a.tile_cache).render(t0, t1, a.name, f"{a.path} {utc(t0)} - {utc(t1)} UTC"))
