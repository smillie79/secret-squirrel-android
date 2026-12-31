#!/usr/bin/env python3
"""Validate Android JVM/instrumentation XML reports for release evidence.

Rejects missing reports, zero tests, individual failure/error elements regardless of
summary totals, summary totals that disagree with actual test cases, suites where no
test actually passed, unexpected skipped tests, and missing mandatory named test cases.
Only the explicitly documented optional manual bridge roles may be skipped.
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
        f"{PKG}.calling.CallSetupTest#preparationCannotQueuePollsAheadOfOffer",
        f"{PKG}.calling.CallSetupTest#queuedRingPollExpiresOnAnswerEvenWithTheSameId",
        f"{PKG}.calling.CallSetupTest#connectedIsQuietAndReconnectResumes",
        f"{PKG}.calling.CallSetupTest#declineAndAnswerActionsExpireOnAnswer",
        f"{PKG}.calling.CallSetupTest#actionsCannotTransferToAnotherCallOrPeer",
        f"{PKG}.calling.CallSpeedTest#oneRelayPathIsEnough",
        f"{PKG}.calling.CallSpeedTest#withoutARelayTheFullWaitStands",
        f"{PKG}.calling.CallSpeedTest#relayDetailsAreAskedForOnceThenAgainWhenOld",
        f"{PKG}.calling.CallSpeedTest#aFailureIsNotRemembered",
        f"{PKG}.calling.DialToneTest#ringbackIsRingRingThenATwoSecondPause",
        f"{PKG}.calling.DialToneTest#tonePlaysOnlyOnceTheOtherPhoneIsRinging",
        f"{PKG}.calling.DialToneTest#ringingTravelsAsSomethingOlderVersionsIgnore",
        f"{PKG}.calling.DialToneTest#callerHearsRingingOnlyAboutTheirOwnCall",
        f"{PKG}.calling.CallPollQueueTest#slowPollDoesNotBuildAQueueAheadOfAnAnswer",
        f"{PKG}.calling.CallPollQueueTest#obsoleteRequestsAreSkipped",
        f"{PKG}.calling.CallPollQueueTest#failedPollReleasesSlot",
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
        f"{PKG}.LocalWipeTest#blockedCleanupMessageExplainsMarkerAndOnboardingState",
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
        f"{PKG}.LocalWipeInstrumentedTest#failedCleanupBlocksOnboardingAndRestartPreservesNewIdentity",
        f"{PKG}.LocalWipeInstrumentedTest#markerPersistenceFailureBlocksAndRetryCompletes",
        f"{PKG}.LocalWipeInstrumentedTest#loneNewMarkerIsUncommittedAndDoesNotWipeVault",
        f"{PKG}.LocalWipeInstrumentedTest#backupMarkerRecoversASWipe",
        f"{PKG}.LocalWipeInstrumentedTest#baseMarkerWinsOverNewSidecarAndWipeClearsAllMarkerFiles",
        f"{PKG}.LocalWipeInstrumentedTest#cleanupUncommittedMarkerPreservesCommittedBase",
    },
}

# Additional mandatory evidence for the 0.5.x production messaging profile
# (-PssTorCandidate=true -PssTorPlayInternal=true). The default local-only preview
# does not compile the secureText test source sets, so these are checked separately.
PRODUCTION_MANDATORY_CASES = {
    "unit": {
        f"{PKG}.transport.secure.hopping.HopEngineTest#queuedPreferLoRaRouteRechecksCurrentPolicyBeforeRadioUse",
        f"{PKG}.transport.secure.RelayQueueKeysTest#windowsAreWholeDaysAndQueueIdsRotateEachDay",
        f"{PKG}.lora.LoraRoutingGuideTest#meshCoreIsDescribedAsACompanionThatDoesNotRelay",
        f"{PKG}.ContactPolicyTest#verifiedBeforeFirstMessageLosesShieldWhenNewMlsKeyArrives",
        f"{PKG}.ContactPolicyTest#verifiedMlsKeyChangeDropsShieldAndSameKeyKeepsIt",
        f"{PKG}.ModelsTest#disappearingPurgeRemovesExpiredMessagesAcrossChatsAndReturnsMedia",
    },
    "instrumentation": {
        f"{PKG}.transport.secure.MlsMessageStoreInstrumentedTest#encryptedRowsRoundTripFailClosedAndNeverStorePlaintextOnDisk",
        f"{PKG}.transport.secure.MlsMessageStoreInstrumentedTest#everySavedChangeIsThereNextTimeInTheSameOrder",
        f"{PKG}.transport.secure.MlsMessageStoreInstrumentedTest#blankingWhatWasHandedOutDoesNotTouchTheLedger",
        f"{PKG}.transport.secure.MlsMessageStoreInstrumentedTest#ledgersFromOlderVersionsMoveOverWholeOrNotAtAll",
        f"{PKG}.transport.secure.MlsMessageStoreInstrumentedTest#aSaveThatFailsChangesNothingAndTheNextOneWorks",
        f"{PKG}.transport.secure.MlsMessageStoreInstrumentedTest#swappedRowsOrAMissingKeyFailClosed",
        f"{PKG}.transport.secure.MlsStateMigrationInstrumentedTest#legacy040SealedBlobMigratesToSqlCipherAndSurvivesReopen",
        f"{PKG}.transport.secure.MlsStateMigrationInstrumentedTest#freshIdentityUsesSqlCipherAndFailsClosedIfDatabaseDisappears",
        f"{PKG}.transport.secure.SecureTextLoRaBridgeInstrumentedTest#bridgeQueuesMlsEnvelopeAndPassesThroughPlainLoRaText",
        f"{PKG}.transport.secure.SecureTextLoRaBridgeInstrumentedTest#routePolicyDefaultMatchesCarryProfileAndPersists",
        f"{PKG}.transport.secure.SecureTextLoRaBridgeInstrumentedTest#loraRawSendFailsClosedWithoutRadio",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#automaticPairingSendReceiveReceiptsReadStateBackgroundImportRestartAndWipe",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#anonymousRotatingQueuesCarryApplicationTextAndReceiptsWithoutHandles",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#queuedPreferLoRaMessageUsesRelayAfterSwitchingToInternetOnly",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#multiplePrivateChatsWorkAndIncomingDirectMessagesStayPrivateAndTimed",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#groupRemovalDeliversCommitRotatesEpochAndPurgesRemovedMemberCopies",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#loRaEnvelopeClaimingAnotherGroupMemberIsRejected",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#scrubAndPurgeRemoveLedgerCopiesForImportedDeletedAndLeftMessages",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#ownerCommitsPendingDepartureOnEverySyncEvenAfterBackgroundEventLoss",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#backgroundSyncPreservesNewContactKeyWithoutReply",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#deletingPrivateChatKeepsKeysSoPeerMessageStillArrives",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#newPrivateChatFromSamePeerIsUsedForReplies",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#bothPeopleStartingAChatAtOnceCanKeepTalking",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#aWholeFamilyCanAddTheSamePerson",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#takenKeysAreReplacedOnTheNextSync",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#aMessageManyPlacesLateStillOpens",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#aContactCanBeMessagedForTheFirstTimeWithNoSignal",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#contactPretendingToBeSomeoneElseCannotBreakTheirChat",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#chatLimitNeverDropsAChatInUse",
        f"{PKG}.transport.secure.SecureTextTransportInstrumentedTest#chatLimitEvictsKeysWhenNewChatNeeded",
        f"{PKG}.transport.SecureTextBridgeInstrumentedTest#candidateBuildLoadsTransportThroughBridgeAndWipesIt",
        f"{PKG}.messaging.SecureSyncConfigStoreInstrumentedTest#sealedConfigRoundTripsAndDeleteRemovesFileKeyAndSidecars",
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


def validate_report_paths(
    paths: list[str], kind: str, production: bool = False
) -> str:
    if kind not in MANDATORY_CASES:
        raise ValidationError(f"unknown report kind: {kind}")
    if not paths:
        raise ValidationError(f"{KIND_LABELS[kind]} reports are missing (no XML files).")
    mandatory = MANDATORY_CASES[kind] | (
        PRODUCTION_MANDATORY_CASES[kind] if production else set()
    )

    tests = failures = errors = skipped = 0
    case_records: list[tuple[str, str]] = []
    report_count = 0
    for raw_path in sorted(set(paths)):
        path = Path(raw_path)
        try:
            root = ET.parse(path).getroot()
        except Exception as exc:
            raise ValidationError(f"cannot parse {path}: {exc}") from exc
        if root.tag not in {"testsuite", "testsuites"}:
            raise ValidationError(f"{path}: unexpected root {root.tag}")
        suites = [root] if root.tag == "testsuite" else root.findall("testsuite")
        if not suites:
            raise ValidationError(f"{path}: missing suite")
        if len(suites) != len(list(root.iter("testsuite"))) or sum(
            len(s.findall("testcase")) for s in suites
        ) != len(list(root.iter("testcase"))):
            raise ValidationError(f"{path}: unsupported nested suite or misplaced case")
        report_count += 1
        for index, suite in enumerate(suites, 1):
            cases = suite.findall("testcase")
            where = f"{path} suite {index}"
            for tc in cases:
                if tc.find("failure") is not None or tc.find("error") is not None:
                    raise ValidationError(
                        f"{where}: failed {tc.get('classname')}#{tc.get('name')}"
                    )
            counts = dict(tests=len(cases), failures=0, errors=0,
                          skipped=sum(tc.find("skipped") is not None for tc in cases))
            for field, actual in counts.items():
                value = suite.get(field, "" if field == "tests" else "0")
                if not value.isdecimal() or int(value) != actual:
                    raise ValidationError(f"{where}: {field}={value!r}, actual={actual}")
            tests += counts["tests"]
            skipped += counts["skipped"]
        if root.tag == "testsuites":
            rows = list(root.iter("testcase"))
            for field, actual in (("tests", len(rows)), ("failures", 0), ("errors", 0),
                                  ("skipped", sum(t.find("skipped") is not None for t in rows))):
                value = root.get(field, str(actual))
                if not value.isdecimal() or int(value) != actual:
                    raise ValidationError(f"{path}: inconsistent wrapper {field}")
        for tc in root.iter("testcase"):
            classname = tc.attrib.get("classname", "")
            name = _base_name(tc.attrib.get("name", ""))
            key = f"{classname}#{name}"
            if tc.find("failure") is not None:
                status = "failure"
            elif tc.find("error") is not None:
                status = "error"
            elif tc.find("skipped") is not None:
                status = "skip"
            else:
                status = "pass"
            case_records.append((key, status))

    if tests <= 0:
        raise ValidationError(f"{KIND_LABELS[kind]} reports contain zero tests.")

    failed_keys = sorted(key for key, status in case_records if status in {"failure", "error"})
    if failed_keys:
        raise ValidationError(
            f"{KIND_LABELS[kind]} reports contain individual failure/error test case(s) "
            "regardless of summary totals: " + ", ".join(failed_keys)
        )

    actual_tests = len(case_records)
    actual_failures = sum(1 for _, status in case_records if status == "failure")
    actual_errors = sum(1 for _, status in case_records if status == "error")
    actual_skipped = sum(1 for _, status in case_records if status == "skip")
    mismatches: list[str] = []
    if tests != actual_tests:
        mismatches.append(f"tests={tests} vs actual={actual_tests}")
    if failures != actual_failures:
        mismatches.append(f"failures={failures} vs actual={actual_failures}")
    if errors != actual_errors:
        mismatches.append(f"errors={errors} vs actual={actual_errors}")
    if skipped != actual_skipped:
        mismatches.append(f"skipped={skipped} vs actual={actual_skipped}")
    if mismatches:
        raise ValidationError(
            f"{KIND_LABELS[kind]} summary totals do not match actual test cases: "
            + "; ".join(mismatches)
        )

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

    skipped_keys = [key for key, status in case_records if status == "skip"]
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

    passed_keys = {key for key, status in case_records if status == "pass"}
    missing_mandatory = sorted(mandatory - passed_keys)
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
        f"{len(mandatory)} mandatory test cases verified"
    )


def validate_kind(kind: str, root: str = ".", production: bool = False) -> str:
    pattern = str(Path(root) / DEFAULT_PATTERNS[kind])
    paths = glob.glob(pattern, recursive=True)
    return validate_report_paths(paths, kind, production=production)


def _write_suite(
    path: Path,
    testcases: list[tuple[str, str, str]],
    summary: tuple[int, int, int, int] | None = None,
) -> None:
    """testcases: (classname, name, status) where status is pass/fail/error/skip.

    summary overrides (tests, failures, errors, skipped) so self-tests can create the
    inconsistent summary totals that must be rejected.
    """
    tests = len(testcases)
    failures = sum(1 for _, _, status in testcases if status == "fail")
    errors = sum(1 for _, _, status in testcases if status == "error")
    skipped = sum(1 for _, _, status in testcases if status == "skip")
    if summary is not None:
        tests, failures, errors, skipped = summary
    suite = ET.Element(
        "testsuite",
        {
            "name": path.stem,
            "tests": str(tests),
            "failures": str(failures),
            "errors": str(errors),
            "skipped": str(skipped),
        },
    )
    for classname, name, status in testcases:
        tc = ET.SubElement(suite, "testcase", {"classname": classname, "name": name})
        if status == "fail":
            ET.SubElement(tc, "failure", {"message": "synthetic failure"})
        elif status == "error":
            ET.SubElement(tc, "error", {"message": "synthetic error"})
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

        # F11: incorrect counts must not cancel out across files or siblings.
        left, right = root / "left.xml", root / "right.xml"
        _write_suite(left, unit_pass_cases[:5], (6, 0, 0, 0))
        _write_suite(right, unit_pass_cases[5:], (len(unit_pass_cases)-6, 0, 0, 0))
        expect_fail("unit", [str(left), str(right)], "offset across files")
        group = ET.Element("testsuites")
        group.extend([ET.parse(p).getroot() for p in (left, right)])
        wrapped = root / "group.xml"
        ET.ElementTree(group).write(wrapped)
        expect_fail("unit", [str(wrapped)], "offset across sibling suites")

        # F10: a failed testcase must be rejected even when XML summary claims 0 failures.
        unit_hidden_failure = root / "unit-hidden-failure.xml"
        _write_suite(
            unit_hidden_failure,
            unit_pass_cases + [(f"{PKG}.OtherTest", "failedButSummarySaysPass", "fail")],
            summary=(len(unit_pass_cases) + 1, 0, 0, 0),
        )
        expect_fail("unit", [str(unit_hidden_failure)], "hidden failing JVM testcase in 20/20 summary")

        inst_hidden_failure = root / "inst-hidden-failure.xml"
        inst_optional_failed = [
            (*_split_case(f"{PKG}.NearbyTwoDeviceBridgeTest#responderRole"), "fail"),
            (*_split_case(f"{PKG}.NearbyTwoDeviceBridgeTest#requesterRole"), "pass"),
        ]
        _write_suite(
            inst_hidden_failure,
            inst_pass_cases + inst_optional_failed,
            summary=(len(inst_pass_cases) + 2, 0, 0, 0),
        )
        expect_fail(
            "instrumentation",
            [str(inst_hidden_failure)],
            "hidden failing optional instrumentation testcase in 8/8 summary",
        )

        # F10: an error element must be rejected even when its summary total is zero.
        unit_hidden_error = root / "unit-hidden-error.xml"
        _write_suite(
            unit_hidden_error,
            unit_pass_cases + [(f"{PKG}.OtherTest", "erroredButSummarySaysPass", "error")],
            summary=(len(unit_pass_cases) + 1, 0, 0, 0),
        )
        expect_fail("unit", [str(unit_hidden_error)], "hidden errored JVM testcase with zero summary errors")

        # F10: summary totals must reconcile with actual testcase elements.
        unit_summary_mismatch = root / "unit-summary-mismatch.xml"
        _write_suite(
            unit_summary_mismatch,
            unit_pass_cases,
            summary=(len(unit_pass_cases), 1, 0, 0),
        )
        expect_fail(
            "unit",
            [str(unit_summary_mismatch)],
            "summary failure total with no failure element",
        )

        unit_count_mismatch = root / "unit-count-mismatch.xml"
        _write_suite(
            unit_count_mismatch,
            unit_pass_cases,
            summary=(len(unit_pass_cases) + 1, 0, 0, 0),
        )
        expect_fail("unit", [str(unit_count_mismatch)], "summary test total with wrong testcase count")

        # Valid reports: all mandatory pass; only documented bridge roles may skip.
        unit_valid = root / "unit-valid.xml"
        _write_suite(unit_valid, unit_pass_cases)
        validate_report_paths([str(unit_valid)], "unit")

        inst_valid = root / "inst-valid.xml"
        _write_suite(inst_valid, inst_pass_cases + inst_optional)
        validate_report_paths([str(inst_valid)], "instrumentation")

    return "report validator self-test passed (13 rejection cases + 2 valid cases)"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kind", nargs="?", choices=sorted(MANDATORY_CASES), help="report kind to validate")
    parser.add_argument("--root", default=".", help="project root for default report paths")
    parser.add_argument("--production", action="store_true",
                        help="also require the 0.4.x production messaging test cases")
    parser.add_argument("--self-test", action="store_true", help="run synthetic validation self-tests")
    args = parser.parse_args()
    try:
        if args.self_test:
            print(run_self_test())
            return 0
        if not args.kind:
            parser.error("provide a report kind or --self-test")
        print(validate_kind(args.kind, args.root, production=args.production))
        return 0
    except ValidationError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
