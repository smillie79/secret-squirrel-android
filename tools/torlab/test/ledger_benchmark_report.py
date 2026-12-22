#!/usr/bin/env python3
"""Extract ledger benchmark result lines from Gradle connected-test logcat."""
import argparse, json, re, sys
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--logcat-dir", default="app/build/outputs/androidTest-results/connected/debug")
parser.add_argument("--out", required=True)
args = parser.parse_args()

root = Path(args.logcat_dir)
files = sorted(
    root.glob("*/logcat-*MlsDevLedgerBenchmarkInstrumentedTest*.txt"),
    key=lambda p: p.stat().st_mtime,
    reverse=True,
)
if not files:
    print("no benchmark logcat found under " + str(root), file=sys.stderr)
    raise SystemExit(1)
lines = []
marker = "SS_LEDGER_BENCHMARK_RESULT "
for line in files[0].read_text(errors="replace").splitlines():
    idx = line.find(marker)
    if idx >= 0:
        lines.append(json.loads(line[idx + len(marker):]))
expected = [1000, 10000, 50000, 100000]
seen = {item["messages"]: item for item in lines}
if sorted(seen) != expected:
    print("missing benchmark sizes: expected", expected, "got", sorted(seen), file=sys.stderr)
    raise SystemExit(1)
results = [seen[size] for size in expected]
report = {
    "schema": "secret-squirrel-ledger-benchmark-v1",
    "payload_bytes": results[0]["payload_bytes"],
    "envelope_id_chars": 64,
    "sizes": expected,
    "notes": "Whole-file Android Keystore AES-GCM ledger on API 34 emulator. write_save_ms is one append rewriting N+1 records; write_commit_load_plus_save_ms is load(N)+save(N+1); recovery_total_ms is journal.load(N)+ledger.save(N). Heap values are approximate Runtime totals from serialized in-memory JSON; the emulator app heap growth limit is 192 MB.",
    "results": results,
    "source_logcat": files[0].name,
}
out = Path(args.out)
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(json.dumps(report, indent=2) + "\n")
print("Wrote", out, "from", files[0].name)
for r in results:
    print(
        "N=%d load=%.0fms write_save=%.0fms commit=%.0fms recovery=%.0fms peak=%.1fMB amp=%.2fx"
        % (
            r["messages"],
            r["startup_load_ms"],
            r["write_save_ms"],
            r["write_commit_load_plus_save_ms"],
            r["recovery_total_ms"],
            max(r["load_peak_heap_mb"], r["write_peak_heap_mb"], r["recovery_peak_heap_mb"]),
            r["storage_amplification_ledger"],
        )
    )
