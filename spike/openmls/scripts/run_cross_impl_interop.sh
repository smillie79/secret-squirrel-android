#!/usr/bin/env bash
# Run the host-only OpenMLS <-> mls-rs RFC 9420 interoperability check.
# Usage: scripts/run_cross_impl_interop.sh [evidence.json]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${1:-$ROOT/evidence/cross-impl-mls-rs.json}"

if [[ -d "$HOME/.cargo/bin" ]]; then
  PATH="$HOME/.cargo/bin:$PATH"
  export PATH
fi

cd "$ROOT/interop/mls-rs"
cargo run --release --quiet > "$OUT"

python3 - "$OUT" <<'PY'
import json
import sys
from pathlib import Path

path = Path(sys.argv[1])
evidence = json.loads(path.read_text(encoding="utf-8"))
checks = evidence.get("checks", {})
if evidence.get("result") != "PASS" or not checks or not all(checks.values()):
    raise SystemExit(f"cross-implementation interop FAILED: {evidence.get('result')}")
print(f"cross-implementation interop (OpenMLS <-> mls-rs): PASS ({len(checks)}/{len(checks)} checks) -> {path}")
PY
