#!/usr/bin/env python3
"""Ground-truth checks of the owner-trip regression matrix (scripts/eval/owner_matrix.py), and a helper that proposes the
real departures of a trip for its ground-truth file.

A trip's ground truth is a private JSON file, <truth-dir>/<trip>.json (never in the repository), holding what the owner
knows and the analyses established; every list is optional, times are ISO-8601 UTC:

    {"still":      [{"label": "...", "from": "...Z", "to": "...Z", "source": "field: stationary"}],
     "departures": [{"label": "...", "at": "...Z", "source": "..."}],
     "walk_ins":   [{"label": "...", "from": "...Z", "to": "...Z", "source": "owner: walk to the stop point"}],
     "unjudged":   [{"label": "...", "from": "...Z", "to": "...Z", "source": "analysis: uncertain resume"}]}

Checks, on a cell's recorder replay (replay/recorder_pairs.csv: what the finalized totals credit each stored pair;
recorder_stored.csv; input.csv: the fixes that variant delivered):
- still window: credited moving time <= 1 min and distance <= 100 m over pairs ending inside it, and no segment opened
  inside it (judged with auto-pause on only: with it off, a segment break there comes from the source's own recorded
  pauses, absent fixes the variant cannot recover);
- departure at t: the first stored fix from t - 30 s on comes at most 60 s after t, and the distance credited over
  (t, t + 180 s] reaches 70 % of the Doppler integral of the delivered fixes over the same span (readings < 0.3 m/s as 0);
- still and unjudged windows also exempt the criterion's gap check (owner_trip.py item 2, exempt_windows): travel the
  recorder drops inside a window the owner knows was still is the intended result, and inside an unjudged window (a resume
  the analyses could not classify as real or false) neither keeping nor dropping it can be judged; exempt gaps are listed
  apart in criterion.json (gaps_exempt) and counted in summary.json;
- walk-in [a, b]: 80 % of the delivered fixes stored, the credited distance reaches half the chord from the first to the
  last delivered fix, and no drawn offset over 15 m and 3x accuracy from a to b + 120 s (the stop after the walk).

Usage (proposal only; the matrix imports the checks):
  owner_matrix_truth.py propose <cell-or-replay-dir> [--exclude ISO/ISO ...]
"""

import argparse
import json
import sys
from datetime import datetime, timezone
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from owner_trip import hav, load  # noqa: E402

STILL_MAX_MOVING_MIN = 1.0
STILL_MAX_DISTANCE_M = 100.0
DEPARTURE_GRACE_S = 30.0
DEPARTURE_MAX_DELAY_S = 60.0
DEPARTURE_SPAN_S = 180.0
DEPARTURE_MIN_CREDIT = 0.7
WALK_MIN_STORED = 0.8
WALK_MIN_CREDIT = 0.5
WALK_STOP_AFTER_S = 120.0
OFFSET_M = 15.0


def ms(iso: str) -> int:
    return int(datetime.fromisoformat(iso.replace("Z", "+00:00")).timestamp() * 1000)


def utc(t: float) -> str:
    return datetime.fromtimestamp(t / 1000, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def load_truth(truth_dir, trip: str):
    f = Path(truth_dir) / f"{trip}.json" if truth_dir else None
    return json.loads(f.read_text()) if f and f.is_file() else None


def exempt_windows(truth) -> list:
    """(from_ms, to_ms) of the still and unjudged windows: inside them a dropped stretch is no gap (see the module doc)."""
    if not truth:
        return []
    return [(ms(w["from"]), ms(w["to"])) for k in ("still", "unjudged") for w in truth.get(k, [])]


def doppler_m(p: dict, a: float, b: float) -> float:
    """Doppler integral of the delivered fixes over pairs inside [a, b] within one input segment."""
    m = np.where((p["ts_ms"] >= a) & (p["ts_ms"] <= b))[0]
    if len(m) < 2:
        return 0.0
    sp = np.nan_to_num(p["speed_mps"][m], nan=0.0)
    sp = np.where(sp < 0.3, 0.0, sp)
    same = p["segment"][m][1:] == p["segment"][m][:-1]
    return float(np.sum(np.where(same, (sp[:-1] + sp[1:]) / 2 * np.diff(p["ts_ms"][m]) / 1000, 0.0)))


def credited(pairs: dict, a: float, b: float):
    """(moving minutes, counted metres) of the recorder pairs ending in (a, b]."""
    m = (pairs["ts_ms"] > a) & (pairs["ts_ms"] <= b)
    return float(np.sum(pairs["moving_ms"][m]) / 60000), float(np.sum(pairs["counted_m"][m]))


def still_check(item, s, pairs, autopause) -> dict:
    a, b = ms(item["from"]), ms(item["to"])
    moving, dist = credited(pairs, a, b)
    seg, ts = s["segment"], s["ts_ms"]
    opened = int(np.sum((ts[1:] >= a) & (ts[1:] <= b) & (seg[1:] != seg[:-1])) + (len(ts) > 0 and a <= ts[0] <= b))
    ok = moving <= STILL_MAX_MOVING_MIN and dist <= STILL_MAX_DISTANCE_M and (opened == 0 or not autopause)
    return dict(kind="still", label=item["label"], passed=bool(ok), moving_min=round(moving, 2), distance_m=round(dist, 1),
                segments_opened=opened, stored_fixes=int(np.sum((ts >= a) & (ts <= b))), segments_judged=bool(autopause))


def departure_check(item, p, s, pairs) -> dict:
    t = ms(item["at"])
    after = s["ts_ms"][s["ts_ms"] >= t - DEPARTURE_GRACE_S * 1000]
    delay = float((after[0] - t) / 1000) if len(after) else None
    dop = doppler_m(p, t, t + DEPARTURE_SPAN_S * 1000)
    _, dist = credited(pairs, t, t + DEPARTURE_SPAN_S * 1000)
    ratio = dist / dop if dop > 0 else None
    ok = delay is not None and delay <= DEPARTURE_MAX_DELAY_S and ratio is not None and ratio >= DEPARTURE_MIN_CREDIT
    return dict(kind="departure", label=item["label"], passed=bool(ok), at=item["at"], delay_s=delay,
                credited_m=round(dist, 1), doppler_m=round(dop, 1), credit_ratio=None if ratio is None else round(ratio, 3))


def walk_in_check(item, p, s, pairs) -> dict:
    a, b = ms(item["from"]), ms(item["to"])
    d = np.where((p["ts_ms"] >= a) & (p["ts_ms"] <= b))[0]
    inside = (s["ts_ms"] >= a) & (s["ts_ms"] <= b)
    stored = int(np.sum(inside))
    chord = float(hav(p["lat"][d[0]], p["lon"][d[0]], p["lat"][d[-1]], p["lon"][d[-1]])) if len(d) > 1 else 0.0
    _, dist = credited(pairs, a, b)
    near = (s["ts_ms"] >= a) & (s["ts_ms"] <= b + WALK_STOP_AFTER_S * 1000)
    off = hav(s["lat"][near], s["lon"][near], s["s_lat"][near], s["s_lon"][near])
    acc = np.nan_to_num(s["accuracy_m"][near], nan=0.0)
    flagged = int(np.sum((off > OFFSET_M) & (off > 3 * acc)))
    ok = len(d) > 0 and stored >= WALK_MIN_STORED * len(d) and dist >= WALK_MIN_CREDIT * chord and flagged == 0
    return dict(kind="walk_in", label=item["label"], passed=bool(ok), delivered=int(len(d)), stored=stored,
                chord_m=round(chord, 1), credited_m=round(dist, 1), offsets_flagged=flagged,
                max_offset_m=round(float(off.max()), 1) if len(off) else None)


def check(cell: Path, truth: dict, autopause: bool) -> list:
    """Every ground-truth check of one cell (cell/replay/ outputs)."""
    if not truth:
        return []
    replay = cell / "replay"
    p, s, pairs = load(replay / "input.csv"), load(replay / "recorder_stored.csv"), load(replay / "recorder_pairs.csv")
    out = [still_check(i, s, pairs, autopause) for i in truth.get("still", [])]
    out += [departure_check(i, p, s, pairs) for i in truth.get("departures", [])]
    out += [walk_in_check(i, p, s, pairs) for i in truth.get("walk_ins", [])]
    return out


def propose(replay: Path, exclude: list) -> list:
    """Candidate real departures: a moving reading (>= 0.5 m/s) after 180 s without one, or the first fix after a recorded
    pause (a gap of 2 min or more between stored segments), followed within 180 s (same segment) by 100 m of Doppler
    distance reaching 50 m. One per pause: a still-run departure within 180 s after a pause departure is the same one."""
    p = load(replay / "input.csv")
    ts, seg, la, lo = p["ts_ms"], p["segment"], p["lat"], p["lon"]
    sp = np.nan_to_num(p["speed_mps"], nan=0.0)
    windows = [tuple(ms(x) for x in e.split("/")) for e in exclude]
    out, last_move, last_dep = [], -1e18, -1e18
    for i in range(len(ts)):
        gap = i == 0 or (seg[i] != seg[i - 1] and ts[i] - ts[i - 1] >= 120000)
        if gap:
            last_move = -1e18
        if (sp[i] >= 0.5 or gap) and ts[i] - last_move >= 180000 and ts[i] - last_dep >= 180000:
            m = np.arange(i, np.searchsorted(ts, ts[i] + 180000, "right"))
            m = m[seg[m] == seg[i]]
            dop = doppler_m({k: v[m] for k, v in p.items()}, ts[i], ts[i] + 180000)
            reach = float(np.max(hav(la[i], lo[i], la[m], lo[m])))
            if dop >= 100 and reach >= 50 and not any(a <= ts[i] <= b for a, b in windows):
                out.append(dict(label=f"{utc(ts[i])[5:16]} {'after a pause' if gap else 'after a stop'}", at=utc(ts[i]),
                                source="proposed by owner_matrix_truth.py (Doppler)"))
                last_dep = ts[i]
        if sp[i] >= 0.5:
            last_move = ts[i]
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("command", choices=["propose"])
    ap.add_argument("dir", type=Path, help="a cell directory or its replay/ directory")
    ap.add_argument("--exclude", nargs="*", default=[], help="ISO/ISO windows to leave out (still windows, known false resumes)")
    a = ap.parse_args()
    replay = a.dir / "replay" if (a.dir / "replay").is_dir() else a.dir
    print(json.dumps({"departures": propose(replay, a.exclude)}, indent=1))


if __name__ == "__main__":
    main()
