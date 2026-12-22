#!/usr/bin/env python3
"""Validate Android JVM/instrumentation XML reports for release evidence.

Rejects missing reports, zero tests, failures/errors, suites where no test actually
passed, unexpected skipped tests, and missing mandatory named test cases. Only the
explicitly documented optional manual bridge roles may be skipped.
"""
from __future__ import annotations

import argparse
import glob
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "au.com.whiterabbit.secretsquirrels"

MANDATORY_CASES = {
    "unit": {
        f"{PKG}.IdentityDeletionTest#coldStartLockedVaultStillAuthenticatesDirectoryRemoval",
        f"{PKG}.IdentityDeletionTest#automaticPinErasureWhileLockedAlsoRemovesDirectory",
        f"{PKG}.IdentityDeletionTest#unlockedIdentityUsesHandleAndFingerprint",
        f"{PKG}.DirectoryClientTest#signedResultWithPhotoAvatarIsVerifiedUsingRawBlankAvatar",
        f"{PKG}.DirectoryClientTest#unregisterResponseDistinguishesRemovedAbsentUnconfirmedAndUnavailable",
        f"{PKG}.DirectoryClientTest#registerResponseDistinguishesHandleCollision",
        f"{PKG}.ContactPolicyTest#verifiedContactKeySwapViaInviteIsDetectedAndDowngraded",
        f"{PKG}.ContactPolicyTest#directoryAndNearbyContactsNeverStartAsFriends",
        f"{PKG}.HandleClaimPolicyTest#collisionRetrySuffixesHandleWithinCap",
        f"{PKG}.PhoneNumbersTest#australianInternationalAndNationalFormsMatch",
        f"{PKG}.LocalWipeTest#successRequiresEveryDeletionCheck",
        f"{PKG}.LocalWipeTest#failedDeletionMessageListsRemainingItemsAndRetryState",
        f"{PKG}.LocalWipeTest#recoveredCleanupMessageReportsCompletionOrIncompleteRetry",
        f"{PKG}.NearbyCryptoTest#ephemeralEcdhDerivesSameKeyAndAesGcmAuthenticates",
        f"{PKG}.NearbyCryptoTest#hkdfMatchesRfc5869TestCase1",
        f"{PKG}.NearbyDiscoveryTest#approvedRevealIsEncryptedSignedAndBoundToRequester",
        f"{PKG}.DirectorySyncCoordinatorTest#delayedSuccessCannotClearNewerPendingFlag",
        f"{PKG}.CertificatePinnerTest#pinEnforcementFailsClosedOnMismatchAndExpiry",
        f"{PKG}.VaultCryptoTest#pinWrappedDataKeyOpensOnlyWithCorrectPin",
    },
    "instrumentation": {
        f"{PKG}.LaunchSmokeTest#launcherActivityStartsWithoutFinishing",
        f"{PKG}.NearbyRevealInstrumentedTest#approvedRevealUsesKeystoreSignatureAndEncryptedProtocol",
        f"{PKG}.NearbyRevealInstrumentedTest#declinedRevealReturnsDeclinedWithoutSharingIdentity",
        f"{PKG}.NearbyRevealInstrumentedTest#unansweredRevealTimesOut",
        f"{PKG}.LocalWipeInstrumentedTest#wipeRemovesFilesAndKeysAndReportsVerifiedSuccess",
        f"{PKG}.LocalWipeInstrumentedTest#pendingCleanupSurvivesAndRecoveryCompletesWipe",
        f"{PKG}.LocalWipeInstrumentedTest#activityStartupRecoversPendingCleanupBeforeOpeningVault",
    },
}

OPTIONAL_SKIPS = {
    "unit": set(),
    "instrumentation": {
        f"{PKG}.NearbyTwoDeviceBridgeTest#responderRole",
        f"{PKG}.NearbyTwoDeviceBridgeTest#requesterRole",
    },
}

DEFAULT_PATTERNS = {
    "unit": "app/build/test-results/testDebugUnitTest/*.xml",
    "instrumentation": "app/build/outputs/androidTest-results/connected/**/*.xml",
}

KIND_LABELS = {
    "unit": "JVM unit test",
    "instrumentation": "connected instrumentation",
}


class ValidationError(Exception):
    pass


def _base_name(name: str) -> str:
    return name.split("[", 1)[0]


def validate_report_paths(paths: list[str], kind: str) -> str:
    if kind not in MANDATORY_CASES:
        raise ValidationError(f"unknown report kind: {kind}")
    if not paths:
        raise ValidationError(f"{KIND_LABELS[kind]} reports are missing (no XML files).")

    tests = failures = errors = skipped = 0
    case_records: list[tuple[str, bool, bool]] = []
    report_count = 0
    for raw_path in sorted(set(paths)):
        path = Path(raw_path)
        try:
            root = ET.parse(path).getroot()
        except Exception as exc:
            raise ValidationError(f"cannot parse {path}: {exc}") from exc
        if root.tag == "testsuite":
            suites = [root]
        elif root.tag == "testsuites":
            suites = list(root.findall("testsuite")) or list(root.iter("testsuite"))
        else:
            suites = list(root.iter("testsuite"))
        if not suites:
            raise ValidationError(f"no <testsuite> element in {path}")
        report_count += 1
        for suite in suites:
            tests += int(suite.attrib.get("tests", 0))
            failures += int(suite.attrib.get("failures", 0))
            errors += int(suite.attrib.get("errors", 0))
            skipped += int(suite.attrib.get("skipped", 0))
        for tc in root.iter("testcase"):
            classname = tc.attrib.get("classname", "")
            name = _base_name(tc.attrib.get("name", ""))
            key = f"{classname}#{name}"
            failed = tc.find("failure") is not None or tc.find("error") is not None
            was_skipped = tc.find("skipped") is not None
            case_records.append((key, failed, was_skipped))

    if tests <= 0:
        raise ValidationError(f"{KIND_LABELS[kind]} reports contain zero tests.")
    if failures or errors:
        raise ValidationError(
            f"{KIND_LABELS[kind]} reports contain failures={failures}, errors={errors}."
        )
    passed = tests - failures - errors - skipped
    if passed <= 0:
        raise ValidationError(
            f"No tests actually passed in {KIND_LABELS[kind]} reports "
            f"(tests={tests}, skipped={skipped})."
        )

    skipped_keys = [key for key, _failed, was_skipped in case_records if was_skipped]
    unexpected_skips = sorted(set(skipped_keys) - OPTIONAL_SKIPS[kind])
    if unexpected_skips:
        raise ValidationError(
            f"Unexpected skipped test(s) without documented optional-skip approval: "
            + ", ".join(unexpected_skips)
        )
    if skipped > len(set(skipped_keys)):
        raise ValidationError(
            f"Reports record {skipped} skipped test(s) but only {len(set(skipped_keys))} "
            "test case(s) are present with an approved optional-skip entry."
        )

    passed_keys = {
        key
        for key, failed, was_skipped in case_records
        if not failed and not was_skipped
    }
    missing_mandatory = sorted(MANDATORY_CASES[kind] - passed_keys)
    if missing_mandatory:
        raise ValidationError(
            "Mandatory test case(s) missing or not passing: "
            + ", ".join(missing_mandatory)
        )

    optional_summary = ", ".join(sorted(set(skipped_keys))) if skipped_keys else "none"
    return (
        f"{report_count} report files; {tests} tests, {passed} passed, "
        f"{failures} failures, {errors} errors, {skipped} skipped "
        f"(optional: {optional_summary}); "
        f"{len(MANDATORY_CASES[kind])} mandatory test cases verified"
    )


def validate_kind(kind: str, root: str = ".") -> str:
    pattern = str(Path(root) / DEFAULT_PATTERNS[kind])
    paths = glob.glob(pattern, recursive=True)
    return validate_report_paths(paths, kind)


def _write_suite(path: Path, testcases: list[tuple[str, str, str]]) -> None:
    """testcases: (classname, name, status) where status is pass/fail/skip."""
    tests = len(testcases)
    failures = sum(1 for _, _, status in testcases if status == "fail")
    skipped = sum(1 for _, _, status in testcases if status == "skip")
    suite = ET.Element(
        "testsuite",
        {
            "name": path.stem,
            "tests": str(tests),
            "failures": str(failures),
            "errors": "0",
            "skipped": str(skipped),
        },
    )
    for classname, name, status in testcases:
        tc = ET.SubElement(suite, "testcase", {"classname": classname, "name": name})
        if status == "fail":
            ET.SubElement(tc, "failure", {"message": "synthetic failure"})
        elif status == "skip":
            ET.SubElement(tc, "skipped")
    ET.ElementTree(suite).write(path, encoding="utf-8", xml_declaration=True)


def _split_case(key: str) -> tuple[str, str]:
    classname, name = key.split("#", 1)
    return classname, name


def run_self_test() -> str:
    unit_pass_cases = [(*_split_case(key), "pass") for key in sorted(MANDATORY_CASES["unit"])]
    inst_pass_cases = [
        (*_split_case(key), "pass") for key in sorted(MANDATORY_CASES["instrumentation"])
    ]
    inst_optional = [
        (*_split_case(key), "skip") for key in sorted(OPTIONAL_SKIPS["instrumentation"])
    ]
    with tempfile.TemporaryDirectory(prefix="ss-report-validator-") as tmp:
        root = Path(tmp)

        def expect_fail(kind: str, paths: list[str], label: str) -> None:
            try:
                validate_report_paths(paths, kind)
            except ValidationError:
                return
            raise ValidationError(f"self-test failed: {label} should have been rejected")

        # Missing reports.
        expect_fail("unit", [], "missing JVM reports")
        expect_fail("instrumentation", [], "missing instrumentation reports")

        # Every test skipped (unit).
        all_skipped = root / "unit-all-skipped.xml"
        _write_suite(
            all_skipped,
            [(*_split_case(key), "skip") for key in sorted(MANDATORY_CASES["unit"])],
        )
        expect_fail("unit", [str(all_skipped)], "entirely skipped JVM suite")

        # Every test skipped (instrumentation).
        inst_all_skipped = root / "inst-all-skipped.xml"
        _write_suite(
            inst_all_skipped,
            [(*_split_case(key), "skip") for key in sorted(MANDATORY_CASES["instrumentation"])],
        )
        expect_fail("instrumentation", [str(inst_all_skipped)], "entirely skipped instrumentation suite")

        # Test passes, but mandatory named tests are absent.
        missing_mandatory = root / "unit-missing-mandatory.xml"
        _write_suite(missing_mandatory, [(f"{PKG}.OtherTest", "someTest", "pass")])
        expect_fail("unit", [str(missing_mandatory)], "missing mandatory JVM test")

        # Unexpected optional skip is rejected.
        unexpected_skip = root / "inst-unexpected-skip.xml"
        _write_suite(
            unexpected_skip,
            inst_pass_cases + [(f"{PKG}.OtherTest", "unexpectedSkip", "skip")],
        )
        expect_fail("instrumentation", [str(unexpected_skip)], "unexpected skipped instrumentation test")

        # Valid reports: all mandatory pass; only documented bridge roles may skip.
        unit_valid = root / "unit-valid.xml"
        _write_suite(unit_valid, unit_pass_cases)
        validate_report_paths([str(unit_valid)], "unit")

        inst_valid = root / "inst-valid.xml"
        _write_suite(inst_valid, inst_pass_cases + inst_optional)
        validate_report_paths([str(inst_valid)], "instrumentation")

    return "report validator self-test passed (6 rejection cases + 2 valid cases)"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kind", nargs="?", choices=sorted(MANDATORY_CASES), help="report kind to validate")
    parser.add_argument("--root", default=".", help="project root for default report paths")
    parser.add_argument("--self-test", action="store_true", help="run synthetic validation self-tests")
    args = parser.parse_args()
    try:
        if args.self_test:
            print(run_self_test())
            return 0
        if not args.kind:
            parser.error("provide a report kind or --self-test")
        print(validate_kind(args.kind, args.root))
        return 0
    except ValidationError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
