#!/usr/bin/env python3
"""Create the private build configuration for the 0.3.0 Tor secure-text candidate.

The generated file is written to `.torcandidate-local/TorRelayConfig.kt` and is
gitignored. It contains only public Tor endpoint/pin data — never relay tokens.
Refuses to overwrite an existing configuration.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path


def pin(cert_path: str) -> str:
    public_pem = subprocess.check_output(
        ["openssl", "x509", "-in", cert_path, "-pubkey", "-noout"]
    )
    der = subprocess.check_output(
        ["openssl", "pkey", "-pubin", "-outform", "DER"], input=public_pem
    )
    return "sha256/" + base64.b64encode(hashlib.sha256(der).digest()).decode()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", required=True)
    parser.add_argument("--onion-file", required=True)
    parser.add_argument("--cert", required=True)
    parser.add_argument("--backup-cert", required=True)
    parser.add_argument("--socks", type=int, default=9050)
    parser.add_argument("--epoch", type=int, required=True)
    args = parser.parse_args()

    onion = Path(args.onion_file).read_text().strip()
    if not re.fullmatch(r"[a-z2-7]{56}\.onion", onion):
        parser.error("Invalid v3 onion address")
    raw = base64.b32decode(onion[:56].upper())
    if raw[-1] != 3 or raw[32:34] != hashlib.sha3_256(
        b".onion checksum" + raw[:32] + b"\x03"
    ).digest()[:2]:
        parser.error("Bad onion checksum")
    if not re.fullmatch(
        r"(?:[a-z0-9][a-z0-9-]{0,61}[a-z0-9]?\.)+[a-z]{2,63}", args.host
    ) or args.host.endswith(".onion"):
        parser.error("Invalid relay TLS hostname")
    if not 0 < args.socks <= 65535:
        parser.error("Invalid SOCKS port")
    if not 0 < args.epoch <= 2**53:
        parser.error("Invalid transport epoch")
    primary = pin(args.cert)
    backup = pin(args.backup_cert)
    if primary == backup:
        parser.error("Use a separate backup certificate key")

    root = Path(__file__).resolve().parents[2]
    out_dir = root / ".torcandidate-local"
    out_dir.mkdir(exist_ok=True)
    target = out_dir / "TorRelayConfig.kt"
    if target.exists():
        parser.error(f"Refusing to overwrite {target}")
    cfg = {
        "host": args.host,
        "onion": onion,
        "socks": args.socks,
        "pin": primary,
        "backup": backup,
        "epoch": args.epoch,
    }
    os.umask(0o077)
    with target.open("x") as handle:
        handle.write("package au.com.whiterabbit.secretsquirrels.transport.tor\n")
        handle.write("internal object TorRelayConfig {\n")
        for key, value in cfg.items():
            suffix = "L" if key == "epoch" else ""
            handle.write(f"    const val {key.upper()} = {json.dumps(value)}{suffix}\n")
        handle.write("}\n")
    print(f"wrote {target} (public Tor endpoint/pin configuration only)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
