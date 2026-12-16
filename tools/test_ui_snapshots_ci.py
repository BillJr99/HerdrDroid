"""Checks that Roborazzi UI snapshot verification is wired into CI and documented accurately."""

from __future__ import annotations

import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class UiSnapshotsCiTest(unittest.TestCase):
    def test_ci_workflows_enable_roborazzi_verification(self) -> None:
        for name in ("build.yml", "lane-gate.yml"):
            text = (ROOT / ".github" / "workflows" / name).read_text(encoding="utf-8")
            calls = [line for line in text.splitlines() if "./gradlew" in line and "testDebugUnitTest" in line]
            self.assertTrue(calls, f"{name} has no testDebugUnitTest call")
            for line in calls:
                # Every call, the scoped retry included, so the shard that runs BoardSnapshotTest verifies.
                self.assertIn("-Proborazzi.test.verify=true", line, f"{name}: {line.strip()}")
            # This file must itself run in CI, or the guard above protects nothing.
            self.assertIn("python3 -I tools/test_ui_snapshots_ci.py", text, f"{name} must run this check")

    def test_docs_match_roborazzi_commands_and_stay_host_agnostic(self) -> None:
        doc = (ROOT / "docs" / "ui-snapshots.md").read_text(encoding="utf-8")
        self.assertNotIn("A plain run records the golden", doc)
        self.assertTrue(
            "recordRoborazziDebug" in doc or "-Proborazzi.test.record=true" in doc,
            "docs/ui-snapshots.md must document the Roborazzi record command",
        )
        self.assertTrue(
            "verifyRoborazziDebug" in doc or "-Proborazzi.test.verify=true" in doc,
            "docs/ui-snapshots.md must document the Roborazzi verify command",
        )
        self.assertNotIn("agent host", doc.lower())
        self.assertNotIn("build host", doc.lower())

    def test_buildscript_mirror_is_content_filtered(self) -> None:
        text = (ROOT / "build.gradle.kts").read_text(encoding="utf-8")
        block = text.split("buildscript {", 1)[1].split("dependencies {", 1)[0]
        self.assertIn("content {", block)
        self.assertIn('includeGroup("io.github.takahirom.roborazzi")', block)

    def test_board_golden_exists(self) -> None:
        golden = ROOT / "app" / "src" / "test" / "snapshots" / "board.png"
        self.assertTrue(golden.is_file(), f"missing {golden}")
        self.assertTrue(golden.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"))


if __name__ == "__main__":
    unittest.main()
