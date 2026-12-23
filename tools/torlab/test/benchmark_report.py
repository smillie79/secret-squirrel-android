#!/usr/bin/env python3
"""Summarise SS_BENCHMARK logcat records for the persistent transport A/B benchmark."""
import argparse
import json
import math
import sys
from pathlib import Path

MARKER = "SS_BENCHMARK"


def parse_line(line):
    idx = line.find(MARKER)
    if idx < 0:
        return None
    rest = line[idx + len(MARKER):]
    brace = rest.find("{")
    if brace < 0:
        return None
    try:
        record = json.loads(rest[brace:])
    except json.JSONDecodeError:
        return None
    if not isinstance(record, dict):
        return None
    if not isinstance(record.get("ms"), (int, float)):
        return None
    if not isinstance(record.get("config"), str) or not isinstance(record.get("kind"), str):
        return None
    return record


def parse_lines(lines):
    return [r for r in (parse_line(line) for line in lines) if r is not None]


def percentile(values, p):
    if not values:
        return None
    ordered = sorted(values)
    if len(ordered) == 1:
        return ordered[0]
    rank = max(0, min(len(ordered) - 1, math.ceil(p / 100.0 * len(ordered)) - 1))
    return ordered[rank]


def summarize(values):
    vals = [float(v) for v in values]
    if not vals:
        return {"count": 0}
    return {
        "count": len(vals),
        "min_ms": round(min(vals), 3),
        "mean_ms": round(sum(vals) / len(vals), 3),
        "p50_ms": round(percentile(vals, 50), 3),
        "p95_ms": round(percentile(vals, 95), 3),
        "p99_ms": round(percentile(vals, 99), 3),
        "max_ms": round(max(vals), 3),
    }


def build_report(records):
    groups = {}
    failures = {}
    retries = {}
    for record in records:
        key = (str(record["config"]), str(record["kind"]))
        groups.setdefault(key, []).append(float(record["ms"]))
        if record.get("ok") is False:
            failures[key] = failures.get(key, 0) + 1
        retry_count = record.get("retries", 0)
        if isinstance(retry_count, (int, float)):
            retries[key] = retries.get(key, 0) + int(retry_count)
    configs = {}
    for (config, kind), values in sorted(groups.items()):
        summary = summarize(values)
        summary["failures"] = failures.get((config, kind), 0)
        summary["retries"] = retries.get((config, kind), 0)
        configs.setdefault(config, {})[kind] = summary
    comparison = {}
    for kind in ("message", "receipt"):
        persistent = configs.get("persistent", {}).get(kind, {})
        fresh = configs.get("fresh", {}).get(kind, {})
        if persistent.get("p50_ms") and fresh.get("p50_ms"):
            comparison[kind] = {
                "p50_speedup": round(fresh["p50_ms"] / persistent["p50_ms"], 2),
                "p95_speedup": round(fresh["p95_ms"] / persistent["p95_ms"], 2),
                "p99_speedup": round(fresh["p99_ms"] / persistent["p99_ms"], 2),
            }
    return {"records": len(records), "configs": configs, "comparison": comparison}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inputs", nargs="*", help="logcat files (default: stdin)")
    parser.add_argument("--out", help="write JSON report here (default: stdout)")
    args = parser.parse_args()
    lines = []
    if args.inputs:
        for path in args.inputs:
            lines.extend(Path(path).read_text(errors="replace").splitlines())
    else:
        lines = sys.stdin.read().splitlines()
    report = build_report(parse_lines(lines))
    text = json.dumps(report, indent=2)
    if args.out:
        Path(args.out).write_text(text + "\n")
        print(f"wrote {args.out} ({report['records']} benchmark records)")
    else:
        print(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
