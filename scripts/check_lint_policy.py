#!/usr/bin/env python3
"""Verify lint report has zero errors and every warning issue id is reviewed in docs/LINT.md."""
from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPORT = ROOT / "app/build/reports/lint-results-debug.txt"
DOC = ROOT / "docs/LINT.md"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", choices=("preview", "production"), default="preview")
    profile = parser.parse_args().profile
    if not REPORT.is_file() or not REPORT.stat().st_size:
        print("ERROR: lint report missing or empty: app/build/reports/lint-results-debug.txt", file=sys.stderr)
        return 2
    text = REPORT.read_text(encoding="utf-8", errors="replace")
    warning_lines = [line for line in text.splitlines() if "Warning:" in line]
    error_lines = [line for line in text.splitlines() if "Error:" in line]
    ids = [re.search(r"\[([A-Za-z0-9_]+)\]\s*$", line) for line in warning_lines]
    issue_ids = sorted({match[1] for match in ids if match})
    doc_text = DOC.read_text(encoding="utf-8") if DOC.is_file() else ""
    reviewed = set(re.findall(r"^### (\w+) — \d+ warnings?\s*$", doc_text, re.M))
    unreviewed = sorted(set(issue_ids) - reviewed)
    counts = re.findall(
        rf"^- {profile.title()}: \*\*0 errors, (\d+) warnings\*\*$", doc_text, re.M
    )
    documented = int(counts[0]) if len(counts) == 1 else None
    failures = []
    if error_lines:
        failures.append(f"{len(error_lines)} lint error(s) present")
    if None in ids:
        failures.append("Cannot identify one or more warning IDs")
    if unreviewed:
        failures.append("unreviewed lint issue id(s): " + ", ".join(unreviewed))
    if documented is None:
        failures.append(f"Expected one {profile} baseline in docs/LINT.md, found {len(counts)}")
    elif documented != len(warning_lines):
        failures.append(f"{profile} expects {documented} warnings, found {len(warning_lines)}")
    summary = re.fullmatch(r"(\d+) errors?, (\d+) warnings?", text.strip().splitlines()[-1] if text.strip() else "")
    if not summary or tuple(map(int, summary.groups())) != (len(error_lines), len(warning_lines)):
        failures.append("Lint summary missing or inconsistent with individual findings")
    for failure in failures:
        print(f"::error::{profile} lint: {failure}", file=sys.stderr)
    by_id = Counter(match[1] if match else "unknown" for match in ids)
    listing = ", ".join(f"{name} {count}" for name, count in sorted(by_id.items()))
    print(f"::notice::{profile} lint counts: {listing or 'none'}", file=sys.stderr)
    report = {
        "profile": profile,
        "schema": "secret-squirrel-lint-policy-report-v1",
        "errors": len(error_lines),
        "warnings": len(warning_lines),
        "issue_ids": issue_ids,
        "issue_counts": dict(sorted(by_id.items())),
        "unreviewed_issue_ids": unreviewed,
        "documented_warning_count": documented,
        "status": "PASS" if not failures else "FAIL",
        "failures": failures,
    }
    print(json.dumps(report, indent=2))
    return 0 if not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
