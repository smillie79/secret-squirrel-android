#!/usr/bin/env python3
"""Summarise SS_LATENCY logcat lines into per-stage timing statistics."""
import argparse
import json
import math
import sys
from pathlib import Path

MARKER = "SS_LATENCY"
STAGE_ORDER = (
    "local_encrypt_persist",
    "tor_connect",
    "tls_websocket",
    "gateway_processing",
    "gateway_roundtrip",
    "ws_open_total",
    "recipient_decrypt_persist",
    "recipient_retrieval_decrypt_total",
    "receipt_flush_total",
    "receipt_return_fetch",
    "ack_requests_total",
    "local_ack_persist",
    "flush_total",
    "wire_total",
    "op_total",
)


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
    if not isinstance(record, dict) or not isinstance(record.get("ms"), (int, float)):
        return None
    if not isinstance(record.get("stage"), str) or not record["stage"]:
        return None
    return record


def parse_lines(lines):
    records = []
    for line in lines:
        record = parse_line(line)
        if record is not None:
            records.append(record)
    return records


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
        "max_ms": round(max(vals), 3),
    }


def _stage_key(stage):
    try:
        return (STAGE_ORDER.index(stage), stage)
    except ValueError:
        return (len(STAGE_ORDER), stage)


def build_report(records):
    by_stage = {}
    by_group = {}
    for record in records:
        ms = float(record["ms"])
        stage = str(record.get("stage", ""))
        by_stage.setdefault(stage, []).append(ms)
        key = "|".join(str(record.get(name, "")) for name in ("phase", "stage", "op", "route", "role"))
        by_group.setdefault(key, []).append(ms)
    return {
        "records": len(records),
        "stages": {key: summarize(by_stage[key]) for key in sorted(by_stage, key=_stage_key)},
        "groups": {key: summarize(by_group[key]) for key in sorted(by_group)},
    }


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
        print(f"wrote {args.out} ({report['records']} timing records)")
    else:
        print(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
