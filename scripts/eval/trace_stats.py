"""Summary statistics of one converted trace, for the manifest (shared by convert_datasets.py)."""

import math
import statistics

EARTH_RADIUS = 6_371_008.8


def haversine(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * EARTH_RADIUS * math.asin(math.sqrt(a))


def truth_at(truth: list[tuple], ts: int, start: int) -> tuple[int, tuple[float, float] | None]:
    """Linear interpolation of the truth at ts (None across a truth hole longer than 2.5 s);
    returns the index to resume the forward search from."""
    i = start
    while i + 1 < len(truth) and truth[i + 1][0] < ts:
        i += 1
    if i + 1 >= len(truth) or truth[i][0] > ts or truth[i + 1][0] - truth[i][0] > 2500:
        return i, None
    a, b = truth[i], truth[i + 1]
    f = (ts - a[0]) / (b[0] - a[0]) if b[0] != a[0] else 0.0
    return i, (a[1] + f * (b[1] - a[1]), a[2] + f * (b[2] - a[2]))


def percentile(values: list[float], share: float) -> float:
    ordered = sorted(values)
    return ordered[int(share * (len(ordered) - 1))]


def describe(rows: list[list[str]], truth: list[tuple]) -> dict:
    """Fix rate, truth length, raw fix error against the truth, and the share of moving time spent
    above 20 m/s (used to tag a car trace highway or suburban)."""
    errors = []
    index = 0
    for row in rows:
        index, position = truth_at(truth, int(row[0]), index)
        if position:
            errors.append(haversine(float(row[1]), float(row[2]), position[0], position[1]))
    steps = [int(rows[k][0]) - int(rows[k - 1][0]) for k in range(1, len(rows))]
    length, fast, moving, last = 0.0, 0, 0, None
    for sample in truth:
        if last is None or sample[0] - last[0] >= 1000:
            if last is not None:
                step = haversine(last[1], last[2], sample[1], sample[2])
                length += step
                speed = step / ((sample[0] - last[0]) / 1000)
                moving += speed > 1.0
                fast += speed > 20.0
            last = sample
    return {
        "n_fixes": len(rows),
        "duration_s": round((int(rows[-1][0]) - int(rows[0][0])) / 1000),
        "fix_rate_hz": round(1000 / statistics.median(steps), 2),
        "length_km": round(length / 1000, 2),
        "raw_err_p50_m": round(statistics.median(errors), 2) if errors else None,
        "raw_err_p95_m": round(percentile(errors, 0.95), 2) if errors else None,
        "matched_share": round(len(errors) / len(rows), 3),
        "highway_share": round(fast / max(1, moving), 2),
    }
