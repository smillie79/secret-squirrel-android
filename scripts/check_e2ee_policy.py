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
PROHIBITED_RE = re.compile(
    r"\b(class|object|fun)\s+(DoubleRatchet|PQXDH|X3DH|TripleDh|RatchetingSession|SignalProtocol)\b",
    re.IGNORECASE,
)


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
        "schema": "secret-squirrel-e2ee-policy-report-v1",
        "checks": checks,
        "status": "PASS" if not failures else "FAIL",
        "failures": failures,
        "adr": str(ADR.relative_to(ROOT)),
        "decision": "OpenMLS (MIT) implementation spike; libsignal requires explicit AGPL-3.0 decision",
    }, indent=2))
    return 0 if not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
