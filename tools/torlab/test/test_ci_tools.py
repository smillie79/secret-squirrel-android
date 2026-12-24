"""Host unit tests for Tor lab CI helper scripts."""
import csv, io, json, os, re, shutil, subprocess, sys, tempfile, textwrap, unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import benchmark_report
import latency_report
import redact_evidence
import retry_transient
import verify_apk


class RetryTests(unittest.TestCase):
    def run_script(self, mode):
        with tempfile.TemporaryDirectory() as tmp:
            counter = Path(tmp) / "count"
            script = textwrap.dedent(f"""
                from pathlib import Path
                p = Path({str(counter)!r})
                n = int(p.read_text()) if p.exists() else 0
                p.write_text(str(n + 1))
                if {mode!r} == "429" and n == 0:
                    print("Received status code 429 from server: Too Many Requests")
                    raise SystemExit(1)
                if {mode!r} == "compile":
                    print("e: file.kt: error: unresolved reference")
                    raise SystemExit(1)
                print("ok")
            """)
            out = io.StringIO()
            rc = retry_transient.run_with_retry(
                [sys.executable, "-c", script], attempts=3, delay=0, stream=out
            )
            return rc, int(counter.read_text()), out.getvalue()

    def test_retries_transient_429(self):
        rc, runs, output = self.run_script("429")
        self.assertEqual(rc, 0)
        self.assertEqual(runs, 2)
        self.assertIn("retrying", output)

    def test_does_not_retry_compile_error(self):
        rc, runs, _ = self.run_script("compile")
        self.assertEqual(rc, 1)
        self.assertEqual(runs, 1)


class RedactionTests(unittest.TestCase):
    def test_junit_redaction_omits_failure_and_stdout_secrets(self):
        xml = """<?xml version='1.0' encoding='UTF-8' ?>
<testsuite name="suite.Name" tests="1" failures="0" errors="0" skipped="0" time="1.23">
  <testcase name="caseName" classname="suite.Name" time="0.5">
    <system-out>SECRET_TOKEN_CANARY 0123456789abcdef</system-out>
    <failure>stack SECRET_TOKEN_CANARY</failure>
  </testcase>
</testsuite>"""
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "TEST-safe.xml"
            path.write_text(xml)
            result = redact_evidence.parse_junit(path)
            self.assertEqual(result["tests"], 1)
            self.assertEqual(result["cases"][0]["name"], "caseName")
            self.assertEqual(result["cases"][0]["status"], "failed")
            rendered = json.dumps(result)
            self.assertNotIn("SECRET_TOKEN_CANARY", rendered)
            self.assertNotIn("stack", rendered)

    def test_extra_json_allowlist_drops_unknown_keys_and_unsafe_values(self):
        with tempfile.TemporaryDirectory() as tmp:
            Path(tmp, "apk.json").write_text(json.dumps({
                "check": "apk_default",
                "result": "PASS",
                "sha256": "a" * 64,
                "secret": "SECRET_TOKEN_CANARY",
                "notes": "bad value with $ symbol",
            }))
            records = redact_evidence.load_extras(tmp)
            rendered = json.dumps(records)
            self.assertIn("apk_default", rendered)
            self.assertIn("a" * 64, rendered)
            self.assertNotIn("SECRET_TOKEN_CANARY", rendered)
            self.assertNotIn("SECRET", rendered)


class ApkPolicyTests(unittest.TestCase):
    def default_info(self):
        return {
            "package": verify_apk.DEFAULT_PACKAGE,
            "version_name": "0.2.8",
            "launchable_activities": [verify_apk.MAIN_ACTIVITY],
            "permissions": [
                "android.permission.RECORD_AUDIO",
                "android.permission.INTERNET",
                "android.permission.ACCESS_WIFI_STATE",
                "android.permission.CHANGE_WIFI_MULTICAST_STATE",
            ],
            "native_dev_libs": [],
            "manifest_has_assist_activity": False,
            "has_mlsdev_dex": False,
            "has_offline_dex": False,
            "has_compact_trial_dex": False,
            "has_readiness_dex": False,
            "has_assist_dex": False,
            "has_wearable_dex": False,
            "has_alone_dex": False,
            "has_intl_dex": False,
            "has_transparency_dex": False,
            "manifest_has_transparency_activity": False,
        }

    def lab_info(self):
        return {
            "package": verify_apk.LAB_PACKAGE,
            "version_name": "0.2.8-mlsdev",
            "launchable_activities": [verify_apk.MAIN_ACTIVITY, verify_apk.LAB_ACTIVITY],
            "permissions": [
                "android.permission.RECORD_AUDIO",
                "android.permission.ACCESS_COARSE_LOCATION",
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.INTERNET",
            ],
            "native_dev_libs": [
                "lib/arm64-v8a/libss_mls.so", "lib/arm64-v8a/libjnidispatch.so",
                "lib/x86_64/libss_mls.so", "lib/x86_64/libjnidispatch.so",
            ],
            "manifest_has_assist_activity": True,
            "has_mlsdev_dex": True,
            "has_offline_dex": True,
            "has_compact_trial_dex": True,
            "has_readiness_dex": True,
            "has_assist_dex": True,
            "has_wearable_dex": True,
            "has_alone_dex": True,
            "has_intl_dex": True,
            "has_transparency_dex": True,
            "manifest_has_transparency_activity": True,
        }

    def test_default_clean_passes_and_leak_fails(self):
        self.assertEqual(verify_apk.check_default(self.default_info()), [])
        bad = self.default_info()
        bad["has_mlsdev_dex"] = True
        bad["native_dev_libs"] = ["lib/x86_64/libss_mls.so"]
        failures = verify_apk.check_default(bad)
        self.assertTrue(any("mlsdev" in f for f in failures))
        self.assertTrue(any("native" in f for f in failures))
        offline = self.default_info()
        offline["has_offline_dex"] = True
        failures = verify_apk.check_default(offline)
        self.assertTrue(any("offline" in f for f in failures))
        compact = self.default_info()
        compact["has_compact_trial_dex"] = True
        failures = verify_apk.check_default(compact)
        self.assertTrue(any("CompactTrial" in f for f in failures))
        readiness = self.default_info()
        readiness["has_readiness_dex"] = True
        failures = verify_apk.check_default(readiness)
        self.assertTrue(any("7E.5" in f for f in failures))
        assist = self.default_info()
        assist["has_assist_dex"] = True
        failures = verify_apk.check_default(assist)
        self.assertTrue(any("7E.6" in f for f in failures))
        assist_activity = self.default_info()
        assist_activity["manifest_has_assist_activity"] = True
        failures = verify_apk.check_default(assist_activity)
        self.assertTrue(any("AssistLabActivity" in f for f in failures))
        assist_permission = self.default_info()
        assist_permission["permissions"].append(
            "android.permission.ACCESS_FINE_LOCATION"
        )
        failures = verify_apk.check_default(assist_permission)
        self.assertTrue(any("assistance permission" in f for f in failures))
        wearable = self.default_info()
        wearable["has_wearable_dex"] = True
        failures = verify_apk.check_default(wearable)
        self.assertTrue(any("7E.7" in f for f in failures))
        alone = self.default_info()
        alone["has_alone_dex"] = True
        failures = verify_apk.check_default(alone)
        self.assertTrue(any("7E.8" in f for f in failures))
        intl = self.default_info()
        intl["has_intl_dex"] = True
        failures = verify_apk.check_default(intl)
        self.assertTrue(any("7E.9" in f for f in failures))
        transparency = self.default_info()
        transparency["has_transparency_dex"] = True
        failures = verify_apk.check_default(transparency)
        self.assertTrue(any("7E.10" in f for f in failures))
        transparency_activity = self.default_info()
        transparency_activity["manifest_has_transparency_activity"] = True
        failures = verify_apk.check_default(transparency_activity)
        self.assertTrue(any("TransparencyActivity" in f for f in failures))

    def test_lab_isolation_policy(self):
        self.assertEqual(verify_apk.check_lab(Path("unused.apk"), self.lab_info(), zipalign=False), [])
        bad = self.lab_info()
        bad["launchable_activities"] = [verify_apk.MAIN_ACTIVITY]
        self.assertTrue(verify_apk.check_lab(Path("unused.apk"), bad, zipalign=False))
        missing_offline = self.lab_info()
        missing_offline["has_offline_dex"] = False
        failures = verify_apk.check_lab(Path("unused.apk"), missing_offline, zipalign=False)
        self.assertTrue(any("offline" in f for f in failures))
        missing_compact = self.lab_info()
        missing_compact["has_compact_trial_dex"] = False
        failures = verify_apk.check_lab(Path("unused.apk"), missing_compact, zipalign=False)
        self.assertTrue(any("CompactTrial" in f for f in failures))
        missing_readiness = self.lab_info()
        missing_readiness["has_readiness_dex"] = False
        failures = verify_apk.check_lab(Path("unused.apk"), missing_readiness, zipalign=False)
        self.assertTrue(any("7E.5" in f for f in failures))
        missing_assist = self.lab_info()
        missing_assist["has_assist_dex"] = False
        failures = verify_apk.check_lab(Path("unused.apk"), missing_assist, zipalign=False)
        self.assertTrue(any("7E.6" in f for f in failures))
        missing_assist_activity = self.lab_info()
        missing_assist_activity["manifest_has_assist_activity"] = False
        failures = verify_apk.check_lab(
            Path("unused.apk"), missing_assist_activity, zipalign=False
        )
        self.assertTrue(any("AssistLabActivity" in f for f in failures))
        missing_location = self.lab_info()
        missing_location["permissions"] = ["android.permission.RECORD_AUDIO"]
        failures = verify_apk.check_lab(
            Path("unused.apk"), missing_location, zipalign=False
        )
        self.assertTrue(any("location permission" in f for f in failures))
        missing_wearable = self.lab_info()
        missing_wearable["has_wearable_dex"] = False
        failures = verify_apk.check_lab(
            Path("unused.apk"), missing_wearable, zipalign=False
        )
        self.assertTrue(any("7E.7" in f for f in failures))
        missing_alone = self.lab_info()
        missing_alone["has_alone_dex"] = False
        failures = verify_apk.check_lab(
            Path("unused.apk"), missing_alone, zipalign=False
        )
        self.assertTrue(any("7E.8" in f for f in failures))
        missing_intl = self.lab_info()
        missing_intl["has_intl_dex"] = False
        failures = verify_apk.check_lab(
            Path("unused.apk"), missing_intl, zipalign=False
        )
        self.assertTrue(any("7E.9" in f for f in failures))
        missing_transparency = self.lab_info()
        missing_transparency["has_transparency_dex"] = False
        failures = verify_apk.check_lab(
            Path("unused.apk"), missing_transparency, zipalign=False
        )
        self.assertTrue(any("7E.10" in f for f in failures))
        missing_transparency_activity = self.lab_info()
        missing_transparency_activity["manifest_has_transparency_activity"] = False
        failures = verify_apk.check_lab(
            Path("unused.apk"), missing_transparency_activity, zipalign=False
        )
        self.assertTrue(any("TransparencyActivity" in f for f in failures))


class LedgerBenchmarkReportTests(unittest.TestCase):
    def test_extracts_all_four_sizes(self):
        script = HERE / "ledger_benchmark_report.py"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            logdir = root / "results" / "device"
            logdir.mkdir(parents=True)
            lines = []
            for size in (1000, 10000, 50000, 100000):
                row = {
                    "messages": size,
                    "payload_bytes": 32,
                    "startup_load_ms": float(size) / 10.0,
                    "write_save_ms": float(size) / 5.0,
                    "write_commit_load_plus_save_ms": float(size) / 3.0,
                    "recovery_total_ms": float(size) / 2.0,
                    "load_peak_heap_mb": 1.0,
                    "write_peak_heap_mb": 2.0,
                    "recovery_peak_heap_mb": 3.0,
                    "storage_amplification_ledger": 7.42,
                }
                lines.append("System.out: SS_LEDGER_BENCHMARK_RESULT " + json.dumps(row))
            (logdir / "logcat-com.example.MlsDevLedgerBenchmarkInstrumentedTest-run.txt").write_text(
                "\n".join(lines) + "\n"
            )
            out = root / "report.json"
            subprocess.run(
                [sys.executable, str(script), "--logcat-dir", str(root / "results"), "--out", str(out)],
                check=True, capture_output=True, text=True,
            )
            report = json.loads(out.read_text())
            self.assertEqual(report["sizes"], [1000, 10000, 50000, 100000])
            self.assertEqual(len(report["results"]), 4)


class DeployScriptTests(unittest.TestCase):
    def test_bootstrap_pair_creates_distinct_files_and_refuses_overwrite(self):
        script = HERE.parent / "deploy" / "bootstrap_pair.sh"
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "pair"
            first = subprocess.run(
                ["bash", str(script), str(out)],
                capture_output=True, text=True, check=True
            )
            names = ["tor-a", "tor-b", "direct-a", "direct-b"]
            values = []
            for name in names:
                path = out / name
                value = path.read_text().strip()
                self.assertRegex(value, r"^[a-f0-9]{64}$")
                self.assertEqual(path.stat().st_mode & 0o777, 0o600)
                values.append(value)
                self.assertNotIn(value, first.stdout)
            self.assertEqual(len(set(values)), 4)
            second = subprocess.run(
                ["bash", str(script), str(out)],
                capture_output=True, text=True
            )
            self.assertNotEqual(second.returncode, 0)


class LatencyReportTests(unittest.TestCase):
    def test_parses_logcat_lines_and_summarises_stages(self):
        lines = [
            '12-23 08:00:00.000  1234  1234 I SS_LATENCY: '
            '{"phase":"WIRE","stage":"tor_connect","ms":12.5,"op":"send","route":"TOR","role":"#lab-a"}',
            '12-23 08:00:01.000  1234  1234 I SS_LATENCY: '
            '{"phase":"WIRE","stage":"tor_connect","ms":17.5,"op":"send","route":"TOR","role":"#lab-a"}',
            '12-23 08:00:02.000  1234  1234 I SS_LATENCY: '
            '{"phase":"CLIENT","stage":"local_encrypt_persist","ms":2.25,"op":"Send text","route":"TOR","role":"#lab-a"}',
            'noise line SECRET_TOKEN_CANARY',
            '12-23 08:00:03.000  1234  1234 I SS_LATENCY: not-json',
        ]
        records = latency_report.parse_lines(lines)
        self.assertEqual(len(records), 3)
        report = latency_report.build_report(records)
        stage = report["stages"]["tor_connect"]
        self.assertEqual(stage["count"], 2)
        self.assertEqual(stage["min_ms"], 12.5)
        self.assertEqual(stage["p50_ms"], 12.5)
        self.assertEqual(stage["p95_ms"], 17.5)
        self.assertEqual(stage["max_ms"], 17.5)
        rendered = json.dumps(report)
        self.assertNotIn("SECRET_TOKEN_CANARY", rendered)
        self.assertIn("CLIENT|local_encrypt_persist|Send text|TOR|#lab-a", report["groups"])


class PrivacyStateTests(unittest.TestCase):
    def test_privacy_state_java_regression(self):
        if shutil.which("javac") is None or shutil.which("java") is None:
            self.skipTest("JDK not available")
        repo = HERE.parents[2]
        state = (
            repo
            / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/PrivacyState.java"
        )
        test = HERE / "PrivacyStateTest.java"
        with tempfile.TemporaryDirectory() as out:
            compiled = subprocess.run(
                ["javac", "-d", out, str(state), str(test)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            run = subprocess.run(
                [
                    "java",
                    "-cp",
                    out,
                    "au.com.whiterabbit.secretsquirrels.mlsdev.PrivacyStateTest",
                ],
                capture_output=True,
                text=True,
            )
            self.assertEqual(run.returncode, 0, run.stderr)
            self.assertIn("PASS privacy state", run.stdout)


class TransportModeStateMachineTests(unittest.TestCase):
    def test_transport_modes_java_regression(self):
        if shutil.which("javac") is None or shutil.which("java") is None:
            self.skipTest("JDK not available")
        repo = HERE.parents[2]
        base = repo / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev"
        sources = [
            base / "offline/OfflineConnectivity.java",
            base / "TransportModeStateMachine.java",
            HERE / "TransportModeStateMachineTest.java",
        ]
        with tempfile.TemporaryDirectory() as out:
            compiled = subprocess.run(
                ["javac", "-d", out, *map(str, sources)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            run = subprocess.run(
                [
                    "java",
                    "-cp",
                    out,
                    "au.com.whiterabbit.secretsquirrels.mlsdev.TransportModeStateMachineTest",
                ],
                capture_output=True,
                text=True,
            )
            self.assertEqual(run.returncode, 0, run.stderr)
            self.assertIn("PASS transport mode state machine", run.stdout)


class OfflineSnapshotConsentRegressionTests(unittest.TestCase):
    def test_snapshot_consent_widening_has_focused_regression(self):
        if shutil.which("javac") is None or shutil.which("java") is None:
            self.skipTest("JDK not available")
        repo = HERE.parents[2]
        base = repo / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/offline"
        source = base / "OfflineConnectivity.java"
        test = HERE / "OfflineSnapshotConsentRegressionTest.java"
        with tempfile.TemporaryDirectory() as out:
            compiled = subprocess.run(
                ["javac", "-d", out, str(source), str(test)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            run = subprocess.run(
                [
                    "java",
                    "-cp",
                    out,
                    "au.com.whiterabbit.secretsquirrels.mlsdev.offline."
                    "OfflineSnapshotConsentRegressionTest",
                ],
                capture_output=True,
                text=True,
            )
            self.assertEqual(run.returncode, 0, run.stderr)
            self.assertIn("PASS offline snapshot consent-widening regression", run.stdout)
            self.assertIn("NEARBY_ONLY restore under CARRY blocks courier", run.stdout)


class CompactTrialTests(unittest.TestCase):
    def test_supplied_compact_trial_uses_repository_core(self):
        if shutil.which("javac") is None or shutil.which("java") is None:
            self.skipTest("JDK not available")
        repo = HERE.parents[2]
        relative_core = (
            "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/offline/"
            "OfflineConnectivity.java"
        )
        env = os.environ.copy()
        env["CORE_SOURCE"] = relative_core
        run = subprocess.run(
            ["sh", str(repo / "tools/torlab/compact/run.sh")],
            cwd=repo,
            env=env,
            capture_output=True,
            text=True,
        )
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("Using " + relative_core, run.stderr)
        self.assertNotIn("fixture/OfflineConnectivity.java.ref", run.stderr)
        self.assertIn(
            "PASS: 16421 checks including all 4096 synthetic envelope lengths", run.stderr
        )
        expected = (repo / "tools/torlab/compact/results.csv").read_text()
        self.assertEqual(run.stdout, expected)


class OpenMlsMatrixTests(unittest.TestCase):
    def test_measurement_matrix_csv_invariants(self):
        path = HERE.parents[2] / "tools/torlab/compact/openmls-padding-matrix.csv"
        with path.open(newline="") as handle:
            rows = list(csv.DictReader(handle))
        self.assertTrue(rows)
        self.assertEqual(
            list(rows[0].keys()),
            [
                "padding_bytes", "group_size", "kind", "plaintext_bytes", "encoding",
                "envelope_bytes", "encoded_bytes", "header_bytes",
                "complete_framed_bytes", "fragment_count_233", "meshtastic_233_fits",
                "sealed_cap_4096_fits",
            ],
        )
        self.assertEqual({int(r["padding_bytes"]) for r in rows}, {0, 16, 32, 64, 128})
        self.assertEqual({int(r["group_size"]) for r in rows}, {2, 5, 10})
        for r in rows:
            self.assertIn(r["encoding"], {"binary", "base64"})
            envelope = int(r["envelope_bytes"])
            encoded = int(r["encoded_bytes"])
            header = int(r["header_bytes"])
            framed = int(r["complete_framed_bytes"])
            if r["encoding"] == "binary":
                self.assertEqual(encoded, envelope)
            else:
                self.assertEqual(encoded, 4 * ((envelope + 2) // 3))
            self.assertEqual(framed, encoded + header)
            self.assertEqual(int(r["fragment_count_233"]), (framed + 232) // 233)
            self.assertEqual(r["meshtastic_233_fits"], str(framed <= 233).lower())
            self.assertEqual(r["sealed_cap_4096_fits"], str(envelope <= 4096).lower())

        data_plaintexts = {
            int(r["plaintext_bytes"])
            for r in rows
            if r["kind"] == "data" and r["plaintext_bytes"]
        }
        for required in (1, 4, 8, 16, 24, 32, 48, 64, 96, 128, 256):
            self.assertIn(required, data_plaintexts)
        self.assertTrue({"delivery_receipt", "read_receipt"}.issubset({r["kind"] for r in rows}))

        def row(padding, group, kind, plaintext=None, encoding="binary"):
            for candidate in rows:
                if int(candidate["padding_bytes"]) != padding:
                    continue
                if int(candidate["group_size"]) != group:
                    continue
                if candidate["kind"] != kind or candidate["encoding"] != encoding:
                    continue
                if plaintext is not None and candidate["plaintext_bytes"] != str(plaintext):
                    continue
                return candidate
            self.fail(f"missing matrix row {padding}/{group}/{kind}/{plaintext}/{encoding}")

        for n in (16, 32):
            r = row(64, 2, "data", n)
            self.assertEqual(int(r["envelope_bytes"]), 190)
            self.assertEqual(int(r["complete_framed_bytes"]), 231)
            self.assertEqual(int(r["fragment_count_233"]), 1)
            self.assertEqual(r["meshtastic_233_fits"], "true")
        r64 = row(64, 2, "data", 64)
        self.assertEqual((int(r64["envelope_bytes"]), int(r64["complete_framed_bytes"])), (254, 295))
        self.assertEqual(r64["meshtastic_233_fits"], "false")
        r256 = row(64, 2, "data", 256)
        self.assertEqual((int(r256["envelope_bytes"]), int(r256["fragment_count_233"])), (446, 3))
        for receipt in ("delivery_receipt", "read_receipt"):
            r = row(64, 2, receipt)
            self.assertEqual(int(r["envelope_bytes"]), 254)
            self.assertEqual(int(r["complete_framed_bytes"]), 295)
            self.assertEqual(r["meshtastic_233_fits"], "false")
        r4096 = row(64, 2, "data", 4096)
        self.assertEqual(int(r4096["envelope_bytes"]), 4286)
        self.assertEqual(r4096["sealed_cap_4096_fits"], "false")

        boundary = {
            int(r["padding_bytes"]): int(r["plaintext_bytes"])
            for r in rows
            if r["kind"] == "data_max_plaintext_fits_4096"
            and r["encoding"] == "binary"
            and int(r["group_size"]) == 2
        }
        self.assertEqual(boundary, {0: 3950, 16: 3948, 32: 3948, 64: 3948, 128: 3884})
        for r in rows:
            if r["kind"] == "data_max_plaintext_fits_4096":
                self.assertLessEqual(int(r["envelope_bytes"]), 4096)
                self.assertEqual(r["sealed_cap_4096_fits"], "true")

        def setup_envelope(group, kind):
            return int(row(64, group, kind)["envelope_bytes"])

        self.assertEqual(setup_envelope(2, "key_package"), 283)
        self.assertGreater(setup_envelope(5, "welcome"), setup_envelope(2, "welcome"))
        self.assertGreater(setup_envelope(10, "welcome"), setup_envelope(5, "welcome"))
        self.assertGreater(setup_envelope(10, "commit"), setup_envelope(2, "commit"))


class ConstrainedTransportHostTests(unittest.TestCase):
    def _compile_and_run(self, main_class, test_file):
        if shutil.which("javac") is None or shutil.which("java") is None:
            self.skipTest("JDK not available")
        repo = HERE.parents[2]
        base = repo / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev"
        sources = sorted((base / "offline").glob("*.java"))
        if main_class.startswith("au.com.whiterabbit.secretsquirrels.mlsdev."):
            sources.append(base / "TransportModeStateMachine.java")
        sources.append(HERE / test_file)
        with tempfile.TemporaryDirectory() as out:
            compiled = subprocess.run(
                ["javac", "-d", out, *map(str, sources)],
                capture_output=True, text=True,
            )
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            run = subprocess.run(
                ["java", "-cp", out, main_class],
                capture_output=True, text=True,
            )
            self.assertEqual(run.returncode, 0, run.stderr)
            return run.stdout

    def test_compact_receipt_and_complete_framing(self):
        output = self._compile_and_run(
            "au.com.whiterabbit.secretsquirrels.mlsdev.offline.ConstrainedTransportTest",
            "ConstrainedTransportTest.java",
        )
        self.assertIn("PASS constrained transport sizing:", output)
        self.assertIn("91 assertions", output)

    def test_emergency_comms_private_and_public_sizing(self):
        output = self._compile_and_run(
            "au.com.whiterabbit.secretsquirrels.mlsdev.offline.EmergencyCommsTest",
            "EmergencyCommsTest.java",
        )
        self.assertIn("PASS emergency comms sizing:", output)
        self.assertIn("49 assertions", output)

    def test_pending_ack_and_delayed_receipt_semantics(self):
        output = self._compile_and_run(
            "au.com.whiterabbit.secretsquirrels.mlsdev.ConstrainedDeliveryTest",
            "ConstrainedDeliveryTest.java",
        )
        self.assertIn("PASS constrained delivery semantics:", output)
        self.assertIn("115 assertions", output)


class OpenMls7E5MatrixTests(unittest.TestCase):
    def test_authenticated_framing_receipts_and_budget_boundaries(self):
        path = HERE.parents[2] / "tools/torlab/compact/openmls-7e5-matrix.csv"
        with path.open(newline="") as handle:
            rows = list(csv.DictReader(handle))
        self.assertTrue(rows)
        self.assertEqual(
            list(rows[0].keys()),
            [
                "padding_bytes", "group_size", "kind", "budget_bytes",
                "plaintext_bytes", "encoding", "base_envelope_bytes", "aad_bytes",
                "aad_envelope_bytes", "encoded_envelope_bytes", "outer_hint_bytes",
                "complete_framed_bytes", "next_plaintext_bytes",
                "next_complete_framed_bytes", "fits_180", "fits_200", "fits_220",
                "fits_230", "fits_233", "sealed_cap_4096_fits",
            ],
        )
        self.assertEqual({int(r["padding_bytes"]) for r in rows}, {0, 16, 32, 64, 128})
        self.assertEqual({int(r["group_size"]) for r in rows}, {2, 5, 10})
        budgets = (180, 200, 220, 230, 233)
        for r in rows:
            self.assertEqual(int(r["aad_bytes"]), 21)
            self.assertEqual(int(r["outer_hint_bytes"]), 17)
            if r["kind"] == "budget_boundary":
                self.assertEqual(r["encoding"], "binary")
                self.assertIn(int(r["budget_bytes"]), budgets)
                for flag in ("fits_180", "fits_200", "fits_220", "fits_230", "fits_233"):
                    self.assertEqual(r[flag], "")
                if r["plaintext_bytes"]:
                    base = int(r["base_envelope_bytes"])
                    aad = int(r["aad_envelope_bytes"])
                    complete = int(r["complete_framed_bytes"])
                    self.assertEqual(aad, base + 21)
                    self.assertEqual(complete, aad + 17)
                    self.assertLessEqual(complete, int(r["budget_bytes"]))
                    self.assertLessEqual(aad, 4096)
                    self.assertGreater(int(r["next_complete_framed_bytes"]),
                                       int(r["budget_bytes"]))
                else:
                    self.assertEqual(int(r["complete_framed_bytes"]), 0)
                    self.assertGreater(int(r["next_complete_framed_bytes"]),
                                       int(r["budget_bytes"]))
                continue
            self.assertIn(r["encoding"], {"binary", "base64"})
            base = int(r["base_envelope_bytes"])
            aad = int(r["aad_envelope_bytes"])
            encoded = int(r["encoded_envelope_bytes"])
            complete = int(r["complete_framed_bytes"])
            self.assertEqual(aad, base + 21)
            if r["encoding"] == "binary":
                self.assertEqual(encoded, aad)
            else:
                self.assertEqual(encoded, 4 * ((aad + 2) // 3))
            self.assertEqual(complete, encoded + 17)
            for budget in budgets:
                self.assertEqual(
                    r[f"fits_{budget}"], str(complete <= budget).lower()
                )
            self.assertEqual(
                r["sealed_cap_4096_fits"], str(aad <= 4096).lower()
            )

        def row(padding, group, kind, plaintext=None, encoding="binary"):
            for candidate in rows:
                if int(candidate["padding_bytes"]) != padding:
                    continue
                if int(candidate["group_size"]) != group:
                    continue
                if candidate["kind"] != kind or candidate["encoding"] != encoding:
                    continue
                if plaintext is not None and candidate["plaintext_bytes"] != str(plaintext):
                    continue
                return candidate
            self.fail(f"missing 7E.5 row {padding}/{group}/{kind}/{plaintext}/{encoding}")

        self.assertEqual(
            {int(r["plaintext_bytes"]) for r in rows
             if r["kind"] == "data" and r["plaintext_bytes"] and r["encoding"] == "binary"},
            {1, 16, 18, 32, 34, 44, 45, 46, 64, 256, 1024, 2048, 4096},
        )
        for kind in ("legacy_delivery_receipt", "legacy_read_receipt",
                     "compact_delivery_receipt", "compact_read_receipt",
                     "compact18_delivery_receipt_trial",
                     "compact18_read_receipt_trial"):
            self.assertTrue(any(r["kind"] == kind for r in rows), kind)

        # Corrective verification: 18/32/34/44/45-byte plaintexts and the 34-byte
        # full-identifier receipt all occupy the same 190 -> 211 -> 228 byte frame.
        for n in (16, 18, 32, 34, 44, 45):
            r = row(64, 2, "data", n)
            self.assertEqual(
                (int(r["base_envelope_bytes"]), int(r["aad_envelope_bytes"]),
                 int(r["complete_framed_bytes"])), (190, 211, 228))
            self.assertEqual(
                [r[f"fits_{b}"] for b in budgets],
                ["false", "false", "false", "true", "true"])
        for n in (46, 64):
            r = row(64, 2, "data", n)
            self.assertEqual(
                (int(r["base_envelope_bytes"]), int(r["complete_framed_bytes"])), (254, 292))
            self.assertEqual(
                [r[f"fits_{b}"] for b in budgets], ["false"] * 5)
        r4096 = row(64, 2, "data", 4096)
        self.assertEqual(int(r4096["base_envelope_bytes"]), 4286)
        self.assertEqual(r4096["sealed_cap_4096_fits"], "false")

        for kind, plaintext in (("legacy_delivery_receipt", 70),
                                ("legacy_read_receipt", 70),
                                ("compact_delivery_receipt", 34),
                                ("compact_read_receipt", 34),
                                ("compact18_delivery_receipt_trial", 18),
                                ("compact18_read_receipt_trial", 18)):
            for group in (2, 5, 10):
                r = row(64, group, kind, plaintext)
                if kind.startswith("legacy"):
                    self.assertEqual(int(r["complete_framed_bytes"]), 292)
                    self.assertEqual([r[f"fits_{b}"] for b in budgets], ["false"] * 5)
                else:
                    self.assertEqual(int(r["base_envelope_bytes"]), 190)
                    self.assertEqual(int(r["complete_framed_bytes"]), 228)
                    self.assertEqual(
                        [r[f"fits_{b}"] for b in budgets],
                        ["false", "false", "false", "true", "true"])
        # Full 256-bit identifier saves zero transmitted bytes vs the 18-byte trial.
        for group in (2, 5, 10):
            self.assertEqual(
                row(64, group, "compact_delivery_receipt", 34)["complete_framed_bytes"],
                row(64, group, "compact18_delivery_receipt_trial", 18)
                ["complete_framed_bytes"])
            self.assertEqual(
                row(64, group, "compact_read_receipt", 34)["complete_framed_bytes"],
                row(64, group, "compact18_read_receipt_trial", 18)
                ["complete_framed_bytes"])
        compact0 = row(0, 2, "compact_delivery_receipt", 34)
        self.assertEqual(
            (int(compact0["base_envelope_bytes"]), int(compact0["complete_framed_bytes"])),
            (179, 217))
        compact18_0 = row(0, 2, "compact18_delivery_receipt_trial", 18)
        self.assertEqual(
            (int(compact18_0["base_envelope_bytes"]),
             int(compact18_0["complete_framed_bytes"])),
            (163, 201))

        # Corrected Base64 arithmetic: 211-byte AAD envelope -> 284 + 17 = 301 (not 297).
        base64_data = row(64, 2, "data", 16, encoding="base64")
        self.assertEqual(
            (int(base64_data["aad_envelope_bytes"]),
             int(base64_data["encoded_envelope_bytes"]),
             int(base64_data["complete_framed_bytes"])),
            (211, 284, 301),
        )
        self.assertEqual(
            [base64_data[f"fits_{b}"] for b in budgets], ["false"] * 5)
        base64_receipt = row(64, 2, "compact_delivery_receipt", 34, encoding="base64")
        self.assertEqual(
            (int(base64_receipt["aad_envelope_bytes"]),
             int(base64_receipt["encoded_envelope_bytes"]),
             int(base64_receipt["complete_framed_bytes"])),
            (211, 284, 301),
        )
        self.assertNotEqual(int(base64_data["complete_framed_bytes"]), 297)

        expected_boundaries = {
            (0, 180): (None, 0, 184), (0, 200): (17, 200, 201),
            (0, 220): (37, 220, 221), (0, 230): (47, 230, 231),
            (0, 233): (50, 233, 234),
            (16, 180): (None, 0, 196), (16, 200): (13, 196, 212),
            (16, 220): (29, 212, 228), (16, 230): (45, 228, 244),
            (16, 233): (45, 228, 244),
            (32, 180): (None, 0, 196), (32, 200): (13, 196, 228),
            (32, 220): (13, 196, 228), (32, 230): (45, 228, 260),
            (32, 233): (45, 228, 260),
            (64, 180): (None, 0, 228), (64, 200): (None, 0, 228),
            (64, 220): (None, 0, 228), (64, 230): (45, 228, 292),
            (64, 233): (45, 228, 292),
            (128, 180): (None, 0, 228), (128, 200): (None, 0, 228),
            (128, 220): (None, 0, 228), (128, 230): (45, 228, 356),
            (128, 233): (45, 228, 356),
        }
        actual_boundaries = {}
        for r in rows:
            if r["kind"] != "budget_boundary" or int(r["group_size"]) != 2:
                continue
            key = (int(r["padding_bytes"]), int(r["budget_bytes"]))
            actual_boundaries[key] = (
                int(r["plaintext_bytes"]) if r["plaintext_bytes"] else None,
                int(r["complete_framed_bytes"]),
                int(r["next_complete_framed_bytes"]),
            )
        self.assertEqual(actual_boundaries, expected_boundaries)


class BenchmarkReportTests(unittest.TestCase):
    def test_parses_ab_records_and_computes_percentiles(self):
        lines = [
            'I SS_BENCHMARK: {"config":"persistent","kind":"message","ms":100.0,"ok":true}',
            'I SS_BENCHMARK: {"config":"persistent","kind":"message","ms":120.0,"ok":true}',
            'I SS_BENCHMARK: {"config":"fresh","kind":"message","ms":5000.0,"ok":true}',
            'I SS_BENCHMARK: {"config":"fresh","kind":"message","ms":6000.0,"ok":false}',
            'I SS_BENCHMARK: {"config":"persistent","kind":"cold_open","ms":4100.0,"ok":true}',
            'noise SECRET_TOKEN_CANARY',
        ]
        report = benchmark_report.build_report(benchmark_report.parse_lines(lines))
        self.assertEqual(report["records"], 5)
        self.assertEqual(report["configs"]["persistent"]["message"]["p50_ms"], 100.0)
        self.assertEqual(report["configs"]["persistent"]["message"]["p95_ms"], 120.0)
        self.assertEqual(report["configs"]["fresh"]["message"]["failures"], 1)
        self.assertIn("message", report["comparison"])
        self.assertNotIn("SECRET_TOKEN_CANARY", json.dumps(report))


class AssistHostTests(unittest.TestCase):
    REPO = HERE.parents[2]

    def test_supplied_assistance_host_suite(self):
        if shutil.which("java") is None or shutil.which("javac") is None:
            self.skipTest("JDK not available")
        result = subprocess.run(
            ["sh", str(self.REPO / "tools/torlab/assist/run.sh")],
            capture_output=True, text=True, cwd=str(self.REPO),
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        for expected in (
            "Synthetic contacts {Dad=WAIT_ROUTE, Mum=DELIVERED, Alex=RESPONDING}",
            "Test medical alert with location 42 ASCII bytes excluding framing",
            "PASS 249 Java checks",
            "PASS 41 Java/Python encodings, 17 pickup paths and public preview",
        ):
            self.assertIn(expected, result.stdout)

    def test_assist_sizing_contract(self):
        if shutil.which("java") is None or shutil.which("javac") is None:
            self.skipTest("JDK not available")
        repo = self.REPO
        sources = [
            repo / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/Assist.java",
            repo / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/Pickup.java",
            repo / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/PublicTest.java",
            repo / "tools/torlab/assist/AssistSizingTest.java",
        ]
        with tempfile.TemporaryDirectory() as out:
            compiled = subprocess.run(
                ["javac", "-d", out] + [str(p) for p in sources],
                capture_output=True, text=True,
            )
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            run = subprocess.run(
                ["java", "-cp", out,
                 "au.com.whiterabbit.secretsquirrels.mlsdev.assist.AssistSizingTest"],
                capture_output=True, text=True,
            )
            self.assertEqual(run.returncode, 0, run.stderr)
            self.assertIn("PASS assist sizing contract: 27 assertions", run.stdout)
            self.assertIn("16/24/30/38 -> 228 complete", run.stdout)

    def test_python_assist_sizes_and_pickup_map_url(self):
        code = (
            "import sys; "
            f"sys.path.insert(0, {str(self.REPO / 'tools/torlab/assist')!r}); "
            "import assistant; "
            "p=assistant.Point(-27.4698,153.0251,12,1799999980); "
            "print(p.map_url()); "
            "print(len(assistant.private_test('SOS',True,2,3,42,1800000000,None,''))); "
            "print(len(assistant.private_test('SOS',True,2,3,42,1800000000,None,'+61400000000'))); "
            "print(len(assistant.private_test('SOS',True,2,3,42,1800000000,p,''))); "
            "print(len(assistant.private_test('SOS',True,2,3,42,1800000000,p,'+61400000000')))"
        )
        result = subprocess.run(
            [sys.executable, "-B", "-c", code], capture_output=True, text=True,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(
            result.stdout.strip().splitlines(),
            [
                "https://www.google.com/maps/search/?api=1&query=-27.4698000%2C153.0251000",
                "16", "24", "30", "38",
            ],
        )

    def test_python_assistance_review_contract(self):
        result = subprocess.run(
            [sys.executable, "-B",
             str(self.REPO / "tools/torlab/assist/review_test.py")],
            capture_output=True, text=True, cwd=str(self.REPO),
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(
            "PASS assistance review Python checks: 59", result.stdout
        )
        self.assertIn("escalation parity, immediate help, pickup emergency", result.stdout)

    def test_assistance_manifest_is_lab_only_and_activity_unexported(self):
        lab = (self.REPO / "app/src/torLab/AndroidManifest.xml").read_text()
        main = (self.REPO / "app/src/main/AndroidManifest.xml").read_text()
        self.assertIn("au.com.whiterabbit.secretsquirrels.mlsdev.assist.AssistLabActivity", lab)
        self.assertRegex(
            lab,
            r'AssistLabActivity"\s+android:exported="false"',
        )
        self.assertIn("android.permission.ACCESS_FINE_LOCATION", lab)
        self.assertIn("android.permission.ACCESS_COARSE_LOCATION", lab)
        self.assertNotIn("AssistLabActivity", main)
        self.assertNotIn("ACCESS_FINE_LOCATION", main)
        self.assertNotIn("ACCESS_COARSE_LOCATION", main)
        textlab = (
            self.REPO / "app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/TextLab.kt"
        ).read_text()
        self.assertIn("Assistance lab (test only)", textlab)
        self.assertIn("AssistLabActivity::class.java", textlab)


class TransparencyHostTests(unittest.TestCase):
    def test_transparency_disclosures_gate_and_claims_policy(self):
        if shutil.which("java") is None or shutil.which("javac") is None:
            self.skipTest("JDK not available")
        repo = HERE.parents[2]
        host = subprocess.run(
            ["sh", str(repo / "tools/torlab/transparency/run.sh")],
            capture_output=True, text=True, cwd=str(repo),
        )
        self.assertEqual(host.returncode, 0, host.stderr)
        self.assertIn("PASS transparency core: 135 assertions", host.stdout)
        self.assertIn("enable-after-disclosure", host.stdout)
        policy = subprocess.run(
            [sys.executable, "-B", str(repo / "scripts/check_safety_claims.py")],
            capture_output=True, text=True, cwd=str(repo),
        )
        self.assertEqual(policy.returncode, 0, policy.stderr)
        self.assertIn("PASS safety claims policy: 8 claims", policy.stdout)


class InternationalEmergencyHostTests(unittest.TestCase):
    def test_international_emergency_core_and_112_satellite_correction(self):
        if shutil.which("java") is None or shutil.which("javac") is None:
            self.skipTest("JDK not available")
        repo = HERE.parents[2]
        result = subprocess.run(
            ["sh", str(repo / "tools/torlab/intl/run.sh")],
            capture_output=True, text=True, cwd=str(repo),
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("PASS international emergency core: 86 assertions", result.stdout)
        self.assertIn("signed updates", result.stdout)
        self.assertIn("112/satellite correction", result.stdout)


class WorkingAloneHostTests(unittest.TestCase):
    def test_working_alone_registration_timers_welfare_and_no_location(self):
        if shutil.which("java") is None or shutil.which("javac") is None:
            self.skipTest("JDK not available")
        repo = HERE.parents[2]
        result = subprocess.run(
            ["sh", str(repo / "tools/torlab/alone/run.sh")],
            capture_output=True, text=True, cwd=str(repo),
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("PASS working-alone core: 83 assertions", result.stdout)
        self.assertIn("independent recipient timers", result.stdout)
        self.assertIn("no location/continuous connectivity", result.stdout)


class WearableHostTests(unittest.TestCase):
    def test_wearable_core_retention_corroboration_and_45b_profile(self):
        if shutil.which("java") is None or shutil.which("javac") is None:
            self.skipTest("JDK not available")
        repo = HERE.parents[2]
        result = subprocess.run(
            ["sh", str(repo / "tools/torlab/wearable/run.sh")],
            capture_output=True, text=True, cwd=str(repo),
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("PASS wearable core: 103 assertions", result.stdout)
        self.assertIn("45B profile", result.stdout)
        self.assertIn("never suppress", result.stdout)


class OpenMlsAssistMatrixTests(unittest.TestCase):
    def test_assist_payload_sizes_and_full_receipt_serialisation(self):
        path = HERE.parents[2] / "tools/torlab/assist/openmls-assist-matrix.csv"
        with path.open(newline="") as handle:
            rows = list(csv.DictReader(handle))
        self.assertTrue(rows)
        self.assertEqual(
            list(rows[0].keys()),
            [
                "kind", "plaintext_bytes", "base_envelope_bytes", "aad_bytes",
                "aad_envelope_bytes", "outer_hint_bytes", "complete_framed_bytes",
                "fits_180", "fits_200", "fits_220", "fits_230", "fits_233",
                "sealed_cap_4096_fits",
            ],
        )
        payloads = [r for r in rows if r["kind"] == "assist_private_payload"]
        self.assertEqual(
            [int(r["plaintext_bytes"]) for r in payloads], [16, 24, 30, 38]
        )
        for r in payloads:
            self.assertEqual(
                (
                    int(r["base_envelope_bytes"]), int(r["aad_bytes"]),
                    int(r["aad_envelope_bytes"]), int(r["outer_hint_bytes"]),
                    int(r["complete_framed_bytes"]),
                ),
                (190, 21, 211, 17, 228),
            )
            self.assertEqual(
                [r[f"fits_{b}"] for b in (180, 200, 220, 230, 233)],
                ["false", "false", "false", "true", "true"],
            )
            self.assertEqual(r["sealed_cap_4096_fits"], "true")
        full = [r for r in rows if r["kind"] == "full_id_receipt"]
        self.assertEqual(len(full), 1)
        self.assertEqual(int(full[0]["plaintext_bytes"]), 34)
        self.assertEqual(int(full[0]["complete_framed_bytes"]), 228)
        self.assertEqual(
            int(full[0]["complete_framed_bytes"]),
            int(payloads[-1]["complete_framed_bytes"]),
        )
        wearable = [r for r in rows if r["kind"] == "wearable_complete_profile"]
        self.assertEqual(len(wearable), 1)
        self.assertEqual(int(wearable[0]["plaintext_bytes"]), 45)
        self.assertEqual(
            (
                int(wearable[0]["base_envelope_bytes"]),
                int(wearable[0]["aad_envelope_bytes"]),
                int(wearable[0]["complete_framed_bytes"]),
            ),
            (190, 211, 228),
        )
        self.assertEqual(
            [wearable[0][f"fits_{b}"] for b in (180, 200, 220, 230, 233)],
            ["false", "false", "false", "true", "true"],
        )
        boundary = next(r for r in rows if r["kind"] == "padding_64_boundary")
        self.assertEqual(int(boundary["plaintext_bytes"]), 45)
        self.assertEqual(int(boundary["complete_framed_bytes"]), 228)
        overflow = next(
            r for r in rows if r["kind"] == "padding_64_boundary_overflow"
        )
        self.assertEqual(int(overflow["plaintext_bytes"]), 46)
        self.assertEqual(int(overflow["base_envelope_bytes"]), 254)
        self.assertEqual(int(overflow["complete_framed_bytes"]), 292)
        self.assertEqual(
            [overflow[f"fits_{b}"] for b in (180, 200, 220, 230, 233)],
            ["false"] * 5,
        )


if __name__ == "__main__":
    unittest.main(verbosity=2)
