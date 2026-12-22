#!/usr/bin/env bash
# Run the host-side OpenMLS spike checks: Rust tests/lint, relay tests, native
# probe, the two-process relay/offline-recovery harness and the 10k reliability
# assessment.
set -euo pipefail

SPIKE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SPIKE_DIR"

echo "== cargo fmt check =="
cargo fmt --manifest-path rust/Cargo.toml -- --check
echo "== cargo clippy =="
cargo clippy --manifest-path rust/Cargo.toml --all-targets -- -D warnings
echo "== cargo test =="
cargo test --manifest-path rust/Cargo.toml
echo "== cargo build release =="
cargo build --manifest-path rust/Cargo.toml --release
echo "== host probe =="
rust/target/release/ss_mls_probe | tee evidence/host-probe.json
echo "== relay tests =="
(cd relay && python3 -m unittest -v test_relay)
echo "== two-process relay/offline-recovery spike =="
python3 scripts/run_relay_spike.py --evidence evidence/relay-spike-host.json
echo "== 10,000-message reliability assessment =="
scripts/run_10k_reliability.sh
