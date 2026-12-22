#!/usr/bin/env python3
"""Architecture/modularity gate for Secret Squirrel.

Reports current component layout and Kotlin file line counts, enforces the hard
regression budgets, and reports progress toward the 0.2.9 MainActivity target.
No files are modified.
"""
from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PKG_DIR = ROOT / "app/src/main/java/au/com/whiterabbit/secretsquirrels"
MAIN = PKG_DIR / "MainActivity.kt"
CONFIG = ROOT / "engineering/loops.json"
CRYPTO_RE = re.compile(
    r"\b(?:KeyStore|Cipher|MessageDigest|Mac|Signature|KeyPairGenerator)\.getInstance\b"
    r"|\bSecureRandom\s*\("
)
COMPONENTS = [
    "identity", "authentication", "vault", "contacts", "discovery", "messaging",
    "transport", "attachments", "notifications", "calling", "privacy", "security",
    "deletion", "ui",
]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--strict", action="store_true", help="fail if 0.2.9 end-state targets are not met")
    ap.add_argument("--json", action="store_true", help="print JSON only")
    args = ap.parse_args()

    config = json.loads(CONFIG.read_text())["architecture"]
    hard_max_main = int(config["main_activity_hard_max_lines"])
    target_main = int(config["main_activity_target_lines"])
    max_other = int(config["max_other_file_lines"])

    files = []
    for path in sorted(PKG_DIR.rglob("*.kt")):
        lines = len(path.read_text(encoding="utf-8").splitlines())
        files.append((lines, path.relative_to(PKG_DIR).as_posix()))
    main_lines = len(MAIN.read_text(encoding="utf-8").splitlines()) if MAIN.exists() else 0
    crypto_calls = sorted(set(m.group(0) for m in CRYPTO_RE.finditer(MAIN.read_text(encoding="utf-8")))) if MAIN.exists() else []

    other_over = [(n, p) for n, p in files if p != "MainActivity.kt" and n > max_other]
    present_components = [c for c in COMPONENTS if (PKG_DIR / c).is_dir()]
    missing_components = [c for c in COMPONENTS if c not in present_components]

    commit = subprocess.run(
        ["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, text=True, capture_output=True
    ).stdout.strip() or "unknown"
    dirty = bool(subprocess.run(
        ["git", "status", "--porcelain"], cwd=ROOT, text=True, capture_output=True
    ).stdout.strip())

    failures = []
    if main_lines > hard_max_main:
        failures.append(f"MainActivity.kt {main_lines} lines exceeds hard regression budget {hard_max_main}")
    if other_over:
        failures.append(
            "files exceed max other-file budget "
            f"{max_other}: " + ", ".join(f"{p}={n}" for n, p in other_over)
        )
    if crypto_calls:
        failures.append("direct crypto primitive calls in MainActivity.kt: " + ", ".join(crypto_calls))
    if args.strict:
        if main_lines > target_main:
            failures.append(f"MainActivity.kt {main_lines} lines exceeds 0.2.9 target {target_main}")
        if missing_components:
            failures.append("missing component areas: " + ", ".join(missing_components))

    report = {
        "schema": "secret-squirrel-architecture-report-v1",
        "commit": commit,
        "dirty": dirty,
        "main_activity_lines": main_lines,
        "main_activity_target_lines": target_main,
        "main_activity_hard_max_lines": hard_max_main,
        "max_other_file_lines": max_other,
        "largest_files": [{"file": p, "lines": n} for n, p in sorted(files, reverse=True)[:8]],
        "other_files_over_budget": [{"file": p, "lines": n} for n, p in other_over],
        "crypto_calls_in_main_activity": crypto_calls,
        "components_present": present_components,
        "components_missing": missing_components,
        "status": "PASS" if not failures else "FAIL",
        "failures": failures,
    }
    if args.json:
        print(json.dumps(report, indent=2))
    else:
        print(f"MainActivity.kt: {main_lines} lines (target {target_main}, hard budget {hard_max_main})")
        print(f"Largest Kotlin files: " + ", ".join(f"{p}={n}" for n, p in sorted(files, reverse=True)[:5]))
        print(f"Direct crypto calls in MainActivity: {len(crypto_calls)}")
        print(f"Component areas present: {len(present_components)}/{len(COMPONENTS)}; missing: {', '.join(missing_components) or 'none'}")
        print(f"Architecture gate: {report['status']}")
        for failure in failures:
            print("FAIL:", failure)
    return 0 if not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
