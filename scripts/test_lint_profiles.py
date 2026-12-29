"""Exercise the actual lint policy against synthetic reports without touching app/build."""
import json
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from unittest import TestCase, main

ROOT = Path(__file__).resolve().parents[1]


class Profiles(TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.script = root / "scripts/check_lint_policy.py"
        self.doc = root / "docs/LINT.md"
        self.report = root / "app/build/reports/lint-results-debug.txt"
        for path in (self.script, self.doc, self.report):
            path.parent.mkdir(parents=True, exist_ok=True)
            if path != self.report:
                path.write_bytes((ROOT / path.relative_to(root)).read_bytes())
        self.counts = {k.lower(): int(v) for k, v in re.findall(
            r"^- (Preview|Production): \*\*0 errors, (\d+) warnings\*\*$",
            self.doc.read_text(encoding="utf-8"), re.M)}
        self.assertLess(self.counts["preview"], self.counts["production"])

    def fixture(self, profile="preview", delta=0):
        count = self.counts[profile] + delta
        return "Example.kt:1: Warning: example [UseKtx]\n" * count + f"0 errors, {count} warnings\n"

    def check(self, text, profile="preview", expected=1):
        if text is not None:
            self.report.write_text(text, encoding="utf-8")
        result = subprocess.run([sys.executable, str(self.script), "--profile", profile],
                                capture_output=True, text=True)
        self.assertEqual(expected, result.returncode, result.stderr + result.stdout)
        if expected != 2:
            report = json.loads(result.stdout)
            self.assertEqual(profile, report["profile"])
            self.assertEqual("FAIL" if expected else "PASS", report["status"])

    def test_correct_profiles(self):
        for profile in self.counts:
            self.check(self.fixture(profile), profile, 0)

    def test_counts_are_listed_for_each_issue(self):
        text = self.fixture().replace("[UseKtx]", "[Wakelock]", 1)
        self.report.write_text(text, encoding="utf-8")
        result = subprocess.run([sys.executable, str(self.script), "--profile", "preview"],
                                capture_output=True, text=True)
        total = self.counts["preview"]
        self.assertIn(f"::notice::preview lint counts: UseKtx {total - 1}, Wakelock 1", result.stderr)
        self.assertEqual({"UseKtx": total - 1, "Wakelock": 1}, json.loads(result.stdout)["issue_counts"])

    def test_swapped_profiles(self):
        self.check(self.fixture(), "production")
        self.check(self.fixture("production"))

    def test_count_drift(self):
        for delta in (-1, 1):
            self.check(self.fixture(delta=delta))

    def test_error(self):
        self.check("Code.kt:1: Error: broken [Example]\n" + self.fixture().replace("0 errors", "1 error"))

    def test_unreviewed_and_unparseable(self):
        for issue in ("[UnknownIssue]", "", "[Recycle]"):
            self.check(self.fixture().replace("[UseKtx]", issue, 1))

    def test_missing_or_empty(self):
        self.check(None, expected=2)
        self.check("", expected=2)

    def test_inconsistent_summary(self):
        self.check(self.fixture().replace("0 errors", "2 errors"))
        self.check(self.fixture().rsplit("0 errors", 1)[0])

    def test_duplicate_or_missing_baseline(self):
        text = self.doc.read_text(encoding="utf-8")
        self.doc.write_text(text + "\n" + text, encoding="utf-8")
        self.check(self.fixture())
        self.doc.write_text(text.replace("- Preview:", "- Old:"), encoding="utf-8")
        self.check(self.fixture())


if __name__ == "__main__":
    main()
