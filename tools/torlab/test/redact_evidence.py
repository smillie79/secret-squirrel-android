"""Build redacted per-commit test evidence from JUnit XML and safe marker JSON."""
import argparse, json, re, sys, xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path

SAFE_KEY_RE = re.compile(r"^[a-z0-9_]+$")
SAFE_STRING_RE = re.compile(r"^[A-Za-z0-9_./+:=\-\[\] ,]*$")
ALLOWED_EXTRA_KEYS = {
    "check", "result", "file", "sha256", "package", "version_name",
    "launchable_activities", "native_dev_libs", "has_mlsdev_dex", "has_offline_dex",
    "has_compact_trial_dex", "has_readiness_dex", "failures",
    "permissions", "manifest_has_assist_activity", "has_assist_dex",
    "manifest_has_transparency_activity", "has_transparency_dex",
    "has_wearable_dex", "has_alone_dex", "has_intl_dex",
    "notes", "scenario", "cycles",
}


def sanitize(value):
    if value is None or isinstance(value, (bool, int, float)):
        return value
    if isinstance(value, str):
        if len(value) <= 240 and SAFE_STRING_RE.fullmatch(value):
            return value
        return "[redacted]"
    if isinstance(value, list):
        return [sanitize(v) for v in value[:100]]
    if isinstance(value, dict):
        return {
            k: sanitize(v) for k, v in value.items()
            if isinstance(k, str) and SAFE_KEY_RE.fullmatch(k) and k in ALLOWED_EXTRA_KEYS
        }
    return "[redacted]"


def parse_junit(path):
    try:
        root = ET.parse(path).getroot()
    except Exception:
        return {"source": sanitize(path.name), "error": "unparseable XML", "cases": []}
    suite = root if root.tag == "testsuite" else root.find("testsuite")
    if suite is None:
        suite = root
    cases = []
    for tc in root.iter("testcase"):
        failure = tc.find("failure") is not None or tc.find("error") is not None
        skipped = tc.find("skipped") is not None
        cases.append({
            "name": sanitize(tc.attrib.get("name", "")) or "[redacted]",
            "classname": sanitize(tc.attrib.get("classname", "")) or "[redacted]",
            "time": sanitize(tc.attrib.get("time", "")),
            "status": "failed" if failure else ("skipped" if skipped else "passed"),
        })
    return {
        "source": sanitize(path.name),
        "suite": sanitize(suite.attrib.get("name", "")) or "[redacted]",
        "tests": int(suite.attrib.get("tests", len(cases)) or 0),
        "failures": int(suite.attrib.get("failures", 0) or 0),
        "errors": int(suite.attrib.get("errors", 0) or 0),
        "skipped": int(suite.attrib.get("skipped", 0) or 0),
        "time": sanitize(suite.attrib.get("time", "")),
        "cases": cases,
    }


def load_extras(directory):
    records = []
    root = Path(directory)
    if not root.is_dir():
        return records
    for path in sorted(root.glob("*.json")):
        try:
            value = json.loads(path.read_text())
        except Exception:
            records.append({"check": path.stem, "result": "UNPARSEABLE"})
            continue
        sanitized = sanitize(value)
        if isinstance(sanitized, dict):
            sanitized.setdefault("check", path.stem)
            records.append(sanitized)
        else:
            records.append({"check": path.stem, "result": sanitize(sanitized)})
    return records


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True)
    parser.add_argument("--commit", default="unknown")
    parser.add_argument("--branch", default="unknown")
    parser.add_argument("--run-id", default="local")
    parser.add_argument("--xml", action="append", default=[])
    parser.add_argument("--xml-dir", action="append", default=[])
    parser.add_argument("--extra-dir", action="append", default=[])
    args = parser.parse_args()
    xml_paths = [Path(p) for p in args.xml if Path(p).is_file()]
    for directory in args.xml_dir:
        root = Path(directory)
        if root.is_dir():
            xml_paths.extend(sorted(root.glob("TEST-*.xml")))
    seen = set()
    suites = []
    for path in xml_paths:
        key = str(path.resolve())
        if key in seen:
            continue
        seen.add(key)
        suites.append(parse_junit(path))
    extras = []
    for directory in args.extra_dir:
        extras.extend(load_extras(directory))
    total = sum(s.get("tests", 0) for s in suites)
    failures = sum(s.get("failures", 0) + s.get("errors", 0) for s in suites)
    evidence = {
        "schema": "secret-squirrel-torlab-ci-evidence-v1",
        "generated_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "commit": sanitize(args.commit),
        "branch": sanitize(args.branch),
        "run_id": sanitize(args.run_id),
        "checks": extras,
        "instrumentation": suites,
        "summary": {
            "instrumentation_tests": total,
            "instrumentation_failures": failures,
            "instrumentation_status": "PASS" if failures == 0 else "FAIL",
        },
        "redaction": "Only check markers, suite/test names, counts, timings and statuses are retained. No tokens, plaintext, canaries, logs, stack traces or raw test output are included.",
    }
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(evidence, indent=2) + "\n")
    print("REDACTED_EVIDENCE", out, "tests=", total, "failures=", failures)


if __name__ == "__main__":
    main()
