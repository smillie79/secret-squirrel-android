#!/usr/bin/env python3
"""Generate THIRD-PARTY-NOTICES.md for the spike's Rust dependencies + JNA.

Sources:
  * cargo tree normal dependency graph at Cargo.lock (OpenMLS/UniFFI spike)
  * license files shipped inside Cargo registry crate sources
  * upstream repository license files for crates that omit LICENSE files
  * JNA 5.19.1 license from the upstream GitHub tag (Android harness only)

The generated notices file is committed; this script is reproducible with
network access for the handful of upstream fallback license URLs.
"""

from __future__ import annotations

import glob
import hashlib
import json
import os
import re
import subprocess
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RUST_DIR = ROOT / "rust"
OUT = ROOT / "THIRD-PARTY-NOTICES.md"
CARGO = os.environ.get("CARGO", "cargo")

FALLBACK_URLS = {
    "openmls": "https://raw.githubusercontent.com/openmls/openmls/openmls-v0.10.0/LICENSE",
    "openmls_serialization_helpers": "https://raw.githubusercontent.com/openmls/openmls/openmls-v0.10.0/LICENSE",
    "uniffi": "https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/LICENSE",
    "hax-lib": "https://raw.githubusercontent.com/hacspec/hax/main/LICENSE",
    "hax-lib-macros": "https://raw.githubusercontent.com/hacspec/hax/main/LICENSE",
    "libcrux": "https://raw.githubusercontent.com/cryspen/libcrux/main/LICENSE",
    "libcrux-intrinsics": "https://raw.githubusercontent.com/cryspen/libcrux/main/LICENSE",
    "libcrux-platform": "https://raw.githubusercontent.com/cryspen/libcrux/main/LICENSE",
    "libcrux-secrets": "https://raw.githubusercontent.com/cryspen/libcrux/main/LICENSE",
    "libcrux-sha3": "https://raw.githubusercontent.com/cryspen/libcrux/main/LICENSE",
    "libcrux-traits": "https://raw.githubusercontent.com/cryspen/libcrux/main/LICENSE",
    # hpke-rs is MPL-2.0; use the standard MPL-2.0 text (same as UniFFI's LICENSE).
    "hpke-rs": "https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/LICENSE",
    "hpke-rs-crypto": "https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/LICENSE",
    "hpke-rs-rust-crypto": "https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/LICENSE",
}
JNA_URL = "https://raw.githubusercontent.com/java-native-access/jna/5.19.1/LICENSE"
JNA_SOURCE = "https://central.sonatype.com/artifact/net.java.dev.jna/jna/5.19.1"


def cargo_env() -> dict[str, str]:
    env = os.environ.copy()
    cargo_bin = Path.home() / ".cargo" / "bin"
    if cargo_bin.is_dir():
        env["PATH"] = f"{cargo_bin}{os.pathsep}{env.get('PATH', '')}"
    return env


def run_cargo(*args: str) -> str:
    return subprocess.check_output(
        [CARGO, *args], cwd=RUST_DIR, env=cargo_env(), text=True, stderr=subprocess.DEVNULL
    )


def normalize_text(raw: bytes) -> str:
    text = raw.decode("utf-8", "replace").replace("\r\n", "\n").replace("\r", "\n")
    return text.strip() + "\n"


def fetch_text(url: str) -> str:
    req = urllib.request.Request(url, headers={"User-Agent": "secret-squirrel-notices/1.0"})
    with urllib.request.urlopen(req, timeout=30) as response:
        return normalize_text(response.read())


def parse_cargo_tree() -> dict[tuple[str, str], str]:
    output = run_cargo(
        "tree", "--edges", "normal", "--prefix", "none", "--format", "{p} | {l}"
    )
    packages: dict[tuple[str, str], str] = {}
    for raw in output.splitlines():
        line = raw.strip()
        if " | " not in line:
            continue
        left, license_expr = line.rsplit(" | ", 1)
        left = left.replace(" (*)", "").split(" (proc-macro)")[0].strip()
        license_expr = license_expr.replace(" (*)", "").strip()
        if " v" not in left:
            continue
        name, version = left.rsplit(" v", 1)
        if name == "ss_mls":
            continue
        packages[(name, version)] = license_expr
    return packages


def license_files_for(name: str, version: str, roots: list[str]) -> list[tuple[str, str]]:
    found: list[tuple[str, str]] = []
    for root in roots:
        directory = Path(root) / f"{name}-{version}"
        if not directory.is_dir():
            continue
        for filename in sorted(os.listdir(directory)):
            if re.match(r"^(LICENSE|LICENCE|COPYING|NOTICE)", filename, re.I):
                path = directory / filename
                if path.is_file():
                    found.append((filename, normalize_text(path.read_bytes())))
    return found


def main() -> int:
    packages = parse_cargo_tree()
    metadata = json.loads(run_cargo("metadata", "--format-version", "1"))
    meta_by_name = {(p["name"], p["version"]): p for p in metadata["packages"]}
    registry_roots = glob.glob(str(Path.home() / ".cargo" / "registry" / "src" / "*"))

    text_by_hash: dict[str, dict[str, str]] = {}
    entries: list[dict[str, object]] = []

    def register_text(label: str, text: str) -> str:
        digest = hashlib.sha256(text.encode("utf-8")).hexdigest()
        if digest not in text_by_hash:
            text_by_hash[digest] = {"label": label, "text": text, "count": 0}
        text_by_hash[digest]["count"] += 1
        return digest

    fallback_cache: dict[str, str] = {}
    missing_fallbacks: list[str] = []

    for (name, version), license_expr in sorted(
        packages.items(), key=lambda item: (item[0][0].lower(), item[0][1])
    ):
        files = license_files_for(name, version, registry_roots)
        notes = ""
        if not files:
            fallback_url = FALLBACK_URLS.get(name)
            if fallback_url is None:
                for prefix in ("openmls", "uniffi", "hpke-rs", "hax-lib", "libcrux"):
                    if name.startswith(prefix):
                        fallback_url = FALLBACK_URLS[prefix]
                        break
            if fallback_url is None:
                missing_fallbacks.append(f"{name} {version}")
                fallback_url = FALLBACK_URLS["uniffi"]
                notes = "No bundled license file; upstream license text not resolved."
            if fallback_url not in fallback_cache:
                fallback_cache[fallback_url] = fetch_text(fallback_url)
            if name.startswith("hpke-rs"):
                label = "MPL-2.0 standard license text (via UniFFI LICENSE)"
                files = [(label, fallback_cache[fallback_url])]
                if not notes:
                    notes = (
                        "License file not bundled in the crate; standard MPL-2.0 "
                        "license text used (https://www.mozilla.org/MPL/2.0/)."
                    )
            else:
                files = [(f"UPSTREAM LICENSE ({fallback_url})", fallback_cache[fallback_url])]
                if not notes:
                    notes = (
                        "License file not bundled in the crate; upstream repository "
                        "license used."
                    )
        text_ids = [register_text(label, text) for label, text in files]
        pkg_meta = meta_by_name.get((name, version), {})
        source = (
            pkg_meta.get("repository")
            or pkg_meta.get("homepage")
            or f"https://crates.io/crates/{name}/{version}"
        )
        entries.append(
            {
                "name": name,
                "version": version,
                "license": license_expr,
                "source": source,
                "texts": text_ids,
                "notes": notes,
            }
        )

    jna_text = fetch_text(JNA_URL)
    jna_id = register_text(f"JNA 5.19.1 LICENSE ({JNA_URL})", jna_text)
    entries.append(
        {
            "name": "JNA (Android harness only)",
            "version": "5.19.1",
            "license": "LGPL-2.1-or-later OR Apache-2.0 (Apache-2.0 elected)",
            "source": JNA_SOURCE,
            "texts": [jna_id],
            "notes": "Dual-licensed by JNA; this project elects Apache-2.0.",
        }
    )

    # Order unique texts by first appearance in the package index.
    ordered_hashes: list[str] = []
    for entry in entries:
        for digest in entry["texts"]:  # type: ignore[union-attr]
            if digest not in ordered_hashes:
                ordered_hashes.append(digest)
    id_by_hash = {digest: f"L{index:03d}" for index, digest in enumerate(ordered_hashes, 1)}

    lines: list[str] = []
    lines.append("# Third-party notices — Secret Squirrel OpenMLS evaluation spike")
    lines.append("")
    lines.append("**Scope:** `spike/openmls/` evaluation dependencies only; not yet a shipped")
    lines.append("application notice file. OpenMLS 0.10.0 (MIT), UniFFI 0.33.0 and the")
    lines.append("OpenMLS HPKE layer `hpke-rs` (MPL-2.0) are included, together with the")
    lines.append("transitive Rust dependencies resolved in `spike/openmls/rust/Cargo.lock`.")
    lines.append("")
    lines.append("**Release-owner decision (2026-12-22):** MPL-2.0 accepted for the OpenMLS")
    lines.append("evaluation/development integration, subject to retaining this notice; JNA")
    lines.append("Apache-2.0 licence elected. The generated Kotlin binding (`ss_mls.kt`) is")
    lines.append("generated by UniFFI and covered by the UniFFI MPL-2.0 notice below when")
    lines.append("present.")
    lines.append("")
    lines.append(
        f"Index: **{len(entries)} entries** (Rust crates + JNA), **{len(ordered_hashes)} unique license texts**."
    )
    if missing_fallbacks:
        lines.append("")
        lines.append(
            "**Unresolved fallback licenses:** " + ", ".join(sorted(missing_fallbacks))
        )
    lines.append("")
    lines.append("## Package index")
    lines.append("")
    for entry in entries:
        text_refs = ", ".join(id_by_hash[h] for h in entry["texts"])  # type: ignore[union-attr]
        lines.append(f"### {entry['name']} {entry['version']}")
        lines.append("")
        lines.append(f"- SPDX: `{entry['license']}`")
        lines.append(f"- Source: {entry['source']}")
        lines.append(f"- License text: {text_refs}")
        if entry["notes"]:
            lines.append(f"- Note: {entry['notes']}")
        lines.append("")
    lines.append("## License texts")
    lines.append("")
    for digest in ordered_hashes:
        info = text_by_hash[digest]
        lines.append(f"### {id_by_hash[digest]} — {info['label']}")
        lines.append("")
        lines.append("```text")
        lines.append(info["text"].rstrip("\n"))
        lines.append("```")
        lines.append("")

    OUT.write_text("\n".join(lines).rstrip() + "\n", encoding="utf-8")
    print(
        f"wrote {OUT} ({OUT.stat().st_size} bytes): {len(entries)} entries, "
        f"{len(ordered_hashes)} unique license texts"
    )
    if missing_fallbacks:
        print("unresolved fallbacks:", ", ".join(missing_fallbacks), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
