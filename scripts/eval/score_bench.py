#!/usr/bin/env python3
"""Composite score of a bench run against a baseline run (definition: DOCS/research/tracking-precision-2/bench.md).

Usage: score_bench.py <run dir> <baseline run dir> [<baseline run dir> ...]

Cells are the (set, activity, interval) aggregates of results.json. Each component is the ratio
(value + floor) / (baseline + floor), so 1.0 is the baseline and lower is better; a cell's score is
the weighted mean of its known components, a set's score the mean of its cells. Prints the scores,
the decision score (0.7 TUNING + 0.3 SYNTHETIC when both are present) and every hard-constraint
violation: a moving or spurious gap more than the baseline in a cell, or a TUNING component more
than 5 % worse than the baseline. Since the 3 s cells were added (2026-10-15) it also prints the
composite over the 1 s and 7 s cells alone, the cell set every run before that addition was scored on.
"""
import json
import math
import sys

# metric -> (weight inside the cell score, noise floor added to value and baseline)
COMPONENTS = {
    "cross_p95_m": (0.20, 0.25),
    "corner_mean_m": (0.15, 0.25),
    "corner_p95_m": (0.15, 0.25),
    "zigzag_index_pct": (0.20, 0.10),
    "heading_jitter_rms_deg": (0.15, 0.25),
    "distance_err_mean_abs_pct": (0.15, 0.25),
}
GAP_METRICS = ("moving_gaps", "spurious_breaks")
TOLERANCE = 1.05
DECISION_WEIGHTS = {"TUNING": 0.7, "SYNTHETIC": 0.3}
# The cells' intervals before the 3 s addition of 2026-10-15.
FROZEN_INTERVALS = (1, 7)


def cells(path):
    with open(f"{path}/results.json") as handle:
        results = json.load(handle)
    out = {}
    for row in results["aggregates"]:
        if row["environment"] == "all" and row["activity"] != "all":
            out[(row["set"], row["activity"], row["interval_s"])] = row
    return out


def known(value):
    return isinstance(value, (int, float)) and not math.isnan(value)


def score(run, base):
    scores, violations, ratios = {}, [], {}
    for key, row in sorted(run.items()):
        reference = base.get(key)
        if reference is None:
            continue
        total = weights = 0.0
        for metric, (weight, floor) in COMPONENTS.items():
            value, baseline = row.get(metric), reference.get(metric)
            if not (known(value) and known(baseline)):
                continue
            ratio = (value + floor) / (baseline + floor)
            ratios[(key, metric)] = ratio
            total += weight * ratio
            weights += weight
            if key[0] == "TUNING" and ratio > TOLERANCE:
                violations.append(f"{key} {metric}: {baseline:.3f} -> {value:.3f} ({100 * (ratio - 1):+.1f} %)")
        for metric in GAP_METRICS:
            if row[metric] > reference[metric]:
                violations.append(f"{key} {metric}: {reference[metric]} -> {row[metric]}")
        scores[key] = total / weights if weights else math.nan
    return scores, violations, ratios


def main():
    run = cells(sys.argv[1])
    base = {}
    for path in sys.argv[2:]:
        base.update(cells(path))
    scores, violations, ratios = score(run, base)
    by_set, frozen = {}, {}
    for key, value in scores.items():
        by_set.setdefault(key[0], []).append(value)
        if key[2] in FROZEN_INTERVALS:
            frozen.setdefault(key[0], []).append(value)
    print("| cell | score | " + " | ".join(COMPONENTS) + " |")
    print("|---" * (len(COMPONENTS) + 2) + "|")
    for key, value in scores.items():
        parts = [f"{run[key][m]:.2f} ({ratios[(key, m)]:.3f})" if (key, m) in ratios else "-" for m in COMPONENTS]
        print(f"| {key[0]} {key[1]} {key[2]}s | {value:.4f} | " + " | ".join(parts) + " |")
    set_scores = {name: sum(values) / len(values) for name, values in by_set.items()}
    for name, value in sorted(set_scores.items()):
        print(f"composite {name}: {value:.4f}")
    if all(name in set_scores for name in DECISION_WEIGHTS):
        decision = sum(weight * set_scores[name] for name, weight in DECISION_WEIGHTS.items())
        print(f"composite DECISION: {decision:.4f}")
    if frozen != by_set:
        frozen_scores = {name: sum(values) / len(values) for name, values in frozen.items()}
        for name, value in sorted(frozen_scores.items()):
            print(f"composite {name} (1 s and 7 s cells): {value:.4f}")
        if all(name in frozen_scores for name in DECISION_WEIGHTS):
            decision = sum(weight * frozen_scores[name] for name, weight in DECISION_WEIGHTS.items())
            print(f"composite DECISION (1 s and 7 s cells): {decision:.4f}")
    print("hard constraints: " + ("OK" if not violations else f"{len(violations)} violation(s)"))
    for line in violations:
        print(f"  VIOLATION {line}")


if __name__ == "__main__":
    main()
