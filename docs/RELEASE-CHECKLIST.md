# Secret Squirrel release checklist

Use this for every Google Play or public release. `docs/RELEASE-VERIFICATION.md` remains the historical 0.2.8 evidence-gate record.

## Release identity

- [ ] Version name and versionCode bumped; production package `au.com.whiterabbit.secretsquirrels` built with `-PssTorCandidate=true -PssTorPlayInternal=true`.
- [ ] Clean git commit; embedded `build-provenance.txt` in both APK and AAB matches HEAD and reports `git_dirty=0`.
- [ ] Signed release APK and AAB built; signing certificate matches the production upload key (`b46d37be7376d7d9d4cfbfaf70839be5cb353ab248d612f0bfca60050d4a6f94`). Play App Signing re-signs the installed APK with Google's key.
- [ ] Record the APK SHA-256, AAB SHA-256, commit and version in the release record and `CHANGELOG.md`.

## Tests and build-time guards

- [ ] `python3 tools/ss-devtools/check.py --runs 2 --production` passes; JVM and production instrumentation reports pass `scripts/validate_test_reports.py --production`.
- [ ] Lint policy passes (`scripts/check_lint_policy.py`) and the architecture gate passes (`scripts/check_architecture.py --strict`).
- [ ] Build the minified release APK (`:app:assembleRelease`) and run `python3 tools/torrelay/verify_apk.py --mode play-internal --apk <release APK>`. The build-time dex check must pass: the reflection-loaded `TopSecretTor` class must be present in the shrunk dex. Keep this check in CI; do not ship if it fails.
- [ ] `scripts/verify-release-evidence.sh` run with the release signing environment and an emulator; check the evidence file and its install/launch smoke test.
- [ ] Two functional regression gates pass in production instrumentation: `aWholeFamilyCanAddTheSamePerson` / `takenKeysAreReplacedOnTheNextSync` (chat initiation) and `aMessageManyPlacesLateStillOpens` (out-of-order messages).
- [ ] Carried-message isolation: normal and production builds must not contain `-PssCarry=true` code, service or permissions. Carrying is test builds only; collecting carried messages from the relay is expected in production builds.

## Security review and open items

- [ ] If a review is cited, pin the exact reviewed artifact hash and the exact shipped artifact hash. They must match, or the difference must be stated publicly (reviewed build vs shipped build).
- [ ] State the scope precisely: independent static cryptographic and encryption review by the Mad Hatter Project; not a runtime audit or penetration test; does not cover runtime behaviour or the two functional fixes.
- [ ] Open residuals from the 0.5.0 review are still recorded as open/accepted in `SECURITY.md` and `CHANGELOG.md`:
  - replay-suppression ordering in native MLS;
  - carrier-layer authentication of the carried-parcel label.
- [ ] Update `README.md`, `CHANGELOG.md` and `SECURITY.md` links and caveats.

## TLS pin expiry — 2027-12-31

- [ ] Confirm the pin set and expiry in `app/src/main/res/xml/network_security_config.xml` and `CertificatePinner.kt`: **expiry 2027-12-31** (`2027-12-31T00:00:00Z`, fail closed).
- [ ] Plan and ship a rotated pin set well before 2027-12-31; do not leave the old pins in place after expiry.
- [ ] Test the updated pin set against the live chain before release; update `SECURITY.md`, unit tests and this checklist together. See `SECURITY.md` → Certificate pinning and rotation plan.

## Store, policies and site

- [ ] Play Console App content, Data Safety and Foreground service permission declarations are current.
- [ ] Play production/internal release notes and listing updated; read back track state after upload.
- [ ] Web policy pages, assessment page, `llms.txt` and sitemap updated; deploy to all three edges and verify.
- [ ] Archive the release APK, AAB and evidence, and record their hashes.
