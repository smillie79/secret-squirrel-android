#!/usr/bin/env python3
"""Verify the built 0.5.3 production messaging APK identity and included native libraries."""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import zipfile
from pathlib import Path


def find_aapt2() -> str:
    home = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "")
    versions = sorted((home / "build-tools").glob("*"))
    for version in reversed(versions):
        candidate = version / "aapt2"
        if candidate.is_file():
            return str(candidate)
    found = subprocess.run(["which", "aapt2"], text=True, capture_output=True)
    if found.returncode == 0 and found.stdout.strip():
        return found.stdout.strip()
    raise SystemExit("aapt2 not found")


WEBRTC_LIBRARY = "libjingle_peerconnection_so.so"


def missing_call_classes(dex: bytes, libraries: list[bytes]) -> list[str]:
    """Classes the calling library looks up by name that are not in the app.

    A lookup that finds nothing stops the whole app when a call starts, and only in the
    shrunk release build, so it is checked here against the names inside the library itself.
    """
    if not libraries:
        return [WEBRTC_LIBRARY]
    wanted = {name for library in libraries for name in re.findall(rb"org/jni_zero/\w+", library)}
    missing = sorted(name.decode() for name in wanted if b"L" + name + b";" not in dex)
    if not missing and b"Lorg/jni_zero/" not in dex:
        missing.append("org/jni_zero")
    return missing


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", required=True)
    parser.add_argument("--mode", choices=["candidate", "play-internal", "default"], required=True)
    args = parser.parse_args()
    apk = Path(args.apk)
    if not apk.is_file():
        print(f"APK not found: {apk}", file=sys.stderr)
        return 2
    badging = subprocess.check_output(
        [find_aapt2(), "dump", "badging", str(apk)], text=True
    )
    package_match = re.search(
        r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging
    )
    if not package_match:
        print("Could not parse APK package metadata", file=sys.stderr)
        return 2
    package, version_code_text, version_name = package_match.groups()
    version_code = int(version_code_text)
    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
    native = sorted(name for name in names if name.startswith("lib/") and name.endswith(".so"))
    result = {
        "apk": str(apk),
        "package": package,
        "version_code": version_code,
        "version_name": version_name,
        "native_libs": native,
    }
    failures = []
    if args.mode in ("candidate", "play-internal"):
        expected_package = (
            "au.com.whiterabbit.secretsquirrels.candidate"
            if args.mode == "candidate"
            else "au.com.whiterabbit.secretsquirrels"
        )
        expected_version = "0.5.3-candidate" if args.mode == "candidate" else "0.5.3"
        if package != expected_package:
            failures.append("unexpected candidate package id")
        if version_code != 39 or version_name != expected_version:
            failures.append("unexpected candidate version identity")
        for required in (
            "lib/arm64-v8a/libss_mls.so",
            "lib/x86_64/libss_mls.so",
            "lib/arm64-v8a/libjnidispatch.so",
            "lib/x86_64/libjnidispatch.so",
        ):
            if required not in names:
                failures.append(f"missing native library {required}")
        # The embedded-Tor implementation is loaded by class name via TopSecretBridge
        # reflection. If R8 renames or removes it the lookup fails and Top Secret would
        # fail open to a direct connection (found in the 0.5.0 crypto review, 2026-12-28).
        tor_class = b"Lau/com/whiterabbit/secretsquirrels/transport/topsecret/TopSecretTor;"
        dex_blob = b""
        with zipfile.ZipFile(apk) as archive:
            for dex_name in sorted(n for n in names if n.startswith("classes") and n.endswith(".dex")):
                dex_blob += archive.read(dex_name)
            call_libraries = [archive.read(n) for n in native if n.endswith("/" + WEBRTC_LIBRARY)]
        for name in missing_call_classes(dex_blob, call_libraries):
            failures.append(f"calls would crash: {name} missing or renamed")
        if tor_class not in dex_blob:
            failures.append(
                "Top Secret Tor implementation missing or renamed in dex "
                "(TopSecretBridge reflection would fail open)"
            )
    else:
        if package != "au.com.whiterabbit.secretsquirrels":
            failures.append("unexpected default package id")
        if any("libss_mls.so" in name for name in native):
            failures.append("default build must not include the OpenMLS native library")
    result["failures"] = failures
    result["status"] = "PASS" if not failures else "FAIL"
    import json
    print(json.dumps(result, indent=2))
    return 0 if not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
