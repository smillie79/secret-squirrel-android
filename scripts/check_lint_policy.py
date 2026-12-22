#!/usr/bin/env python3
"""Verify lint report has zero errors and every warning issue id is reviewed in docs/LINT.md."""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPORT = ROOT / "app/build/reports/lint-results-debug.txt"
DOC = ROOT / "docs/LINT.md"


def main() -> int:
    if not REPORT.is_file() or not REPORT.stat().st_size:
        print("ERROR: lint report missing or empty: app/build/reports/lint-results-debug.txt", file=sys.stderr)
        return 2
    text = REPORT.read_text(encoding="utf-8", errors="replace")
    warning_lines = [line for line in text.splitlines() if "Warning:" in line]
    error_lines = [line for line in text.splitlines() if "Error:" in line]
    issue_ids = sorted(set(re.findall(r"\[([A-Za-z0-9_]+)\]\s*$", "\n".join(warning_lines), re.MULTILINE)))
    doc_text = DOC.read_text(encoding="utf-8") if DOC.is_file() else ""
    unreviewed = [issue_id for issue_id in issue_ids if issue_id not in doc_text]
    doc_count_match = re.search(r"\*\*0 errors, (\d+) warnings\*\*", doc_text)
    documented = int(doc_count_match.group(1)) if doc_count_match else None
    failures = []
    if error_lines:
        failures.append(f"{len(error_lines)} lint error(s) present")
    if unreviewed:
        failures.append("unreviewed lint issue id(s): " + ", ".join(unreviewed))
    if documented is None:
        failures.append("docs/LINT.md does not record the 0 errors, N warnings count")
    elif documented != len(warning_lines):
        failures.append(f"docs/LINT.md documents {documented} warnings but report has {len(warning_lines)}")
    report = {
        "schema": "secret-squirrel-lint-policy-report-v1",
        "errors": len(error_lines),
        "warnings": len(warning_lines),
        "issue_ids": issue_ids,
        "unreviewed_issue_ids": unreviewed,
        "documented_warning_count": documented,
        "status": "PASS" if not failures else "FAIL",
        "failures": failures,
    }
    print(json.dumps(report, indent=2))
    return 0 if not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
