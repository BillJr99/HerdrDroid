"""Tests for tools/ci/emulator_acceptance.sh: how it reads a run, and what it refuses to call a pass."""

from __future__ import annotations

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "tools" / "ci" / "emulator_acceptance.sh"
PACKAGE = "com.billmongan.herdrdroid"


def event(cls: str, test: str, code: int) -> str:
    head = f"INSTRUMENTATION_STATUS: class={PACKAGE}.{cls}\r\nINSTRUMENTATION_STATUS: test={test}\r\n"
    start = head + "INSTRUMENTATION_STATUS_CODE: 1\r\n"
    return start + ("" if code == 1 else head + f"INSTRUMENTATION_STATUS_CODE: {code}\r\n")


ROWS = [
    ("acceptance.ChatSendAcceptanceTest", "theMessageReachesTheAgentOnce[claude idle]"),
    ("acceptance.ViewsAcceptanceTest", "row2ClaudeQuestionCard"),
    ("acceptance.ViewsAcceptanceTest", "row3TerminalArrows"),
    ("acceptance.ApprovalAcceptanceTest", "theAnswerReachesTheAgentOnce[claude deny]"),
    ("acceptance.ViewsAcceptanceTest", "row5Subagent"),
    ("acceptance.ViewsAcceptanceTest", "row6CodexResume"),
    ("acceptance.ViewsAcceptanceTest", "row7GrokGhost"),
    ("acceptance.MovingCardAcceptanceTest", "aNewRowDoesNotMoveACardReachedByFinger[question log]"),
    ("acceptance.ViewsAcceptanceTest", "row9TitleBarStaysStill"),
    ("acceptance.ViewsAcceptanceTest", "row10SecretWindowScrollsAndSavesWithTheKeyboardUp"),
]
MISSING = 99


class EmulatorAcceptanceTest(unittest.TestCase):
    def setUp(self) -> None:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)

    def script(self, mode: str, text: str, part: str = "all") -> subprocess.CompletedProcess[str]:
        path = self.tmp / "input"
        path.write_text(text, encoding="utf-8")
        env = {**os.environ, "EMULATOR_ACCEPTANCE_PART": part}
        return subprocess.run(["bash", str(SCRIPT), mode, str(path)], capture_output=True, text=True, env=env, timeout=30)

    def judge(self, codes: dict[int, int]) -> subprocess.CompletedProcess[str]:
        log = "".join(event(cls, test, codes.get(row, 0)) for row, (cls, test) in enumerate(ROWS, 1) if codes.get(row) != MISSING)
        results = self.script("results", log)
        self.assertEqual(0, results.returncode, results.stderr)
        return self.script("verdict", results.stdout)

    def test_each_test_is_listed_under_its_row(self) -> None:
        result = self.script("results", "".join(event(cls, test, 0) for cls, test in ROWS))
        self.assertEqual([f"row {n} PASS" for n in range(1, 11)], [" ".join(line.split()[:3]) for line in result.stdout.splitlines()])
        self.assertIn("ChatSendAcceptanceTest theMessageReachesTheAgentOnce[claude idle]", result.stdout)

    def test_all_rows_passing_is_a_pass(self) -> None:
        result = self.judge({})
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertEqual(10, result.stdout.count("passed on the emulator"))

    def test_a_failed_skipped_missing_or_unfinished_row_is_not_a_pass(self) -> None:
        for code in (-2, -1, -3, -4, MISSING):
            for row in (1, 4, 7, 8, 9, 10):
                with self.subTest(code=code, row=row):
                    result = self.judge({row: code})
                    self.assertEqual(1, result.returncode, result.stdout)
                    self.assertIn(f"row {row}: NOT passed", result.stdout)
        self.assertIn("row 8: NOT passed", self.judge({8: 1}).stdout, "the run stopped inside the last test")

    def test_a_part_is_judged_on_its_own_rows_only(self) -> None:
        for part, rows in (("rows", range(1, 8)), ("cards", (8, 9)), ("small", (8, 9)), ("keyboard", (10,))):
            with self.subTest(part=part):
                lines = [f"row {n} PASS SomeTest t" for n in rows]
                whole = self.script("verdict", "\n".join(lines) + "\n", part)
                self.assertEqual((0, len(lines)), (whole.returncode, whole.stdout.count("passed on the emulator")), whole.stdout)
                missing = self.script("verdict", "\n".join(lines[1:]) + "\n", part)
                self.assertEqual(1, missing.returncode, missing.stdout)
        self.assertEqual(2, self.script("verdict", "", "half").returncode)

    def test_a_failed_composable_check_is_not_a_pass(self) -> None:
        log = "".join(event(cls, test, 0) for cls, test in ROWS) + event("ui.ReleaseAcceptanceTest", "claudeCapture", -2)
        result = self.script("verdict", self.script("results", log).stdout)
        self.assertEqual(1, result.returncode, result.stdout)

    def test_a_real_phone_gets_nothing_installed(self) -> None:
        bin_dir = self.tmp / "bin"
        bin_dir.mkdir()
        calls = self.tmp / "calls"
        adb = bin_dir / "adb"
        adb.write_text(f'#!/bin/sh\necho "$*" >> "{calls}"\n', encoding="utf-8")
        adb.chmod(0o755)
        env = {**os.environ, "PATH": f"{bin_dir}:{os.environ['PATH']}"}
        result = subprocess.run(["bash", str(SCRIPT), "test", str(self.tmp / "out")], capture_output=True, text=True, env=env, timeout=30)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("not an emulator", result.stderr)
        self.assertNotIn("install", calls.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
