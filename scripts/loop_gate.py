#!/usr/bin/env python3
"""Run the 16-loop engineering gates defined in engineering/loops.json.

Active loops execute their configured checks; planned loops report PLANNED; loops
with no automated check report MANUAL_REQUIRED. A required skipped check makes the
loop SKIPPED even if another check passed. Checks marked "optional": true may be
skipped without downgrading a loop that has at least one passing required check,
but an optional check that runs and fails still fails the loop. A loop with
milestones reports PARTIAL until every milestone is complete. Exit code is non-zero
only when a selected active check fails (or a selected non-passing gate is required
under --strict). No secrets are read; build commands run from the repository root.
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


def loop_status(results: list[dict]) -> str:
    """Aggregate check results without letting a skipped check hide behind a pass."""
    if any(r["status"] == "FAIL" for r in results):
        return "FAIL"
    required_skipped = any(
        r["status"] == "SKIPPED" and not r.get("optional", False) for r in results
    )
    executed = any(r["status"] != "SKIPPED" for r in results)
    if required_skipped or not executed:
        return "SKIPPED"
    return "PASS"


def rollup_status(check_status: str, milestones: list[dict]) -> str:
    """Apply milestone completion to an already aggregated check status."""
    if check_status != "PASS":
        return check_status
    if milestones and any(m.get("status") != "complete" for m in milestones):
        return "PARTIAL"
    return "PASS"


def normalize_milestones(loop: dict) -> list[dict]:
    milestones = []
    for item in loop.get("milestones", []):
        milestones.append({
            "id": item.get("id", ""),
            "label": item.get("label", item.get("id", "")),
            "status": item.get("status", "pending"),
            "evidence": item.get("evidence", ""),
            "optional": bool(item.get("optional", False)),
        })
    return milestones


def run_checks(loop: dict, timeout_s: int) -> tuple[str, list[dict]]:
    if loop.get("status") == "planned":
        return "PLANNED", []
    checks = loop.get("checks", [])
    if not checks:
        return "MANUAL_REQUIRED", []
    results = []
    for check in checks:
        name = check["name"]
        optional = bool(check.get("optional", False))
        cwd = (ROOT / check.get("cwd", ".")).resolve()
        missing = check.get("skip_if_missing")
        if missing:
            missing_path = (ROOT / missing).resolve()
            if not missing_path.exists():
                results.append({
                    "name": name,
                    "status": "SKIPPED",
                    "reason": f"missing {missing}",
                    "optional": optional,
                })
                continue
        command = check["command"]
        try:
            proc = subprocess.run(
                command, cwd=cwd, text=True, capture_output=True, timeout=timeout_s
            )
            status = "PASS" if proc.returncode == 0 else "FAIL"
            results.append({
                "name": name,
                "command": command,
                "optional": optional,
                "returncode": proc.returncode,
                "status": status,
                "stdout_tail": proc.stdout[-2000:],
                "stderr_tail": proc.stderr[-2000:],
            })
        except Exception as exc:  # missing binary/timeout is a real gate failure
            results.append({
                "name": name,
                "command": command,
                "optional": optional,
                "status": "FAIL",
                "error": str(exc),
            })
    return loop_status(results), results


def self_test() -> int:
    pass_cmd = [sys.executable, "-c", "pass"]
    fail_cmd = [sys.executable, "-c", "raise SystemExit(1)"]
    missing = "engineering/__loop_gate_self_test_missing__.json"
    cases = [
        ("required_pass", [{"name": "a", "command": pass_cmd}], "PASS"),
        (
            "pass_plus_required_skip",
            [
                {"name": "a", "command": pass_cmd},
                {"name": "b", "command": pass_cmd, "skip_if_missing": missing},
            ],
            "SKIPPED",
        ),
        ("required_fail", [{"name": "a", "command": fail_cmd}], "FAIL"),
        (
            "pass_plus_optional_skip",
            [
                {"name": "a", "command": pass_cmd},
                {"name": "b", "command": pass_cmd, "skip_if_missing": missing, "optional": True},
            ],
            "PASS",
        ),
        (
            "all_skipped",
            [
                {"name": "a", "command": pass_cmd, "skip_if_missing": missing},
                {"name": "b", "command": pass_cmd, "skip_if_missing": missing, "optional": True},
            ],
            "SKIPPED",
        ),
        (
            "optional_failure_still_fails",
            [
                {"name": "a", "command": pass_cmd},
                {"name": "b", "command": fail_cmd, "optional": True},
            ],
            "FAIL",
        ),
        (
            "only_optional_skipped",
            [{"name": "a", "command": pass_cmd, "skip_if_missing": missing, "optional": True}],
            "SKIPPED",
        ),
    ]
    failures = []
    for name, checks, expected in cases:
        got, _ = run_checks({"status": "active", "checks": checks}, 30)
        if got != expected:
            failures.append(f"{name}: expected {expected}, got {got}")
    milestone_cases = [
        ("no_milestones", "PASS", [], "PASS"),
        ("all_complete", "PASS", [{"status": "complete"}], "PASS"),
        ("partial", "PASS", [{"status": "complete"}, {"status": "pending"}], "PARTIAL"),
        ("skipped_beats_partial", "SKIPPED", [{"status": "pending"}], "SKIPPED"),
        ("fail_beats_partial", "FAIL", [{"status": "pending"}], "FAIL"),
    ]
    for name, status, milestones, expected in milestone_cases:
        got = rollup_status(status, milestones)
        if got != expected:
            failures.append(f"{name}: expected {expected}, got {got}")
    for failure in failures:
        print("SELF-TEST FAIL:", failure, file=sys.stderr)
    if failures:
        return 1
    print(f"loop_gate self-test: PASS ({len(cases) + len(milestone_cases)} cases)")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--loop", action="append", default=[], help="loop id(s), comma-separated; default all")
    ap.add_argument("--stage", help="only loops tagged for this stage or 'all'")
    ap.add_argument("--all", action="store_true", help="select all loops")
    ap.add_argument("--strict", action="store_true", help="treat PLANNED/MANUAL_REQUIRED/SKIPPED/PARTIAL as failure")
    ap.add_argument("--list", action="store_true", help="list loops and exit")
    ap.add_argument("--self-test", action="store_true", help="run built-in status semantics self-test and exit")
    ap.add_argument("--timeout", type=int, default=1200, help="per-check timeout seconds")
    ap.add_argument("--json-out", type=Path)
    args = ap.parse_args()

    if args.self_test:
        return self_test()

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
        "schema": "secret-squirrel-loop-gate-report-v2",
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "commit": git("rev-parse", "HEAD") or "unknown",
        "dirty": bool(git("status", "--porcelain")),
        "selected": [l["id"] for l in selected],
        "results": [],
    }
    exit_code = 0
    for loop in selected:
        check_status, check_results = run_checks(loop, args.timeout)
        milestones = normalize_milestones(loop)
        status = rollup_status(check_status, milestones)
        entry = {
            "id": loop["id"],
            "name": loop["name"],
            "stage": loop["stage"],
            "status": status,
            "checks_status": check_status,
            "checks": check_results,
            "manual_acceptance": loop.get("manual_acceptance", []),
        }
        if milestones:
            entry["milestones"] = milestones
            entry["milestone_status"] = "complete" if all(
                m["status"] == "complete" for m in milestones
            ) else "incomplete"
        report["results"].append(entry)
        print(f"{loop['id']} {loop['name']}: {status}")
        if milestones:
            print("   milestones: " + ", ".join(
                f"{m['id']}={m['status']}" for m in milestones
            ))
        if status == "FAIL":
            exit_code = 1
            for result in check_results:
                if result["status"] == "FAIL":
                    detail = result.get("error") or result.get("stderr_tail") or result.get("stdout_tail") or ""
                    print(f"   FAIL {result['name']}: {detail[-400:]}")
        elif status in ("PLANNED", "MANUAL_REQUIRED", "SKIPPED", "PARTIAL"):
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
