# Secret Squirrel developer tools

Run from the Android repository root on Linux with Python 3.10+ and Git. Tested against the 0.2.8 source pack labelled 6bef9a4. Extract the zip beside the repository so the folder is ../ss-tools. No pip packages required.

## Quick start

    python3 ../ss-tools/check.py --apply-f11 --self-test
    git diff -- scripts/validate_test_reports.py
    python3 ../ss-tools/check.py
    python3 ../ss-tools/size.py

Only --apply-f11 edits tracked source. It uses git apply --check first and recognises a previously applied patch. Review the diff before committing. Works in an unpacked tree too. The patch adds two count-offset tests, checks counts within each flat suite and validates wrapper totals when present. Deeply nested suites are rejected. Use the project's Gradle/Android XML formats. The validator does not prove report authenticity or freshness.

Default check.py runs the validator self-test, JVM tests, debug lint and debug APK build twice. It forces task execution with no build cache. Use --runs 1 for a fast iteration. Requires the project's Gradle wrapper, JDK 17, Android SDK platform 36 and access to build dependencies. Run in a trusted checkout. Each run creates a private temporary results directory with summary.json and local logs. Copy it before temporary storage is cleared. Review logs for local paths or private information before sharing. Exit code zero applies only to the selected mode. No release signing, publishing, connected tests or git commit.

## Optional modes

    python3 ../ss-tools/check.py --server ../secret-squirrel-server
    python3 ../ss-tools/check.py --self-test --server ../secret-squirrel-server
    python3 ../ss-tools/check.py --reports /path/to/unpacked/evidence

The server option runs test_server.py with unittest in the specified folder. Use a disposable development copy with its dependencies and synthetic data. --self-test skips Android builds. --reports reads one existing evidence export with unit-test-results/**/*.xml and TEST*.xml at the evidence root. It never reruns the Android tests. Use the original release procedure separately. Android wipe instrumentation and bridge tests can replace keys or remove data. Only run them on disposable emulators.

## F05 physical Nearby

    python3 ../ss-tools/phones.py

Use two dedicated physical phones from different manufacturers with synthetic test identities and the same APK. Connect over USB with authorised adb, disconnect other targets and enable the same Wi-Fi. Label phones A and B. The script reads model, vendor, OS and package versions, then collects your observations. It cannot verify identical APK bytes, Wi-Fi conditions or physical hardware by itself. It saves no serial numbers, screenshots or chat content. Skips, failures and interrupted sessions remain incomplete or failed. Keep the JSON with the tested APK hash and operator notes. This is manual evidence only.

## F12 remains open

Use disposable emulator state to test interruption before marker commit, after commit, and during cleanup. Record whether the base marker, .bak or .new exists. Decide how a lone incomplete .new should be handled before changing deletion behaviour. Verify blocked onboarding through recovery and persistence of a replacement profile across restart. This pack does not alter Android deletion logic.

## Refactoring

size.py reports production Kotlin files and approximate method spans for MainActivity. Use it to choose a small extraction, run checks, review the diff and repeat. It does not rewrite Kotlin.

## Integration in `development/0.3.0` (2026-12-22)

- These tools are vendored under `tools/ss-devtools/` and referenced by
  `engineering/loops.json` and `scripts/loop_gate.py`.
- `check.py` is the loop 13 regression gate; `size.py` feeds loop 01;
  `phones.py` is the manual F05 gate recorded under loop 16.
- The supplied F11 patch was applied, its duplicate self-test blocks cleaned, and
  `tools/ss-devtools/f11.patch` refreshed to the clean F11 diff. The validator
  self-test now reports 13 rejection cases + 2 valid cases.
- The 0.2.9 architecture split now leaves `MainActivity.kt` at 869 lines with
  14 component packages; `size.py`/`check_architecture.py` enforce the budget.
- F12 marker interruption behaviour is documented in
  `docs/verification/2026-12-22-f12-marker-interruption.md` and covered by four
  mandatory instrumentation tests in `LocalWipeInstrumentedTest`.

