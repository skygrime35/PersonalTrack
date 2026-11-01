#!/usr/bin/env python3
"""Owner-trip regression matrix: judge and tabulate the cells OwnerTripMatrixTest replayed, or compare two labels.

summarize <label-dir>: for every cell (<label-dir>/<trip>/<variant>/replay/, listed in matrix.json) the revised stop
criterion of scripts/eval/owner_trip.py on the recorder path (criterion.json / criterion.md beside it, no image) and
the ground-truth checks of owner_matrix_truth.py (<truth-dir>/<trip>.json when present); writes
<label-dir>/summary.json and summary.md (aggregates only: no coordinate).

compare <label-dir-A> <label-dir-B>: cell by cell, B against A; writes <out>/compare.json and compare.md (default
<label-dir-B>/compare-<A>.*) and exits 1 when B regresses a cell: a criterion item or a ground-truth check passing in A
and failing in B, a distance or moving-time error 0.5 point further from its reference, more segments with auto-pause on,
a new needle, gap or phantom segment, or a cell missing or failing in B.

Usage: owner_matrix.py summarize <label-dir> [--truth DIR] [--jobs N]
       owner_matrix.py compare <label-dir-A> <label-dir-B> [--out DIR]
"""

import argparse
import json
import os
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import owner_matrix_truth  # noqa: E402
import owner_trip  # noqa: E402

ITEMS = ["1_no_phantom_segment", "2_no_needle_no_gap", "3_distance_within_2pct", "4_moving_time_within_3pct"]
ERR_STEP = 0.5


def judge(args) -> dict:
    """Criterion and ground truth of one cell (runs in a worker process)."""
    cell_dir, truth, autopause = args
    try:
        return judge_cell(cell_dir, truth, autopause)
    except Exception as e:  # one broken cell must not hide the others: reported as a failed cell
        return dict(error=f"judging: {e!r}")


def judge_cell(cell_dir: Path, truth, autopause: bool) -> dict:
    metrics = json.loads((cell_dir / "replay" / "metrics.json").read_text())
    res = owner_trip.evaluate(cell_dir, "recorder", owner_matrix_truth.exempt_windows(truth))
    (cell_dir / "criterion.json").write_text(json.dumps({"recorder": res}, indent=1))
    (cell_dir / "criterion.md").write_text(owner_trip.report({"recorder": res}, metrics))
    gt = owner_matrix_truth.check(cell_dir, truth, autopause)
    rec = metrics["recorder"]
    return dict(
        items={k: bool(v) for k, v in res["items"].items()}, automatic_pass=bool(res["automatic_pass"]),
        km=res["km"], doppler_km=res["reference"]["doppler_km"], distance_err_pct=res["distance_err_pct"],
        moving_min=res["moving_min"], moving_ref_min=res["reference"]["mt_ref_min"], moving_err_pct=res["moving_err_pct"],
        segments=len(res["segments"]), phantom=len(res["phantom_segments"]), needles=len(res["needles"]),
        gaps=len(res["gaps"]), gaps_exempt=len(res["gaps_exempt"]), offsets=len(res["offsets_for_review"]),
        max_offset_m=max([o["max_m"] for o in res["offsets_for_review"]], default=0.0),
        stored_points=rec["stored_points"], pauses=rec["pauses"], truth=gt,
        truth_pass=sum(c["passed"] for c in gt), truth_total=len(gt))


def autopause_of(cell: dict) -> bool:
    return any("autopause=on" in e for e in cell["schedule"])


def summarize(label_dir: Path, truth_dir, jobs: int) -> dict:
    matrix = json.loads((label_dir / "matrix.json").read_text())
    cells = [c for c in matrix["cells"] if not c.get("error")]
    tasks = [(label_dir / c["dir"], owner_matrix_truth.load_truth(truth_dir, c["trip"]), autopause_of(c)) for c in cells]
    with ProcessPoolExecutor(max_workers=max(1, jobs)) as pool:
        judged = list(pool.map(judge, tasks))
    rows, failed = [], [dict(dir=c["dir"], error=c["error"]) for c in matrix["cells"] if c.get("error")]
    for c, j in zip(cells, judged):
        if "error" in j:
            failed.append(dict(dir=c["dir"], error=j["error"]))
            continue
        rows.append(dict(trip=c["trip"], variant=c["variant"], description=c["description"], autopause=autopause_of(c),
                         delivered_fixes=c["delivered_fixes"], replay_seconds=c["seconds"], **j))
    refs = {r["trip"]: r for r in rows if r["variant"] == "ref"}
    for r in rows:
        ref = refs.get(r["trip"])
        r["km_vs_ref_pct"] = 100 * (r["km"] / ref["km"] - 1) if ref and ref["km"] > 0 else None
        r["moving_vs_ref_pct"] = 100 * (r["moving_min"] / ref["moving_min"] - 1) if ref and ref["moving_min"] > 0 else None
    summary = dict(label=label_dir.name, trips=matrix["trips"], rows=rows,
                   failed_cells=failed,
                   replay_seconds=matrix["replay_seconds"], threads=matrix["threads"])
    (label_dir / "summary.json").write_text(json.dumps(summary, indent=1))
    (label_dir / "summary.md").write_text(summary_md(summary))
    return summary


def pf(v: bool) -> str:
    return "PASS" if v else "FAIL"


def num(v, fmt="{:+.2f}") -> str:
    return "-" if v is None else fmt.format(v)


def summary_md(s: dict) -> str:
    out = [f"# Owner-trip matrix: {s['label']}", "",
           f"{len(s['rows'])} cells, replay {s['replay_seconds']:.0f} s on {s['threads']} threads. Items 1-4: revised stop "
           "criterion on the recorder replay (item 5, the drawn offsets, is counted here and judged on images). Errors in % "
           "against the cell's own Doppler references; 'vs ref': against the trip's reference cell.", "",
           "| trip | variant | 1 | 2 | 3 | 4 | km | dist err | vs ref | moving min | mt err | vs ref | segs | offsets (max m) | truth |",
           "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
    for r in s["rows"]:
        it = [pf(r["items"][k]) for k in ITEMS]
        out.append(f"| {r['trip']} | {r['variant']} | {' | '.join(it)} | {r['km']:.3f} | {num(r['distance_err_pct'])} | "
                   f"{num(r['km_vs_ref_pct'])} | {r['moving_min']:.2f} | {num(r['moving_err_pct'])} | {num(r['moving_vs_ref_pct'])} | "
                   f"{r['segments']} | {r['offsets']} ({r['max_offset_m']:.1f}) | {r['truth_pass']}/{r['truth_total']} |")
    out += ["", "## Ground-truth failures", ""]
    fails = [(r, c) for r in s["rows"] for c in r["truth"] if not c["passed"]]
    out += [f"- {r['trip']} {r['variant']}: {c['kind']} '{c['label']}': {truth_detail(c)}" for r, c in fails] or ["- none"]
    out += ["", "## Trips", ""]
    for t in s["trips"]:
        out.append(f"- {t['trip']}: {t['points']} fixes, {t['gpx_segments']} GPX segments, schedule {t['schedule_source']}; "
                   f"recorded pauses {len(t['source_pauses'])} ({t['source_paused_min']:.0f} min without fixes in every variant); "
                   f"variants not possible: {'; '.join(t['skipped_variants']) or 'none'}")
    if s["failed_cells"]:
        out += ["", "## Cells that did not run", ""] + [f"- {c['dir']}: {c['error']}" for c in s["failed_cells"]]
    return "\n".join(out) + "\n"


def truth_detail(c: dict) -> str:
    keys = {"still": ["moving_min", "distance_m", "segments_opened", "stored_fixes"],
            "departure": ["at", "delay_s", "credited_m", "doppler_m", "credit_ratio"],
            "walk_in": ["delivered", "stored", "chord_m", "credited_m", "offsets_flagged", "max_offset_m"]}[c["kind"]]
    return ", ".join(f"{k} {c[k]}" for k in keys)


def compare(a_dir: Path, b_dir: Path, out_dir) -> list:
    a = {(r["trip"], r["variant"]): r for r in json.loads((a_dir / "summary.json").read_text())["rows"]}
    b = {(r["trip"], r["variant"]): r for r in json.loads((b_dir / "summary.json").read_text())["rows"]}
    rows = []
    for key in sorted(set(a) | set(b)):
        ra, rb = a.get(key), b.get(key)
        reg, better = [], []
        if rb is None or ra is None:
            (reg if rb is None else better).append("cell missing in " + ("B" if rb is None else "A"))
        else:
            diff_cell(ra, rb, reg, better)
        rows.append(dict(trip=key[0], variant=key[1], regressions=reg, improvements=better,
                         a=None if ra is None else brief(ra), b=None if rb is None else brief(rb)))
    target = Path(out_dir) if out_dir else b_dir
    stem = "compare" if out_dir else f"compare-{a_dir.name}"
    target.mkdir(parents=True, exist_ok=True)
    (target / f"{stem}.json").write_text(json.dumps(dict(a=a_dir.name, b=b_dir.name, rows=rows), indent=1))
    (target / f"{stem}.md").write_text(compare_md(a_dir.name, b_dir.name, rows))
    print((target / f"{stem}.md").read_text())
    return rows


def diff_cell(ra, rb, reg, better):
    for k in ITEMS:
        if ra["items"][k] != rb["items"][k]:
            (better if rb["items"][k] else reg).append(f"item {k} {pf(ra['items'][k])} -> {pf(rb['items'][k])}")
    for k in ("distance_err_pct", "moving_err_pct"):
        if ra[k] is not None and rb[k] is not None and abs(abs(rb[k]) - abs(ra[k])) >= ERR_STEP:
            (reg if abs(rb[k]) > abs(ra[k]) else better).append(f"{k} {ra[k]:+.2f} -> {rb[k]:+.2f}")
    for k in ("phantom", "needles", "gaps") + (("segments",) if rb["autopause"] else ()):
        if rb[k] != ra[k]:
            (reg if rb[k] > ra[k] else better).append(f"{k} {ra[k]} -> {rb[k]}")
    ta = {(c["kind"], c["label"]): c["passed"] for c in ra["truth"]}
    for c in rb["truth"]:
        was = ta.get((c["kind"], c["label"]))
        if was is not None and was != c["passed"]:
            (better if c["passed"] else reg).append(f"{c['kind']} '{c['label']}' {pf(was)} -> {pf(c['passed'])}: {truth_detail(c)}")


def brief(r: dict) -> dict:
    return {k: r[k] for k in ("automatic_pass", "km", "distance_err_pct", "moving_min", "moving_err_pct", "segments",
                              "offsets", "truth_pass", "truth_total")}


def compare_md(a: str, b: str, rows: list) -> str:
    n = sum(1 for r in rows if r["regressions"])
    out = [f"# Owner-trip matrix: {b} against {a}", "", f"{len(rows)} cells, {n} with a regression.", "",
           "| trip | variant | criterion A -> B | km A -> B | moving min A -> B | segs | truth | verdict |", "|---|---|---|---|---|---|---|---|"]
    for r in rows:
        x, y = r["a"], r["b"]
        if x is None or y is None:
            out.append(f"| {r['trip']} | {r['variant']} | - | - | - | - | - | {'; '.join(r['regressions'] + r['improvements'])} |")
            continue
        verdict = "REGRESSION" if r["regressions"] else ("better" if r["improvements"] else "same")
        out.append(f"| {r['trip']} | {r['variant']} | {pf(x['automatic_pass'])} -> {pf(y['automatic_pass'])} | {x['km']:.3f} -> "
                   f"{y['km']:.3f} | {x['moving_min']:.2f} -> {y['moving_min']:.2f} | {x['segments']} -> {y['segments']} | "
                   f"{x['truth_pass']}/{x['truth_total']} -> {y['truth_pass']}/{y['truth_total']} | {verdict} |")
    out += ["", "## Details", ""]
    for r in rows:
        if r["regressions"] or r["improvements"]:
            out += [f"- {r['trip']} {r['variant']}:"] + [f"  - REGRESSION {x}" for x in r["regressions"]] + \
                   [f"  - better {x}" for x in r["improvements"]]
    return "\n".join(out) + "\n"


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("summarize")
    s.add_argument("label_dir", type=Path)
    s.add_argument("--truth", type=Path, default=Path("/home/ubuntu/data/owner-trips/ground-truth"))
    s.add_argument("--jobs", type=int, default=2)
    c = sub.add_parser("compare")
    c.add_argument("a", type=Path)
    c.add_argument("b", type=Path)
    c.add_argument("--out", type=Path)
    a = ap.parse_args()
    os.umask(0o077)
    if a.cmd == "summarize":
        summary = summarize(a.label_dir, a.truth, a.jobs)
        print((a.label_dir / "summary.md").read_text())
        sys.exit(1 if summary["failed_cells"] else 0)
    rows = compare(a.a, a.b, a.out)
    sys.exit(1 if any(r["regressions"] for r in rows) else 0)


if __name__ == "__main__":
    main()
