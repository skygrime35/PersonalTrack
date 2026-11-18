#!/usr/bin/env python3
"""Convert the fetched raw traces into the bench's common CSVs and write manifest.json.

Input: <root>/raw/<dataset>/..., as written by fetch_datasets.py. Output, per trace,
<root>/traces/<id>/:
- fixes.csv: ts_ms,lat,lon,alt,accuracy_m,speed_mps,speed_acc_mps,bearing_deg,provider
  (the Android Location API fixes of one provider, FLP when the log has it, GPS otherwise),
  trimmed to the span the truth covers;
- truth.csv: ts_ms,lat,lon,alt (UTC milliseconds, WGS84, ellipsoid height).
Then <root>/manifest.json with the tags and the TUNING / HOLDOUT split, made per session (several
phones record the same drive or walk: splitting per trace would leak one session into both sets).

Usage: python3 scripts/eval/convert_datasets.py [--root /home/ubuntu/data/gnss-datasets]
"""

import argparse
import calendar
import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path

from trace_stats import describe

HOLDOUT_SHARE = 0.3
MIN_FIXES = 300
GPS_EPOCH_UNIX = 315_964_800
LEAP_SECONDS = 18  # GPS - UTC since 2017, valid for every trace here (2020-2024).
FIX_HEADER = "ts_ms,lat,lon,alt,accuracy_m,speed_mps,speed_acc_mps,bearing_deg,provider"


def read_fixes(path: Path) -> dict[str, list[list[str]]]:
    """Fix records per provider. GnssLogger and Mimir share the column order: Fix, Provider, lat,
    lon, altitude, speed, accuracy, bearing, Unix time ms, speed accuracy, ..."""
    by_provider: dict[str, list[list[str]]] = {}
    for line in path.read_text(errors="replace").splitlines():
        if line.startswith("Fix,"):
            fields = line.split(",")
            if len(fields) >= 10:
                by_provider.setdefault(fields[1].upper(), []).append(fields)
    return by_provider


def optional(value: str, absent_when_zero: bool = False) -> str:
    if value == "" or (absent_when_zero and float(value) == 0.0):
        return ""
    return value


def fix_rows(records: list[list[str]], provider: str) -> list[list[str]]:
    """CSV rows sorted by time, duplicate timestamps dropped. The loggers write 0 for a missing
    speed accuracy, and a 0 bearing at zero speed when the fix carries none."""
    rows = []
    seen = set()
    for f in sorted(records, key=lambda r: int(float(r[8]))):
        ts = int(float(f[8]))
        if ts in seen:
            continue
        seen.add(ts)
        no_bearing = float(f[7] or 0) == 0.0 and float(f[5] or 0) == 0.0
        rows.append(
            [str(ts), f[2], f[3], optional(f[4]), optional(f[6], True), optional(f[5]), optional(f[9], True), "" if no_bearing else f[7], provider]
        )
    return rows


def nmea_degrees(value: str, hemisphere: str) -> float:
    dot = value.index(".")
    degrees = float(value[: dot - 2]) + float(value[dot - 2 :]) / 60.0
    return -degrees if hemisphere in ("S", "W") else degrees


def read_span_nmea(path: Path) -> list[tuple]:
    """NovAtel SPAN NMEA: GGA positions dated by the RMC of the same epoch (UTC)."""
    dates: dict[str, str] = {}
    gga: list[list[str]] = []
    for line in path.read_text(errors="replace").splitlines():
        fields = line.split("*")[0].split(",")
        if fields[0].endswith("RMC") and len(fields) > 9:
            dates[fields[1]] = fields[9]
        elif fields[0].endswith("GGA") and len(fields) > 11 and fields[2]:
            gga.append(fields)
    truth = []
    for fields in gga:
        date, hms = dates.get(fields[1]), fields[1]
        if date:
            seconds = calendar.timegm((2000 + int(date[4:6]), int(date[2:4]), int(date[0:2]), int(hms[0:2]), int(hms[2:4]), 0))
            ts = int(round((seconds + float(hms[4:])) * 1000))
            height = float(fields[9]) + float(fields[11] or 0)
            truth.append((ts, nmea_degrees(fields[2], fields[3]), nmea_degrees(fields[4], fields[5]), height))
    return sorted(truth)


def read_rtklib_pos(paths: list[Path], max_sd: float = 0.1) -> list[tuple]:
    """RTKLIB .pos (GPST): fixed-ambiguity epochs (Q=1) only. The float epochs claim decimetre
    sigmas but zigzag by several metres in the campus canyon, which would score as the phone's
    corners and zigzags; their holes are left as holes (the bench skips what the truth does not cover)."""
    truth = []
    for path in paths:
        for line in path.read_text(errors="replace").splitlines():
            if line.startswith("%") or not line.strip():
                continue
            f = line.split()
            if f[5] != "1" or max(float(f[7]), float(f[8])) > max_sd:
                continue
            seconds = calendar.timegm(tuple(int(v) for v in f[0].split("/")) + tuple(int(float(v)) for v in f[1].split(":")))
            fraction = float(f[1].split(":")[2]) % 1
            ts = int(round((seconds + fraction - LEAP_SECONDS) * 1000))
            truth.append((ts, float(f[2]), float(f[3]), float(f[4])))
    return sorted(set(truth))


def read_grafnav_kmz(path: Path) -> list[tuple]:
    """GrafNav Google Earth export: one placemark per epoch (5 Hz), GPS week and seconds of week;
    epochs with fixed ambiguities and a horizontal sigma under 10 cm."""
    with zipfile.ZipFile(path) as archive:
        kml = archive.read(archive.namelist()[0]).decode(errors="replace")
    pattern = re.compile(
        r"Time:</TD><TD>([\d.]+)</TD><TD>(\d+)</TD>.*?Amb:</TD><TD>(\w+)</TD>.*?SD\(e,n,h\):</TD><TD>([\d.]+)</TD><TD>([\d.]+)</TD>"
        r".*?<coordinates>([-\d.]+),([-\d.]+),([-\d.]+)</coordinates>",
        re.S,
    )
    truth = []
    for sow, week, ambiguity, sd_east, sd_north, lon, lat, height in pattern.findall(kml):
        if ambiguity == "FIXED" and max(float(sd_east), float(sd_north)) <= 0.1:
            ts = int(round((GPS_EPOCH_UNIX + int(week) * 604_800 + float(sow) - LEAP_SECONDS) * 1000))
            truth.append((ts, float(lat), float(lon), float(height)))
    return sorted(set(truth))


def write_csv(path: Path, header: str, rows: list) -> None:
    path.write_text("\n".join([header] + [",".join(str(v) for v in row) for row in rows]) + "\n")


def build_trace(root: Path, meta: dict, log: Path, truth: list[tuple]) -> dict | None:
    """Writes one trace's CSVs and returns its manifest entry, or None when unusable."""
    by_provider = read_fixes(log)
    flp, gps = by_provider.get("FLP", []), by_provider.get("GPS", [])
    provider, records = ("FLP", flp) if len(flp) >= 0.5 * len(gps) and flp else ("GPS", gps)
    rows = fix_rows(records, provider)
    if truth:
        rows = [r for r in rows if truth[0][0] <= int(r[0]) <= truth[-1][0]]
    if len(rows) < MIN_FIXES:
        print(f"skip {meta['id']}: {len(rows)} {provider} fixes inside the truth span")
        return None
    t0, t1 = int(rows[0][0]) - 5000, int(rows[-1][0]) + 5000
    truth = [t for t in truth if t0 <= t[0] <= t1]
    out = root / "traces" / meta["id"]
    out.mkdir(parents=True, exist_ok=True)
    write_csv(out / "fixes.csv", FIX_HEADER, rows)
    write_csv(out / "truth.csv", "ts_ms,lat,lon,alt", [(t, f"{a:.9f}", f"{b:.9f}", f"{h:.3f}") for t, a, b, h in truth])
    stats = describe(rows, truth)
    entry = {**meta, "provider": provider, "fixes": f"traces/{meta['id']}/fixes.csv", "truth": f"traces/{meta['id']}/truth.csv", **stats}
    if entry["environment"] == "by-speed":
        entry["environment"] = "highway" if stats["highway_share"] >= 0.5 else "suburban"
    return entry


def google_traces(root: Path) -> list[dict]:
    traces = []
    for drive in sorted((root / "raw" / "google-2020").iterdir()):
        for log in sorted(drive.glob("*_GnssLog.fix.txt")):
            phone = log.name.split("_")[0]
            meta = {"id": f"{drive.name}_{phone}", "dataset": "google-2020", "session": drive.name, "phone": phone,
                    "activity": "car", "environment": "by-speed", "carry": "dashboard"}
            traces.append(build_trace(root, meta, log, read_span_nmea(drive / f"SPAN_{phone}_10Hz.nmea")))
    return traces


HERVANTA_ENVIRONMENTS = {"S2_dynamic_campus": "urban", "S3_dynamic_hervanta": "suburban", "S4_dynamic_lake": "forest"}


def hervanta_traces(root: Path) -> list[dict]:
    traces = []
    for scenario, environment in HERVANTA_ENVIRONMENTS.items():
        folder = root / "raw" / "tau-hervanta-2023" / scenario
        truth = read_rtklib_pos(sorted((folder / "reference").glob("*.pos")))
        for log in sorted(folder.glob("log_*.fix.txt")):
            _, phone, stamp = log.name.split(".")[0].split("_")
            meta = {"id": f"hervanta-{scenario.split('_')[0]}-{stamp[:8]}_{phone}", "dataset": "tau-hervanta-2023",
                    "session": f"{scenario}-{stamp[:8]}", "phone": phone, "activity": "walk", "environment": environment,
                    "carry": "hand"}
            traces.append(build_trace(root, meta, log, truth))
    return traces


def nantes_traces(root: Path) -> list[dict]:
    folder = root / "raw" / "uge-nantes-2024" / "S1"
    truth = read_grafnav_kmz(folder / "PPK_expe_AG.GE.kmz")
    traces = []
    for log in sorted(folder.glob("A*/*_Fix.csv")):
        acquisition, phone = log.parent.name, log.name.split("_")[0]
        meta = {"id": f"nantes-S1-{acquisition}_{phone}", "dataset": "uge-nantes-2024", "session": f"S1-{acquisition}",
                "phone": phone, "activity": "walk", "environment": "open-sky", "carry": "hand or pocket"}
        traces.append(build_trace(root, meta, log, truth))
    return traces


def split(traces: list[dict]) -> None:
    """Holdout = about 30 % of the sessions of each (activity, environment) stratum, chosen by a
    stable hash so re-running never reshuffles the sets. Strata holding a single session are pooled
    per activity and split the same way."""
    strata: dict[tuple, set] = {}
    for trace in traces:
        strata.setdefault((trace["activity"], trace["environment"]), set()).add(trace["session"])
    pools: dict[str, set] = {}
    for (activity, _), sessions in list(strata.items()):
        if len(sessions) == 1:
            pools.setdefault(activity, set()).update(sessions)
    groups = [s for s in strata.values() if len(s) > 1] + list(pools.values())
    holdout = set()
    for sessions in groups:
        ordered = sorted(sessions, key=lambda s: hashlib.sha256(s.encode()).hexdigest())
        holdout.update(ordered[: max(1, round(HOLDOUT_SHARE * len(ordered)))] if len(ordered) > 1 else [])
    for trace in traces:
        trace["set"] = "HOLDOUT" if trace["session"] in holdout else "TUNING"


SOURCES = [
    {"dataset": "google-2020", "licence": "CC BY 4.0",
     "name": "Android Raw GNSS Measurement Datasets for Precise Positioning (Fu, Khider, van Diggelen, ION GNSS+ 2020)",
     "origin": "https://www.kaggle.com/datasets/google/android-smartphones-high-accuracy-datasets",
     "mirror": "https://github.com/RoshanBM/GNSS-Multipath-Detection-for-Reliable-Navigation (commit a14f70dc, Git LFS media)"},
    {"dataset": "tau-hervanta-2023", "licence": "CC BY 4.0",
     "name": "Multi-Sensor Dataset From Android Smart Devices (Grenier et al., Tampere University)",
     "origin": "https://zenodo.org/records/8340005"},
    {"dataset": "uge-nantes-2024", "licence": "CC BY 4.0",
     "name": "Multi-Sensor Dataset in outdoor and indoor environment from Android Smart Devices and ULISS",
     "origin": "https://zenodo.org/records/12566912"},
]


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", default="/home/ubuntu/data/gnss-datasets")
    root = Path(parser.parse_args().root)
    traces = [t for t in google_traces(root) + hervanta_traces(root) + nantes_traces(root) if t]
    split(traces)
    for t in traces:
        print(f"{t['set']:7} {t['id']:40} {t['activity']:4} {t['environment']:8} {t['provider']} {t['n_fixes']:5} fixes "
              f"{t['length_km']:6.2f} km raw p50 {t['raw_err_p50_m']} m p95 {t['raw_err_p95_m']} m matched {t['matched_share']}")
    manifest = {"version": 1, "sources": SOURCES, "traces": traces}
    (root / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(f"{len(traces)} traces, holdout {sum(t['set'] == 'HOLDOUT' for t in traces)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
