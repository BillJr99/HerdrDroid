"""Tests for tools/ci/install_sdk_packages.sh using a fake sdkmanager.

The runner image sometimes fails to unpack the system image ("Error on ZipFile
unknown archive") and the emulator step then cannot reach port 5554. The script
must try up to 3 times, and a try that leaves no unpacked image counts as a
failure even when sdkmanager itself exits 0.
"""

from __future__ import annotations

import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "tools" / "ci" / "install_sdk_packages.sh"


def _write_executable(path: Path, body: str) -> None:
    path.write_text(body, encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


class InstallSdkPackagesTest(unittest.TestCase):
    """Each test runs the real script with a fake sdkmanager in a temp SDK."""

    def _run(self, fail_runs: int, *, fake_leaks_no_image: bool = False) -> subprocess.CompletedProcess[str]:
        with tempfile.TemporaryDirectory() as tmpdir:
            tmp_path = Path(tmpdir)
            sdk = tmp_path / "sdk"
            sdk.mkdir()
            state = tmp_path / "state"
            image_dir = sdk / "system-images" / "android-30" / "default" / "x86_64"

            if fake_leaks_no_image:
                # sdkmanager exits 0 but leaves no unpacked image, like a torn download.
                # The --licenses call the script makes first is answered without counting.
                sdkmanager = """#!/usr/bin/env bash
if [ "$1" = "--licenses" ]; then
  exit 0
fi
echo "$*" >> "$STATE"
exit 0
"""
            else:
                sdkmanager = """#!/usr/bin/env bash
if [ "$1" = "--licenses" ]; then
  exit 0
fi
echo "$*" >> "$STATE"
n=$(wc -l < "$STATE")
if [ "$n" -le "$FAILS" ]; then
  echo "Warning: Error on ZipFile unknown archive." >&2
  mkdir -p "$IMAGE_DIR"
  exit 1
fi
mkdir -p "$IMAGE_DIR"
: > "$IMAGE_DIR/system.img"
exit 0
"""
            _write_executable(tmp_path / "sdkmanager", sdkmanager)
            env = {
                **os.environ,
                "ANDROID_HOME": str(sdk),
                "SDKMANAGER": str(tmp_path / "sdkmanager"),
                "STATE": str(state),
                "FAILS": str(fail_runs),
                "IMAGE_DIR": str(image_dir),
            }
            return subprocess.run(
                ["bash", str(SCRIPT)],
                env=env,
                capture_output=True,
                text=True,
                timeout=60,
            )

    def test_bad_once_then_good_succeeds_on_the_second_try(self) -> None:
        result = self._run(fail_runs=1)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("try 2 of 3", result.stdout)
        self.assertIn("SDK packages installed:", result.stdout)

    def test_bad_three_times_fails(self) -> None:
        result = self._run(fail_runs=3)
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("not installed after 3 tries", result.stderr)
        self.assertNotIn("SDK packages installed:", result.stdout)

    def test_good_at_once_succeeds_without_retrying(self) -> None:
        result = self._run(fail_runs=0)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("try 1 of 3", result.stdout)
        self.assertNotIn("try 2 of 3", result.stdout)

    def test_a_try_without_an_image_counts_as_failed(self) -> None:
        result = self._run(fail_runs=1, fake_leaks_no_image=True)
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("not installed after 3 tries", result.stderr)


if __name__ == "__main__":
    unittest.main()