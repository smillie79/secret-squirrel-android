#!/usr/bin/env python3
"""Direct-dependency inventory and OSV vulnerability query for Secret Squirrel.

Parses Maven coordinates declared in app/build.gradle and torcandidate.gradle, queries the OSV API in one
batch, and fails if any known vulnerability is returned. No credentials are read or
written. Use --self-test for offline parser/verdict checks.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GRADLE = ROOT / "app/build.gradle"
PROFILE = ROOT / "tools/torrelay/torcandidate.gradle"
COORD_RE = re.compile(r"['\"]([A-Za-z0-9_.-]+):([A-Za-z0-9_.-]+):([A-Za-z0-9_.+-]+)(?:@aar)?['\"]")
OSV_URL = "https://api.osv.dev/v1/querybatch"


def parse_coordinates(text: str) -> list[dict[str, str]]:
    seen = set()
    out = []
    lines = [line.split("//", 1)[0] for line in text.splitlines()]
    for match in COORD_RE.finditer("\n".join(lines)):
        group, artifact, version = match.groups()
        key = (group, artifact, version)
        if key in seen:
            continue
        seen.add(key)
        out.append({"group": group, "artifact": artifact, "version": version})
    return out


def query_osv(coords: list[dict[str, str]]) -> list[list[dict]]:
    queries = [
        {
            "package": {"ecosystem": "Maven", "name": f"{c['group']}:{c['artifact']}"},
            "version": c["version"],
        }
        for c in coords
    ]
    request = urllib.request.Request(
        OSV_URL,
        data=json.dumps({"queries": queries}).encode("utf-8"),
        headers={"Content-Type": "application/json", "User-Agent": "secret-squirrel-dependency-check/1"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        payload = json.loads(response.read().decode("utf-8"))
    results = payload.get("results", [])
    if len(results) != len(coords):
        raise RuntimeError(f"OSV returned {len(results)} results for {len(coords)} queries")
    return results


def evaluate(coords: list[dict[str, str]], results: list[list[dict]]) -> list[dict]:
    findings = []
    for coord, result in zip(coords, results):
        for vuln in result.get("vulns", []):
            findings.append({
                "coordinate": f"{coord['group']}:{coord['artifact']}:{coord['version']}",
                "id": vuln.get("id", "unknown"),
                "summary": vuln.get("summary", ""),
                "aliases": vuln.get("aliases", []),
            })
    return findings


def self_test() -> int:
    sample = """
    implementation 'androidx.core:core-ktx:1.13.1'
    constraints { implementation('com.google.guava:guava:33.7.2-android') }
    // implementation 'ignore:not-a-real-dep:1.0'
    """
    coords = parse_coordinates(sample)
    expected = [
        {"group": "androidx.core", "artifact": "core-ktx", "version": "1.13.1"},
        {"group": "com.google.guava", "artifact": "guava", "version": "33.7.2-android"},
    ]
    assert coords == expected, (coords, expected)
    findings = evaluate(coords, [{"vulns": []}, {"vulns": [{"id": "TEST-1", "summary": "synthetic"}]}])
    assert len(findings) == 1 and findings[0]["id"] == "TEST-1"
    print("dependency checker self-test passed")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--self-test", action="store_true")
    ap.add_argument("--json-out", type=Path)
    args = ap.parse_args()
    if args.self_test:
        return self_test()
    if not GRADLE.is_file():
        print("ERROR: app/build.gradle not found", file=sys.stderr)
        return 2
    coords = parse_coordinates(GRADLE.read_text(encoding="utf-8") + "\n" + PROFILE.read_text(encoding="utf-8"))
    if not coords:
        print("ERROR: no Maven dependencies parsed", file=sys.stderr)
        return 2
    try:
        results = query_osv(coords)
    except (urllib.error.URLError, TimeoutError, RuntimeError) as exc:
        print(f"ERROR: OSV query failed: {exc}", file=sys.stderr)
        return 2
    findings = evaluate(coords, results)
    report = {
        "schema": "secret-squirrel-dependency-report-v1",
        "ecosystem": "Maven",
        "source": "app/build.gradle and tools/torrelay/torcandidate.gradle",
        "dependencies_checked": len(coords),
        "dependencies": coords,
        "vulnerabilities": findings,
        "status": "PASS" if not findings else "FAIL",
        "note": "Direct declared dependencies only; see release_inventory.py for the resolved graph and Cargo.lock.",
    }
    if args.json_out:
        args.json_out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, indent=2))
    return 0 if not findings else 1


if __name__ == "__main__":
    raise SystemExit(main())
