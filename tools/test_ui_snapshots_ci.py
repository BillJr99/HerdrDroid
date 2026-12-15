"""Checks that Roborazzi UI snapshot verification is wired into CI and documented accurately."""

from __future__ import annotations

import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class UiSnapshotsCiTest(unittest.TestCase):
    def test_ci_workflows_enable_roborazzi_verification(self) -> None:
        for name in ("build.yml", "lane-gate.yml"):
            text = (ROOT / ".github" / "workflows" / name).read_text(encoding="utf-8")
            self.assertTrue(
                "-Proborazzi.test.verify=true" in text or "verifyRoborazziDebug" in text,
                f"{name} must enable Roborazzi verification during CI tests",
            )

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

    def test_board_golden_exists(self) -> None:
        golden = ROOT / "app" / "src" / "test" / "snapshots" / "board.png"
        self.assertTrue(golden.is_file(), f"missing {golden}")
        self.assertTrue(golden.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"))


if __name__ == "__main__":
    unittest.main()
