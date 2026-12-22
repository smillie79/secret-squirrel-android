#!/usr/bin/env python3
"""Policy gate: E2EE ADR present, licence decision recorded, no home-written messaging protocol."""
from __future__ import annotations

import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ADR = ROOT / "docs/adr/0001-e2ee-protocol-library.md"
SOURCE = ROOT / "app/src/main/java/au/com/whiterabbit/secretsquirrels"
CONFIG = ROOT / "engineering/loops.json"
PROHIBITED_RE = re.compile(
    r"\b(class|object|fun)\s+(DoubleRatchet|PQXDH|X3DH|TripleDh|RatchetingSession|SignalProtocol)\b",
    re.IGNORECASE,
)


def loop04_milestones() -> list[dict]:
    """Read loop 04 milestone status from the single source of truth."""
    if not CONFIG.is_file():
        return []
    try:
        config = json.loads(CONFIG.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return []
    loop = next((item for item in config.get("loops", []) if item.get("id") == "04"), None)
    if not loop:
        return []
    return [
        {
            "id": item.get("id", ""),
            "label": item.get("label", item.get("id", "")),
            "status": item.get("status", "pending"),
        }
        for item in loop.get("milestones", [])
    ]


def main() -> int:
    failures = []
    checks = []
    if not ADR.is_file():
        failures.append("missing docs/adr/0001-e2ee-protocol-library.md")
    else:
        text = ADR.read_text(encoding="utf-8")
        required = ["OpenMLS", "libsignal", "AGPL-3.0", "MIT", "spike"]
        missing = [token for token in required if token not in text]
        if missing:
            failures.append("ADR missing required decision evidence: " + ", ".join(missing))
        checks.append("adr_present")
    matches = []
    if SOURCE.is_dir():
        for path in SOURCE.rglob("*.kt"):
            for m in PROHIBITED_RE.finditer(path.read_text(encoding="utf-8")):
                matches.append(f"{path.relative_to(ROOT)}:{m.group(0)}")
    if matches:
        failures.append("possible home-written E2EE protocol symbol(s): " + ", ".join(matches[:10]))
    checks.append("no_home_written_protocol_symbols")
    print(json.dumps({
        "schema": "secret-squirrel-e2ee-policy-report-v2",
        "scope": "policy_and_adr_only",
        "claim": "ADR and no-home-written-protocol policy verified; not OpenMLS integration, Android ABI or interoperability evidence",
        "checks": checks,
        "status": "PASS" if not failures else "FAIL",
        "failures": failures,
        "adr": str(ADR.relative_to(ROOT)),
        "decision": "OpenMLS (MIT) implementation spike; libsignal requires explicit AGPL-3.0 decision",
        "milestones": loop04_milestones(),
        "note": "A PASS here means the decision and policy check passed. Loop 04 remains PARTIAL until every milestone is complete.",
    }, indent=2))
    return 0 if not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
