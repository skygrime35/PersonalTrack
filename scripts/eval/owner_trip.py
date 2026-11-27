#!/usr/bin/env python3
"""Revised stop criterion of an field trip, from the outputs of OwnerTripReplayTest (scripts/eval/run_owner_trip.sh).

Reads <out>/replay/ (input.csv, <path>_stored.csv or stored_smoothed.csv, metrics.json) and writes <out>/criterion.json,
<out>/criterion.md (aggregates only, no coordinate) and, unless --render none, <out>/images/ (owner_trip_render.py).

The criterion (owner-approved, revised 2026-10-21; DOCS/research/tracking-precision-2/improvement-loop.md and bench.md,
"Field trips"), judged on the recorder replay and reported for the stored trip as well:
1. no false resume / phantom segment: every segment after the first (each one opened by a resume or a break) shows
   travel (3 readings >= 0.5 m/s, or its fixes reach max(30 m, 2x their median accuracy) from its first one); the first
   segment is the start, often a lone fix before the first pause; a segment opened by auto-pause switched off (the first
   stored fix at or after a switch-off logged in recorder_events.csv: "off means record from now", 2026-11-08) is exempt,
   listed apart (phantom_exempt);
2. no needle (an out-and-back of 1-3 drawn points whose legs exceed max(50 m, 3x accuracy) and whose return lands within
   half a leg, unless the readings cover every leg: a turn loop sampled sparsely) and no gap (input travel outside the replay's segments: a run of one input segment with 100 m of Doppler
   distance whose fixes reach 50 m; or a drawn pair of one segment spanning over 30 s and 200 m); a gap lying wholly
   inside a ground-truth still or unjudged window (--truth, owner_matrix_truth.exempt_windows: travel the owner knows did
   not happen, or that the analyses could not classify) is listed apart as exempt, not failed;
3. distance within +-2 % of the Doppler integral (trapezoid, readings < 0.3 m/s zeroed) over the replay's spans; the raw
   chord over the reference's moving pairs is a cross-check;
4. moving time within +-3 % of the Doppler reference over the replay's spans: a pair moves when either end reads
   >= 0.5 m/s, a reading within its own speed accuracy only when a confident moving reading (over its accuracy) of the
   span lies within 30 s (since 2026-11-10: indoors 1.2-2.4 m/s under 4-5 m/s alone made 30 min of reference movement at
   a long indoor stay on trip 18; dropping every such reading also dropped 2.4 min of a 12 s cell's slow walks between confident ones), plus crossed dips (a run of >= 2 readings < 0.5 m/s or none, bracketed within 30 s by moving readings whose
   raw chord implies >= 0.5 m/s and exceeds hypot(acc_a, acc_b)), plus walk pairs (both ends inside a walk the positions
   show, PositionWalks: a Doppler-still walk the reference cannot see);
5. drawn offsets > 15 m and > 3x accuracy are listed (one image each) for visual review: they fail the trip only when an
   image shows a visible defect, which the reviewer judges.

Usage: owner_trip.py <out-dir> [--path recorder|stored] [--tile-cache DIR] [--render offsets|all|none] [--max-images N]
                    [--truth <trip>.json]
"""

import argparse
import json
import math
import os
from pathlib import Path

import numpy as np

R = 6371008.8
MOVING = 0.5
DOPPLER_ZERO = 0.3
DIP_CAP_S = 30.0
GAP_DOPPLER_M = 100.0
GAP_REACH_M = 50.0
TURN_SPEED_SLACK = 1.25
UNCERTAIN_CONTEXT_S = 30.0


def hav(a1, o1, a2, o2):
    p1, p2 = np.radians(a1), np.radians(a2)
    dl = np.radians(np.asarray(o2) - np.asarray(o1))
    h = np.sin((p2 - p1) / 2) ** 2 + np.cos(p1) * np.cos(p2) * np.sin(dl / 2) ** 2
    return 2 * R * np.arcsin(np.sqrt(np.clip(h, 0, 1)))


def load(path: Path) -> dict:
    """CSV as a dict of float arrays (empty cells NaN); text columns kept as strings."""
    with open(path) as f:
        header = f.readline().strip().split(",")
        rows = [line.rstrip("\n").split(",") for line in f if line.strip()]
    cols = {}
    for k, name in enumerate(header):
        raw = [r[k] if k < len(r) else "" for r in rows]
        try:
            cols[name] = np.array([float(v) if v != "" else np.nan for v in raw])
        except ValueError:
            cols[name] = np.array(raw)
    return cols


def drawn_path(replay: Path, path: str) -> dict:
    """Stored fixes of a path with their drawn position (s_lat, s_lon)."""
    return load(replay / ("recorder_stored.csv" if path == "recorder" else "stored_smoothed.csv"))


def span_keys(p: dict, s: dict) -> np.ndarray:
    """Per input fix: a pair key that is equal for two fixes only when they share an input segment and a replay segment's
    span; a fix outside every span gets a key of its own (no pair)."""
    ts = p["ts_ms"]
    key = -1.0 - np.arange(len(ts))
    seg = s["segment"]
    for v in np.unique(seg):
        t = s["ts_ms"][seg == v]
        inside = (ts >= t.min()) & (ts <= t.max())
        key[inside] = p["segment"][inside] * 100000 + v
    return key


def references(p: dict, key: np.ndarray) -> dict:
    ts, la, lo = p["ts_ms"], p["lat"], p["lon"]
    sp = np.nan_to_num(p["speed_mps"], nan=0.0)
    acc = np.nan_to_num(p["accuracy_m"], nan=10.0)
    walk = p["position_walk"] > 0
    sacc = p.get("speed_acc", np.full(len(ts), np.nan))
    dt = np.diff(ts) / 1000.0
    same = key[1:] == key[:-1]
    chord = hav(la[:-1], lo[:-1], la[1:], lo[1:])
    spz = np.where(sp < DOPPLER_ZERO, 0.0, sp)
    doppler_m = float(np.sum(np.where(same, (spz[:-1] + spz[1:]) / 2 * dt, 0.0)))
    mv = (sp >= MOVING) & ~uncertain_alone(ts, sp, sacc, key)
    either = same & (mv[:-1] | mv[1:])
    crossed = np.zeros(len(dt), bool)
    dips, i, n = 0, 0, len(ts)
    while i < n:
        if mv[i]:
            i += 1
            continue
        j = i
        while j + 1 < n and not mv[j + 1] and key[j + 1] == key[i]:
            j += 1
        a, b = i - 1, j + 1
        if a >= 0 and b < n and j > i and key[a] == key[i] == key[b] and mv[a] and mv[b]:
            span = (ts[b] - ts[a]) / 1000.0
            c = float(hav(la[a], lo[a], la[b], lo[b]))
            if 0 < span <= DIP_CAP_S and c / span >= MOVING and c > math.hypot(acc[a], acc[b]):
                crossed[i:j] = True
                dips += 1
        i = j + 1
    crossed &= same
    walks = same & walk[:-1] & walk[1:]
    moving = either | crossed | walks
    return dict(
        doppler_km=doppler_m / 1000, chord_moving_km=float(chord[moving].sum() / 1000),
        mt_either_min=float(dt[either].sum() / 60), mt_crossed_min=float(dt[crossed & ~either].sum() / 60),
        mt_walk_min=float(dt[walks & ~(either | crossed)].sum() / 60), mt_ref_min=float(dt[moving].sum() / 60),
        crossed_dips=dips, input_fixes_in_spans=int(np.sum(key >= 0)),
    )


def uncertain_alone(ts: np.ndarray, sp: np.ndarray, sacc: np.ndarray, key: np.ndarray) -> np.ndarray:
    """Per input fix: a reading of MOVING or more within its own speed accuracy with no confident moving
    reading (>= MOVING and over its accuracy) of the same span within UNCERTAIN_CONTEXT_S: no evidence of movement."""
    uncertain = (sp >= MOVING) & (sp <= sacc)
    confident = np.where((sp >= MOVING) & ~(sp <= sacc))[0]
    out = np.zeros(len(ts), bool)
    for i in np.where(uncertain)[0]:
        lo, hi = np.searchsorted(ts[confident], [ts[i] - UNCERTAIN_CONTEXT_S * 1000, ts[i] + UNCERTAIN_CONTEXT_S * 1000 + 1])
        out[i] = not np.any(key[confident[lo:hi]] == key[i])
    return out


def reachable(s: dict, a: int, b: int) -> bool:
    """The drawn leg from a to b is one the receiver's own readings cover: at most TURN_SPEED_SLACK times the faster of its
    two speeds over the interval, plus the larger accuracy (a turn loop sampled at 7-12 s, whose tip is a real fix; the slack
    covers a car accelerating between two instantaneous readings 12 s apart; 2026-11-01 final wave)."""
    va, vb = s["speed_mps"][a], s["speed_mps"][b]
    if np.isnan(va) or np.isnan(vb):
        return False
    dt = (s["ts_ms"][b] - s["ts_ms"][a]) / 1000
    leg = hav(s["s_lat"][a], s["s_lon"][a], s["s_lat"][b], s["s_lon"][b])
    acc = np.nan_to_num(s["accuracy_m"][[a, b]], nan=10.0)
    return bool(leg <= TURN_SPEED_SLACK * max(va, vb) * dt + float(np.max(acc)))


def needles(s: dict) -> list:
    """Out-and-back excursions of 1-3 drawn points. One whose every leg the readings cover (reachable) is a real turn, not
    a needle: at 7 s and 12 s a motorway loop's tip is sampled once and the line goes out and back to it."""
    out = []
    la, lo, acc, seg = s["s_lat"], s["s_lon"], np.nan_to_num(s["accuracy_m"], nan=10.0), s["segment"]
    i, n = 1, len(la)
    while i < n - 1:
        hit = None
        for size in (1, 2, 3):
            last = i + size - 1
            if last + 1 >= n or seg[i - 1] != seg[last + 1]:
                break
            leg = min(hav(la[i - 1], lo[i - 1], la[i], lo[i]), hav(la[last], lo[last], la[last + 1], lo[last + 1]))
            turn = all(reachable(s, k, k + 1) for k in range(i - 1, last + 1))
            if leg > max(50.0, 3 * float(np.max(acc[i:last + 1]))) and hav(la[i - 1], lo[i - 1], la[last + 1], lo[last + 1]) < 0.5 * leg \
                    and not turn:
                hit = dict(ts=int(s["ts_ms"][i]), leg_m=round(float(leg), 1), points=size)
                break
        if hit:
            out.append(hit)
            i += hit["points"]
        else:
            i += 1
    return out


def gaps(p: dict, s: dict, key: np.ndarray) -> list:
    """Travel of the input missing from the replay, and long straight holes inside one drawn segment.

    Missing travel: a contiguous run of input fixes of one input segment outside every replay span whose Doppler
    distance reaches GAP_DOPPLER_M and whose fixes reach GAP_REACH_M from its first one. The recorder replay drops what
    today's auto-pause no longer resumes for (moves around a building, 5-90 m of Doppler, under 50 m of reach on
    the five 2026-10 trips): an improvement, not a gap."""
    out = []
    sp = np.nan_to_num(p["speed_mps"], nan=0.0)
    outside = np.where(key < 0)[0]
    pieces = np.split(outside, np.where((np.diff(outside) > 1) | (np.diff(p["segment"][outside]) != 0))[0] + 1)
    for m in pieces:
        if len(m) < 2:
            continue
        dop = float(np.sum((sp[m][:-1] + sp[m][1:]) / 2 * np.diff(p["ts_ms"][m]) / 1000))
        reach = float(np.max(hav(p["lat"][m[0]], p["lon"][m[0]], p["lat"][m], p["lon"][m])))
        if dop >= GAP_DOPPLER_M and reach >= GAP_REACH_M:
            out.append(dict(kind="dropped", t0=int(p["ts_ms"][m[0]]), t1=int(p["ts_ms"][m[-1]]), fixes=len(m),
                            moving_readings=int(np.sum(sp[m] >= MOVING)), doppler_m=round(dop), reach_m=round(reach)))
    ts, seg = s["ts_ms"], s["segment"]
    c = hav(s["s_lat"][:-1], s["s_lon"][:-1], s["s_lat"][1:], s["s_lon"][1:])
    for k in np.where((seg[1:] == seg[:-1]) & (np.diff(ts) > 30000) & (c > 200))[0]:
        out.append(dict(kind="hole", t0=int(ts[k]), t1=int(ts[k + 1]), chord_m=round(float(c[k]))))
    return out


def switch_offs(replay: Path) -> np.ndarray:
    """Times of the fixes at which auto-pause turned off (recorder_events.csv), empty when the file is absent."""
    path = replay / "recorder_events.csv"
    if not path.exists():
        return np.array([])
    e = load(path)
    on = e["auto_pause"] > 0
    return e["ts_ms"][1:][on[:-1] & ~on[1:]]


def opened_by_switch_off(s: dict, offs: np.ndarray) -> set:
    """First timestamps of the segments a switch-off opened: the first stored fix at or after each switch-off."""
    ts = s["ts_ms"]
    firsts = set()
    for w in offs:
        k = int(np.searchsorted(ts, w))
        if k < len(ts):
            firsts.add(int(ts[k]))
    return firsts


def segment_table(s: dict) -> list:
    rows, seg = [], s["segment"]
    sp = np.nan_to_num(s["speed_mps"], nan=0.0)
    for v in np.unique(seg):
        m = np.where(seg == v)[0]
        reach = float(np.max(hav(s["lat"][m[0]], s["lon"][m[0]], s["lat"][m], s["lon"][m])))
        acc = float(np.nanmedian(s["accuracy_m"][m])) if np.any(~np.isnan(s["accuracy_m"][m])) else 10.0
        rows.append(dict(segment=int(v), points=len(m), t0=int(s["ts_ms"][m[0]]), t1=int(s["ts_ms"][m[-1]]),
                         moving_readings=int(np.sum(sp[m] >= MOVING)), reach_m=round(reach, 1), median_acc_m=round(acc, 1),
                         travel=bool(np.sum(sp[m] >= MOVING) >= 3 or reach >= max(30.0, 2 * acc))))
    return rows


def offsets(s: dict, threshold=15.0, k=3.0) -> list:
    off = hav(s["lat"], s["lon"], s["s_lat"], s["s_lon"])
    acc = np.nan_to_num(s["accuracy_m"], nan=0.0)
    bad = (off > threshold) & (off > k * acc)
    out, i, n = [], 0, len(off)
    while i < n:
        if not bad[i]:
            i += 1
            continue
        j = i
        while j + 1 < n and bad[j + 1]:
            j += 1
        q = i + int(np.argmax(off[i:j + 1]))
        sp = s["speed_mps"][q]
        out.append(dict(i0=i, i1=j, t0=int(s["ts_ms"][i]), t1=int(s["ts_ms"][j]), fixes=j - i + 1, max_m=round(float(off[q]), 1),
                        acc_at_max=round(float(acc[q]), 1), speed_at_max=None if np.isnan(sp) else round(float(sp), 2),
                        segment=int(s["segment"][i])))
        i = j + 1
    return out


def split_exempt(found: list, windows) -> tuple:
    """(gaps, exempt): a gap whose whole span [t0, t1] lies inside one of the (from_ms, to_ms) windows is exempt."""
    inside = [g for g in found if any(a <= g["t0"] and g["t1"] <= b for a, b in windows)]
    return [g for g in found if g not in inside], inside


def add_hole_chords(ref: dict, pairs_csv: Path) -> None:
    """Credited hole chords (since 2026-11-18, `HoleChords`): no reading covers a hole, so the replay's own credit for each
    (its chord and its span, the `hole_chord` pairs) joins the distance and moving-time references, which otherwise only
    cover the replay's spans. Absent column (a replay of earlier code): nothing added."""
    ref.update(hole_chords=0, hole_chord_km=0.0, hole_chord_min=0.0)
    if not pairs_csv.exists():
        return
    pairs = load(pairs_csv)
    if "hole_chord" not in pairs:
        return
    m = pairs["hole_chord"] > 0
    ref.update(hole_chords=int(m.sum()), hole_chord_km=float(pairs["counted_m"][m].sum() / 1000),
               hole_chord_min=float(pairs["moving_ms"][m].sum() / 60000))
    ref["doppler_km"] += ref["hole_chord_km"]
    ref["chord_moving_km"] += ref["hole_chord_km"]
    ref["mt_ref_min"] += ref["hole_chord_min"]


def evaluate(out: Path, path: str, exempt_windows=()) -> dict:
    replay = out / "replay"
    metrics = json.loads((replay / "metrics.json").read_text())
    p, s = load(replay / "input.csv"), drawn_path(replay, path)
    pm = metrics[path]
    key = span_keys(p, s)
    ref = references(p, key)
    add_hole_chords(ref, replay / ("recorder_pairs.csv" if path == "recorder" else "stored_pairs.csv"))
    km, mt = pm["final_distance_m"] / 1000, pm["final_moving_ms"] / 60000
    segs = segment_table(s)
    switched = opened_by_switch_off(s, switch_offs(replay))
    phantom_exempt = [r for r in segs[1:] if not r["travel"] and r["t0"] in switched]
    phantom = [r for r in segs[1:] if not r["travel"] and r["t0"] not in switched]
    gp, exempt = split_exempt(gaps(p, s, key), exempt_windows)
    nd, off = needles(s), offsets(s)
    dist_err = 100 * (km / ref["doppler_km"] - 1) if ref["doppler_km"] > 0 else None
    mt_err = 100 * (mt / ref["mt_ref_min"] - 1) if ref["mt_ref_min"] > 0 else None
    items = {
        "1_no_phantom_segment": not phantom,
        "2_no_needle_no_gap": not nd and not gp,
        "3_distance_within_2pct": dist_err is not None and abs(dist_err) <= 2.0,
        "4_moving_time_within_3pct": mt_err is not None and abs(mt_err) <= 3.0,
    }
    return dict(path=path, km=km, moving_min=mt, distance_err_pct=dist_err, moving_err_pct=mt_err,
                distance_err_vs_chord_pct=100 * (km / ref["chord_moving_km"] - 1) if ref["chord_moving_km"] > 0 else None,
                reference=ref, live_distance_m=pm["live_distance_m"], live_moving_ms=pm["live_moving_ms"],
                items=items, automatic_pass=all(items.values()), offsets_for_review=off, needles=nd, gaps=gp, gaps_exempt=exempt,
                phantom_segments=phantom, phantom_exempt=phantom_exempt, segments=segs)


def pct(v) -> str:
    """A signed percentage, or n/a when its reference is zero (a cell or a trip without travel, a night during a long indoor stay)."""
    return "n/a" if v is None else f"{v:+.2f}"


def report(res: dict, metrics: dict) -> str:
    lines = [f"# Field trip criterion: {metrics.get('trip')}", "",
             f"{metrics['points']} points, {metrics['gpx_segments']} GPX segments; schedule {metrics['schedule_source']}:", ""]
    lines += [f"- {e}" for e in metrics["schedule"]]
    for r in res.values():
        f = r["reference"]
        lines += ["", f"## {r['path']}: automatic items {'PASS' if r['automatic_pass'] else 'FAIL'}", ""]
        lines += [f"- {k}: {'PASS' if v else 'FAIL'}" for k, v in r["items"].items()]
        lines += [f"- distance {r['km']:.3f} km vs Doppler {f['doppler_km']:.3f} ({pct(r['distance_err_pct'])} %), "
                  f"vs moving chord {f['chord_moving_km']:.3f} ({pct(r['distance_err_vs_chord_pct'])} %); live {r['live_distance_m'] / 1000:.3f} km",
                  f"- moving {r['moving_min']:.2f} min vs reference {f['mt_ref_min']:.2f} ({pct(r['moving_err_pct'])} %): either "
                  f"{f['mt_either_min']:.2f} + crossed dips {f['mt_crossed_min']:.2f} ({f['crossed_dips']}) + walk pairs {f['mt_walk_min']:.2f}; "
                  f"live {r['live_moving_ms'] / 60000:.2f} min; references include {f['hole_chords']} hole chords "
                  f"({f['hole_chord_km']:.3f} km, {f['hole_chord_min']:.2f} min)",
                  f"- segments {len(r['segments'])}, phantom {len(r['phantom_segments'])} (exempt, opened by a switch-off: {len(r['phantom_exempt'])}); needles {len(r['needles'])}; gaps {len(r['gaps'])} "
                  f"(exempt, inside ground-truth windows: {len(r.get('gaps_exempt', []))})",
                  f"- offsets > 15 m and > 3x accuracy (review the images): {len(r['offsets_for_review'])}, max "
                  f"{max([o['max_m'] for o in r['offsets_for_review']], default=0):.1f} m"]
    fl = metrics.get("fieldlog")
    if fl:
        lines += ["", "## Field log: app against replay", "",
                  f"- {fl['delivered']} delivered fixes, records {fl['records']}; logged interval mismatches {fl['interval_mismatches']}",
                  f"- settings changes: {', '.join(fl['settings_changes'])}",
                  f"- app fates {fl['app_fates']}, replay fates {fl['replay_fates']}",
                  f"- same decision {fl['agree']} / {fl['delivered']}; differing (app>replay) {fl['disagree']}",
                  f"- held fixes released at resumes: app {fl.get('released_app')}, replay {fl.get('released_replay')}, "
                  f"fixes differing {fl.get('release_mismatches')}",
                  f"- final stored: app {fl['app_stored_final']}, replay {fl['replay_stored_final']}, both {fl['stored_both']}, "
                  f"app only {fl['stored_app_only']}, replay only {fl['stored_replay_only']}"]
    return "\n".join(lines) + "\n"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out", type=Path)
    ap.add_argument("--path", choices=["recorder", "stored", "both"], default="both")
    ap.add_argument("--tile-cache", type=Path, default=Path("/home/ubuntu/data/owner-trips/tile-cache"))
    ap.add_argument("--render", choices=["offsets", "all", "none"], default="offsets")
    ap.add_argument("--max-images", type=int, default=60)
    ap.add_argument("--truth", type=Path, help="the trip's ground-truth JSON: its still and unjudged windows exempt gaps")
    a = ap.parse_args()
    os.umask(0o077)
    metrics = json.loads((a.out / "replay" / "metrics.json").read_text())
    paths = ["recorder", "stored"] if a.path == "both" else [a.path]
    windows = []
    if a.truth:
        import owner_matrix_truth
        windows = owner_matrix_truth.exempt_windows(json.loads(a.truth.read_text()))
    res = {path: evaluate(a.out, path, windows) for path in paths}
    (a.out / "criterion.json").write_text(json.dumps(res, indent=1))
    text = report(res, metrics)
    (a.out / "criterion.md").write_text(text)
    print(text)
    if a.render != "none":
        import owner_trip_render
        for path in paths:
            done = owner_trip_render.render_offsets(a.out, path, res[path]["offsets_for_review"], a.tile_cache, a.max_images)
            print(f"{path}: {len(done)} offset images in {a.out / 'images'}")
    for root, dirs, files in os.walk(a.out):
        for d in dirs:
            os.chmod(os.path.join(root, d), 0o700)
        for f in files:
            os.chmod(os.path.join(root, f), 0o600)
    os.chmod(a.out, 0o700)


if __name__ == "__main__":
    main()
