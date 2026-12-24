#!/usr/bin/env python3
"""7E.10 engineering gate: every safety/privacy claim must map to implemented
behaviour and a verifiable test.

Checks the Transparency model, short plain-English disclosure limits, installed-build
capability labels, evidence/test files and markers, the lab-only exported-false
Activity and documentation.
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CLAIMS = ROOT / "tools/torlab/transparency/claims.json"
JAVA = ROOT / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/transparency/Transparency.java"
ACTIVITY = ROOT / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/transparency/TransparencyActivity.java"
MANIFEST = ROOT / "app/src/torLab/AndroidManifest.xml"
MAIN_MANIFEST = ROOT / "app/src/main/AndroidManifest.xml"
TEST = ROOT / "tools/torlab/transparency/TransparencyTest.java"
DOC = ROOT / "docs/TRANSPARENCY.md"
ADAPTER = ROOT / "docs/adr/0008-transparency-and-verifiable-claims.md"


def norm(value):
    return re.sub(r"\s+", " ", value).strip()


def java_literals(source):
    values = []
    for match in re.finditer(r'"((?:\\.|[^"\\])*)"', source):
        raw = match.group(1)
        raw = raw.replace("\\n", "\n").replace('\\"', '"').replace("\\\\", "\\")
        values.append(raw)
    return "".join(values)


def sentence_count(text):
    return len([p for p in re.split(r"(?<=[.!?])\s+", text.strip()) if p])


def fail(message):
    print("FAIL safety claims: " + message, file=sys.stderr)
    raise SystemExit(1)


def main():
    if not CLAIMS.is_file():
        fail("missing " + str(CLAIMS))
    data = json.loads(CLAIMS.read_text())
    if data.get("schema") != "secret-squirrel-safety-claims-v1":
        fail("unexpected claims schema")
    requirement = data.get("engineering_requirement", "")
    expected_requirement = (
        "Every user-visible safety or privacy claim must correspond to an implemented "
        "behaviour and a verifiable test."
    )
    if requirement != expected_requirement:
        fail("engineering requirement text changed")
    max_chars = int(data.get("max_disclosure_chars", 0))
    max_sentences = int(data.get("max_disclosure_sentences", 0))
    if max_chars > 200 or max_sentences > 2:
        fail("disclosure length limits must stay short (<=200 chars, <=2 sentences)")

    if not JAVA.is_file():
        fail("missing Transparency.java")
    java_source = JAVA.read_text()
    literals = norm(java_literals(java_source))
    if norm(requirement) not in literals:
        fail("engineering requirement missing from Transparency.java")
    if "dialogText()" not in java_source and "dialogText" not in java_source:
        fail("Transparency model lacks short dialogText")
    if not ACTIVITY.is_file():
        fail("missing TransparencyActivity.java")
    activity_source = ACTIVITY.read_text()
    if "dialogText()" not in activity_source:
        fail("TransparencyActivity must render model dialogText, not duplicate claims")
    for required in ("showInfo", "showEnable", "Safety information for", "I understand - enable"):
        if required not in activity_source:
            fail("TransparencyActivity missing " + required)
    if "confirmEnable" not in activity_source:
        fail("TransparencyActivity must enforce enable gate")
    if not MANIFEST.is_file() or not re.search(
        r'TransparencyActivity"\s+android:exported="false"', MANIFEST.read_text()
    ):
        fail("lab manifest must declare unexported TransparencyActivity")
    if MAIN_MANIFEST.is_file() and "TransparencyActivity" in MAIN_MANIFEST.read_text():
        fail("production manifest must not contain TransparencyActivity")
    if not TEST.is_file() or "PASS transparency core:" not in TEST.read_text():
        fail("missing verifiable TransparencyTest")
    if not DOC.is_file():
        fail("missing docs/TRANSPARENCY.md")
    doc_text = norm(DOC.read_text())
    if norm(requirement) not in doc_text:
        fail("engineering requirement missing from docs/TRANSPARENCY.md")
    if not ADAPTER.is_file():
        fail("missing ADR-0008")

    features = data.get("features", [])
    expected_ids = [
        "EMERGENCY_ASSISTANCE", "FALL_DETECTION", "WEARABLES", "WORKING_ALONE",
        "OFFLINE_CONNECTIVITY", "LOCATION", "PUBLIC_EMERGENCY", "SATELLITE_AND_LORA",
    ]
    if [f.get("id") for f in features] != expected_ids:
        fail("feature set/order must match the 8 transparency disclosures")
    allowed_lab = {"NOT_INCLUDED", "CORE_ONLY", "LAB_DRY_RUN"}
    seen_labels = set()
    for feature in features:
        fid = feature["id"]
        label = feature["label"]
        disclosure = feature["disclosure"]
        if label in seen_labels:
            fail("duplicate label " + label)
        seen_labels.add(label)
        if not label or norm(label) not in literals:
            fail("label missing from Transparency.java: " + label)
        if not disclosure or norm(disclosure) not in literals:
            fail("disclosure missing from Transparency.java: " + fid)
        if norm(disclosure) not in doc_text:
            fail("disclosure missing from docs/TRANSPARENCY.md: " + fid)
        if len(disclosure) > max_chars:
            fail(f"{fid} disclosure exceeds {max_chars} characters")
        if sentence_count(disclosure) > max_sentences:
            fail(f"{fid} disclosure exceeds {max_sentences} sentences")
        if "100%" in disclosure or "always safe" in disclosure.lower():
            fail(f"{fid} contains an absolute safety assurance")
        if fid == "EMERGENCY_ASSISTANCE":
            if "cannot be guaranteed" not in disclosure:
                fail("emergency assistance must retain uncertainty wording")
        elif "guaranteed" in disclosure.lower():
            fail(f"{fid} must not claim a guarantee")
        if feature.get("lab_capability") not in allowed_lab:
            fail(f"{fid} invalid lab capability")
        if feature.get("production_capability") != "NOT_INCLUDED":
            fail(f"{fid} production capability must remain NOT_INCLUDED")
        if fid == "SATELLITE_AND_LORA" and feature["lab_capability"] != "NOT_INCLUDED":
            fail("satellite/LoRa must not be claimed available in the lab build")
        behaviour_files = feature.get("behaviour_files", [])
        test_files = feature.get("test_files", [])
        if not behaviour_files or not test_files:
            fail(f"{fid} must map implemented behaviour and tests")
        for path in behaviour_files + test_files:
            if not (ROOT / path).is_file() or (ROOT / path).stat().st_size == 0:
                fail(f"{fid} evidence file missing/empty: {path}")
        marker = feature.get("test_marker", "")
        if not marker:
            fail(f"{fid} missing test marker")
        if not any(marker in (ROOT / path).read_text(errors="replace")
                   for path in test_files):
            fail(f"{fid} test marker not found in mapped tests: {marker}")
    print(
        "PASS safety claims policy: "
        f"{len(features)} claims, {len(features)} behaviour/test mappings, "
        "short plain-English disclosures, accurate lab/production capability labels"
    )


if __name__ == "__main__":
    main()
