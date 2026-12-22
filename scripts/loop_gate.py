#!/usr/bin/env python3
"""Run the 16-loop engineering gates defined in engineering/loops.json.

Active loops execute their configured checks; planned loops report PLANNED; loops
with no automated check report MANUAL_REQUIRED. Exit code is non-zero only when a
selected active check fails (or a selected manual/planned gate is required under
--strict). No secrets are read; build commands are executed from the repository root.
"""
from __future__ import annotations

import argparse
import json
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CONFIG = ROOT / "engineering/loops.json"


def git(*args: str) -> str:
    proc = subprocess.run(["git", *args], cwd=ROOT, text=True, capture_output=True)
    return proc.stdout.strip() if proc.returncode == 0 else ""


def run_checks(loop: dict, timeout_s: int) -> tuple[str, list[dict]]:
    if loop.get("status") == "planned":
        return "PLANNED", []
    checks = loop.get("checks", [])
    if not checks:
        return "MANUAL_REQUIRED", []
    results = []
    failed = False
    skipped = False
    for check in checks:
        name = check["name"]
        cwd = (ROOT / check.get("cwd", ".")).resolve()
        missing = check.get("skip_if_missing")
        if missing:
            missing_path = (ROOT / missing).resolve()
            if not missing_path.exists():
                results.append({"name": name, "status": "SKIPPED", "reason": f"missing {missing}"})
                skipped = True
                continue
        command = check["command"]
        try:
            proc = subprocess.run(
                command, cwd=cwd, text=True, capture_output=True, timeout=timeout_s
            )
            status = "PASS" if proc.returncode == 0 else "FAIL"
            if proc.returncode != 0:
                failed = True
            results.append({
                "name": name,
                "command": command,
                "returncode": proc.returncode,
                "status": status,
                "stdout_tail": proc.stdout[-2000:],
                "stderr_tail": proc.stderr[-2000:],
            })
        except Exception as exc:  # missing binary/timeout is a real gate failure
            failed = True
            results.append({"name": name, "command": command, "status": "FAIL", "error": str(exc)})
    if failed:
        return "FAIL", results
    if skipped and all(r["status"] == "SKIPPED" for r in results):
        return "SKIPPED", results
    return "PASS", results


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--loop", action="append", default=[], help="loop id(s), comma-separated; default all")
    ap.add_argument("--stage", help="only loops tagged for this stage or 'all'")
    ap.add_argument("--all", action="store_true", help="select all loops")
    ap.add_argument("--strict", action="store_true", help="treat PLANNED/MANUAL_REQUIRED/SKIPPED as failure")
    ap.add_argument("--list", action="store_true", help="list loops and exit")
    ap.add_argument("--timeout", type=int, default=1200, help="per-check timeout seconds")
    ap.add_argument("--json-out", type=Path)
    args = ap.parse_args()

    config = json.loads(CONFIG.read_text(encoding="utf-8"))
    loops = config["loops"]
    if args.list:
        for loop in loops:
            print(f"{loop['id']}  {loop['status']:<14} {loop['name']}  ({loop['stage']})")
        return 0

    selected_ids = []
    for value in args.loop:
        selected_ids.extend(x.strip() for x in value.split(",") if x.strip())
    if selected_ids:
        unknown = sorted(set(selected_ids) - {l["id"] for l in loops})
        if unknown:
            print("ERROR: unknown loop id(s): " + ", ".join(unknown), file=sys.stderr)
            return 2
        selected = [l for l in loops if l["id"] in selected_ids]
    elif args.stage:
        selected = [l for l in loops if l["stage"] in (args.stage, "all")]
    else:
        selected = loops

    report = {
        "schema": "secret-squirrel-loop-gate-report-v1",
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "commit": git("rev-parse", "HEAD") or "unknown",
        "dirty": bool(git("status", "--porcelain")),
        "selected": [l["id"] for l in selected],
        "results": [],
    }
    exit_code = 0
    for loop in selected:
        status, check_results = run_checks(loop, args.timeout)
        report["results"].append({
            "id": loop["id"],
            "name": loop["name"],
            "stage": loop["stage"],
            "status": status,
            "checks": check_results,
            "manual_acceptance": loop.get("manual_acceptance", []),
        })
        print(f"{loop['id']} {loop['name']}: {status}")
        if status == "FAIL":
            exit_code = 1
            for result in check_results:
                if result["status"] == "FAIL":
                    detail = result.get("error") or result.get("stderr_tail") or result.get("stdout_tail") or ""
                    print(f"   FAIL {result['name']}: {detail[-400:]}")
        elif status in ("PLANNED", "MANUAL_REQUIRED", "SKIPPED"):
            if args.strict:
                exit_code = 1
    counts = {}
    for item in report["results"]:
        counts[item["status"]] = counts.get(item["status"], 0) + 1
    report["counts"] = counts
    if args.json_out:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("Loop gate summary:", ", ".join(f"{k}={v}" for k, v in sorted(counts.items())))
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
