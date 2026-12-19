"""Tests for lint_gate.py (run: python3 -I tools/ci/test_lint_gate.py)."""
import os
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import lint_gate  # noqa: E402

TOOLS_CI = os.path.dirname(os.path.abspath(__file__))
GATE = os.path.join(TOOLS_CI, "lint_gate.py")
BASELINE = os.path.join(TOOLS_CI, "lint-baseline.txt")


def report_path(text):
    handle = tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False)
    with handle:
        handle.write(text)
    return handle.name


def run_gate(report_text):
    path = report_path(report_text)
    try:
        return subprocess.run(
            [sys.executable, "-I", GATE, path],
            capture_output=True,
            text=True,
        )
    finally:
        os.unlink(path)


class LintGateTests(unittest.TestCase):
    def baseline(self):
        with open(BASELINE, encoding="utf-8") as handle:
            return int(handle.readline().strip())

    def test_baseline_file_is_zero(self):
        self.assertEqual(self.baseline(), 0)

    def test_baseline_file_names_no_error_ids(self):
        # The stale accepted-id list was dropped with the 29 baseline. A named id would let a
        # real error pass as already accepted, so the checked-in file must name none.
        self.assertEqual(lint_gate.read_baseline_ids(), set())

    def test_at_baseline_passes(self):
        result = run_gate("Lint found 0 errors, 25 warnings\n")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(
            result.stdout.strip(), "lint errors: 0 (baseline 0)"
        )

    def test_above_baseline_fails(self):
        result = run_gate("Lint found 1 errors, 3 warnings\n")
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertEqual(
            result.stdout.strip(), "lint errors: 1 (baseline 0)"
        )

    def test_above_baseline_lists_new_error_ids(self):
        report = (
            "Lint found 1 errors, 3 warnings\n"
            "app/src/main/.../x.kt:1: Error: unused [UnusedResources]\n"
            "app/src/main/.../y.kt:2: Error: deprecated [StartActivityAndCollapseDeprecated]\n"
        )
        result = run_gate(report)
        self.assertEqual(result.returncode, 1)
        self.assertIn(
            "new error ids: UnusedResources StartActivityAndCollapseDeprecated", result.stdout
        )

    def test_missing_error_count_line_fails(self):
        result = run_gate("no lint report here\n")
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("no lint error count line", result.stdout)

    def test_no_report_file_fails(self):
        result = subprocess.run(
            [sys.executable, "-I", GATE, "/nonexistent/lint-results-debug.txt"],
            capture_output=True,
            text=True,
        )
        self.assertNotEqual(result.returncode, 0)

    def test_parse_report_reads_error_count(self):
        count, _ = lint_gate.parse_report(report_path("Lint found 0 errors, 25 warnings\n"))
        self.assertEqual(count, 0)

    def test_parse_report_without_count_returns_none(self):
        count, _ = lint_gate.parse_report(report_path("nothing here\n"))
        self.assertIsNone(count)

    def test_error_ids_reads_bracketed_ids(self):
        text = "Error: [UnusedResources]\nError: [HardcodedText]\n"
        self.assertEqual(
            lint_gate.error_ids(text), ["UnusedResources", "HardcodedText"]
        )

    def test_error_ids_read_the_real_android_report_shape(self):
        # Android's lint-results-debug.txt writes "<file>:<line>: Error: <message> [<id>]"; no line
        # starts with "Error:", so the ids are at the end of a file-qualified line.
        report = (
            "Wrote XML report to /build/reports/lint-results-debug.xml\n"
            "Lint found 31 errors, 3 warnings\n"
            "app/src/main/.../Notify.kt:395: Error: Call requires permission which may be rejected"
            " by user: code should explicitly check to see if permission is available (with"
            " checkPermission) or explicitly handle a potential SecurityException [MissingPermission]\n"
            "app/src/main/.../WaitingTile.kt:41: Error: TileService#startActivityAndCollapse(Intent)"
            " is deprecated. Use TileService#startActivityAndCollapse(PendingIntent) instead."
            " [StartActivityAndCollapseDeprecated]\n"
        )
        result = run_gate(report)
        self.assertEqual(result.returncode, 1)
        # The baseline is 0, so every error id is new.
        self.assertIn(
            "new error ids: MissingPermission StartActivityAndCollapseDeprecated", result.stdout
        )

    def test_new_error_ids_with_an_empty_baseline_are_all_new(self):
        # The baseline names no ids, so a count over it lists every id in the report.
        report = (
            "Lint found 2 errors, 3 warnings\n"
            "app/src/main/.../x.kt:1: Error: autoboxing [AutoboxingStateCreation]\n"
            "app/src/main/.../WaitingTile.kt:41: Error: deprecated [StartActivityAndCollapseDeprecated]\n"
        )
        result = run_gate(report)
        self.assertEqual(result.returncode, 1)
        self.assertIn(
            "new error ids: AutoboxingStateCreation StartActivityAndCollapseDeprecated",
            result.stdout,
        )

    def test_missing_report_file_reports_cleanly(self):
        result = subprocess.run(
            [sys.executable, "-I", GATE, "/nonexistent/lint-results-debug.txt"],
            capture_output=True,
            text=True,
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("no lint report", result.stdout)
        self.assertNotIn("Traceback", result.stderr)

    def test_both_workflows_call_the_gate_script(self):
        # The baseline literal lived in the workflow text, so a base above the baseline failed 46
        # runs. Both workflows must call tools/ci/lint_gate.py and must not inline a baseline.
        for name in ("build.yml", "lane-gate.yml"):
            with open(os.path.join(TOOLS_CI, "..", "..", ".github", "workflows", name)) as handle:
                text = handle.read()
            self.assertIn("tools/ci/lint_gate.py", text, name)
            self.assertNotIn("(baseline 0)", text, name)
            self.assertNotIn("-le 0", text, name)


if __name__ == "__main__":
    unittest.main()
