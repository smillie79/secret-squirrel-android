#!/usr/bin/env python3
"""Verify the built 0.5.8 testing production messaging APK identity and included native libraries."""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import zipfile
import tempfile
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


CALL_ABIS = ("arm64-v8a", "x86_64")
JNI_INIT = b"Lorg/jni_zero/JniInit;"
RTC_LOADER = b"Lorg/webrtc/WebRtcClassLoader;"
RTC_FACTORY = b"Lau/com/whiterabbit/secretsquirrels/transport/secure/calls/WebRtcCalls;"


def read_definitions(lines):
    """Read SDK dexdump's class declarations, ignoring strings and references."""
    declared = set()
    owner = name = signature = None
    startup = factory = False
    for line in lines:
        row = line.lstrip()
        if row.startswith(b"Class descriptor"):
            owner = row.split(b"'")[1]
            declared.add(owner)
            name = signature = None
        elif owner in (JNI_INIT, RTC_FACTORY):
            if row.startswith(b"name "):
                name = row.split(b"'")[1]
                signature = None
            elif row.startswith(b"type "):
                signature = row.split(b"'")[1]
            elif row.startswith(b"access ") and b"STATIC" in row:
                startup |= owner == JNI_INIT and name == b"init" and signature == b"()[Ljava/lang/Object;"
                factory |= owner == RTC_FACTORY and name == b"INSTANCE" and signature == RTC_FACTORY
    return declared, startup, factory


def check_calls(archive, dexdump: Path, bundle=False):
    """Check each ABI and the Java targets in every base-module DEX."""
    prefix = "base/" if bundle else ""
    dex_root = "base/dex/" if bundle else ""
    errors, libraries, declared = [], [], set()
    startup = factory = False
    for abi in CALL_ABIS:
        path = f"{prefix}lib/{abi}/{WEBRTC_LIBRARY}"
        if path not in archive.namelist() or not archive.getinfo(path).file_size:
            errors.append(f"missing or empty {path}")
        else:
            libraries.append(archive.read(path))
    with tempfile.TemporaryDirectory() as folder:
        dex = Path(folder) / "classes.dex"
        for entry in archive.namelist():
            if not re.fullmatch(dex_root + r"classes[0-9]*\.dex", entry):
                continue
            dex.write_bytes(archive.read(entry))
            with tempfile.TemporaryFile() as output:
                subprocess.run([str(dexdump), str(dex)], stdout=output, check=True)
                output.seek(0)
                classes, init, instance = read_definitions(output)
            declared.update(classes)
            startup |= init
            factory |= instance
    for name in missing_call_classes(b"\0".join(declared), libraries):
        errors.append(f"missing call dependency {name}")
    if not startup:
        errors.append("missing static org.jni_zero.JniInit.init() returning Object[]")
    if not factory:
        errors.append("missing static WebRtcCalls.INSTANCE")
    if RTC_LOADER not in declared:
        errors.append("missing org.webrtc.WebRtcClassLoader")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", required=True)
    parser.add_argument("--mode", choices=["candidate", "play-internal", "default"], required=True)
    parser.add_argument("--bundle", type=Path, help="Also check the matching Play bundle for WebRTC")
    args = parser.parse_args()
    if args.bundle and args.mode == "default":
        parser.error("--bundle requires a calling build")
    apk = Path(args.apk)
    if not apk.is_file():
        print(f"APK not found: {apk}", file=sys.stderr)
        return 2
    aapt2 = Path(find_aapt2())
    badging = subprocess.check_output(
        [str(aapt2), "dump", "badging", str(apk)], text=True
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
        expected_version = "0.5.8-candidate" if args.mode == "candidate" else "0.5.8"
        if package != expected_package:
            failures.append("unexpected candidate package id")
        if version_code != 49 or version_name != expected_version:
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
            dexdump = aapt2.with_name("dexdump")
            if not dexdump.is_file():
                raise SystemExit(f"Android SDK dexdump required at {dexdump}")
            failures.extend("APK: " + e for e in check_calls(archive, dexdump))
        if args.bundle:
            result["bundle"] = str(args.bundle)
            with zipfile.ZipFile(args.bundle) as archive:
                failures.extend("AAB: " + e for e in check_calls(archive, dexdump, bundle=True))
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
