"""2.3.1: what the reader keeps about a test run: its exit status where the log gives it, and the end of a long output.
Run: python3 -I tools/transcript-tests/test_test_results.py"""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_kiro_reader import load  # noqa: E402


class TestResults(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.t = load(tempfile.mkdtemp())

    def test_the_end_of_a_long_output_keeps_its_test_lines(self):
        out = "x" * 5990 + "\n12 passed, 3 fai\nmore 4 passed\n" + "noise\n" * 50 + "\x1b[31m=== 1 failed, 9 passed in 2.1s ===\x1b[0m\nlog\nOK\n"
        item = self.t.result_item("k", "r", out)
        self.assertEqual("12 passed, 3 fai\nmore 4 passed\n=== 1 failed, 9 passed in 2.1s ===\nOK", item["tests"])
        self.assertEqual(item["tests"], self.t.tool_item("k", "r", "bash", {"command": "pytest"}, out)["tests"])
        self.assertNotIn("tests", self.t.result_item("k", "r", "1 passed"))
        self.assertEqual("", self.t.result_item("k", "r", "x" * 7000)["tests"])
        many = self.t.result_item("k", "r", "x\n" * 4000 + "ok  \tpkg\t0.1s\n" * 500)["tests"]
        self.assertEqual(self.t.TEST_LINES, len(many.splitlines()))

    def test_every_known_summary_is_kept(self):
        for line in ("5 passed in 0.10s", "Ran 3 tests in 0.1s", "OK (skipped=1)", "FAILED (failures=1)", "test result: ok. 3 passed; 0 failed",
                     "Tests:       1 failed, 2 passed, 3 total", " Tests  4 passed (4)", " Test Files  1 failed (1)", "Test Suites: 1 failed, 1 total", "  12 passing (1s)",
                     "  1 failing", "7 tests completed, 1 failed", "BUILD SUCCESSFUL in 1s", "BUILD FAILED", "[INFO] BUILD SUCCESS",
                     "[ERROR] Tests run: 5, Failures: 1, Errors: 0, Skipped: 0", "Passed!  - Failed:     0, Passed:     5, Skipped: 0", "100% tests passed, 0 tests failed out of 5",
                     "5 examples, 1 failure", "OK (5 tests, 9 assertions)", "Tests: 5, Assertions: 9, Failures: 1.", "# pass 3", "\u2139 fail 0",
                     "ok  \tpkg\t0.1s", "FAIL\tpkg\t0.1s", "--- FAIL: TestX (0.00s)", "     Summary [   0.1s] 5 tests run: 5 passed, 0 skipped"):
            self.assertTrue(self.t.TEST_LINE.search(line), line)

    def test_the_exit_status_is_only_what_the_log_says(self):
        code = lambda out, **more: self.t.result_item("k", "r", out, **more).get("exit")
        self.assertEqual(1, code("Exit code 1\nboom", err=True))
        self.assertEqual(0, code("Exit code: 0\nWall time: 1 seconds\nOutput:\nx"))
        self.assertEqual(101, code("Chunk ID: a\nWall time: 1.0 seconds\nProcess exited with code 101\nOutput:\nx"))
        self.assertEqual(2, code("out\n\nCommand exited with code 2", err=True))
        self.assertEqual(3, code("x", code=3))
        self.assertIsNone(code("The user said no", err=True))
        self.assertIsNone(code("log\nExit code 1\nmore"))
        self.assertIsNone(code("fine"))


if __name__ == "__main__":
    unittest.main()
