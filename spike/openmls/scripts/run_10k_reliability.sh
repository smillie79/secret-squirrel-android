#!/usr/bin/env bash
# Run the host-side 10,000-message OpenMLS reliability assessment.
# Usage: scripts/run_10k_reliability.sh [evidence.json]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${1:-$ROOT/evidence/host-10k-reliability.json}"

if [[ -d "$HOME/.cargo/bin" ]]; then
  PATH="$HOME/.cargo/bin:$PATH"
  export PATH
fi

cd "$ROOT/rust"
cargo run --release --quiet --bin ss_mls_stress > "$OUT"

python3 - "$OUT" <<'PY'
import json
import sys
from pathlib import Path

path = Path(sys.argv[1])
evidence = json.loads(path.read_text(encoding="utf-8"))
checks = {
    "result": evidence.get("result") == "PASS",
    "sent": evidence.get("messages_sent") == evidence.get("target_messages") == 10000,
    "matched": evidence.get("messages_decrypted_matched") == 10000,
    "zero_failures": evidence.get("failures") == 0,
}
samples = evidence.get("rejection_samples", {})
checks["replay_rejected"] = samples.get("replay_checks") == samples.get("replay_rejected")
checks["tamper_rejected"] = samples.get("tamper_checks") == samples.get("tamper_rejected")
checks["state_preserved"] = evidence.get("state_preserved") is True
if not all(checks.values()):
    raise SystemExit(f"10k reliability FAILED: {checks}")
print(
    f"10k reliability: PASS ({evidence['messages_decrypted_matched']}/{evidence['target_messages']} matched, "
    f"0 failures, {evidence['elapsed_ms']} ms, {evidence['messages_per_second']} msg/s) -> {path}"
)
PY
