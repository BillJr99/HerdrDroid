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
            return int(handle.read().strip())

    def test_baseline_file_is_29(self):
        self.assertEqual(self.baseline(), 29)

    def test_at_baseline_passes(self):
        result = run_gate("Lint found 29 errors, 3 warnings\n")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(
            result.stdout.strip(), "lint errors: 29 (baseline 29)"
        )

    def test_above_baseline_fails(self):
        result = run_gate("Lint found 31 errors, 3 warnings\n")
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertEqual(
            result.stdout.strip(), "lint errors: 31 (baseline 29)"
        )

    def test_above_baseline_lists_new_error_ids(self):
        report = (
            "Lint found 31 errors, 3 warnings\n"
            "Error: [UnusedResources]\n"
            "Error: [HardcodedText]\n"
        )
        result = run_gate(report)
        self.assertEqual(result.returncode, 1)
        self.assertIn("new error ids: UnusedResources HardcodedText", result.stdout)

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
        count, _ = lint_gate.parse_report(report_path("Lint found 29 errors, 3 warnings\n"))
        self.assertEqual(count, 29)

    def test_parse_report_without_count_returns_none(self):
        count, _ = lint_gate.parse_report(report_path("nothing here\n"))
        self.assertIsNone(count)

    def test_error_ids_reads_bracketed_ids(self):
        text = "Error: [UnusedResources]\nError: [HardcodedText]\n"
        self.assertEqual(
            lint_gate.error_ids(text), ["UnusedResources", "HardcodedText"]
        )


if __name__ == "__main__":
    unittest.main()
