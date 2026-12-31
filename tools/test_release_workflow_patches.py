"""Exercise the release-apk Create releases step with the real patch tool.

The step must create a brand-new release with its patch assets attached, and must leave an existing
release completely alone. An earlier revision uploaded with `--clobber` while looping over every
found APK, so a manual version=all backfill rewrote live assets; these tests pin both behaviours.

Needs the zstd CLI (the workflow installs it); skipped where it is absent.
"""

import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
ZSTD = shutil.which("zstd")

WORKFLOW_STEP = "      - name: Create releases\n"


def extract_create_releases(workflow: str) -> str:
    body = workflow.split(WORKFLOW_STEP, 1)[1].split("        run: |\n", 1)[1]
    return re.sub(r"^          ", "", body, flags=re.MULTILINE)


class ReleaseWorkflowPatchTest(unittest.TestCase):
    def setUp(self):
        if ZSTD is None:
            self.skipTest("zstd is not installed")
        workspace = tempfile.TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.ws = Path(workspace.name)
        (self.ws / "release").mkdir()
        (self.ws / "tools").mkdir()
        shutil.copy(ROOT / "tools/release-patches.py", self.ws / "tools/release-patches.py")
        for version, marker in (("1.0.0", b"alpha"), ("1.1.0", b"beta"), ("1.2.0", b"gamma")):
            (self.ws / f"release/HerdrDroid-{version}.apk").write_bytes(marker * 20_000)
        self.script = extract_create_releases((ROOT / ".github/workflows/release-apk.yml").read_text())

    def run_step(self, files, event="push", fail_targets=()):
        calls = self.ws / "release-create-calls"
        calls.write_text("")
        fake = f'''
git() {{ echo oldsha; }}
gh() {{
  if [[ "$1 $2" == "release view" ]]; then
    case "$3" in v1.0.0|v1.1.0) return 0 ;; esac
    return 1
  fi
  if [[ "$1 $2" == "release create" ]]; then
    printf '%s\\n' "$*" >> {calls}
    for failed in $FAIL_TARGETS; do
      if [[ " $* " == *" --target $failed "* ]]; then return 1; fi
    done
    return 0
  fi
  return 1
}}
'''
        result = subprocess.run(
            ["bash", "-e", "-c", fake + self.script],
            cwd=self.ws,
            env={**os.environ, "FILES": files, "GITHUB_SHA": "deadbeef", "GITHUB_EVENT_NAME": event,
                 "FAIL_TARGETS": " ".join(fail_targets)},
            text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=False,
        )
        text = calls.read_text() if calls.exists() else ""
        return result.returncode, result.stdout, text

    def test_failed_push_does_not_report_a_release(self):
        code, out, calls = self.run_step("release/HerdrDroid-1.2.0.apk", fail_targets=("deadbeef",))
        self.assertNotEqual(0, code, out)
        self.assertEqual(1, calls.count("release create"), calls)
        self.assertNotIn("released v1.2.0", out)

    def test_backfill_retries_an_old_target_once_and_reports_the_actual_result(self):
        for failures in (("oldsha",), ("oldsha", "deadbeef")):
            with self.subTest(failures=failures):
                code, out, calls = self.run_step("release/HerdrDroid-1.2.0.apk", "workflow_dispatch", failures)
                self.assertEqual(2, calls.count("release create"), calls)
                self.assertIn("--target oldsha", calls.split("release create")[1])
                self.assertIn("--target deadbeef", calls.split("release create")[2])
                self.assertEqual(len(failures) == 1, code == 0, out)
                self.assertEqual(code == 0, "released v1.2.0" in out)

    def test_a_backfill_run_touches_no_existing_release(self):
        code, out, calls = self.run_step("release/HerdrDroid-1.0.0.apk\nrelease/HerdrDroid-1.1.0.apk")
        self.assertEqual(0, code, out)
        self.assertIn("already has a release; leaving it unchanged", out)
        self.assertEqual("", calls, "an existing release must never be created or uploaded to")
        self.assertNotIn("--clobber", out)

    def test_a_new_release_is_created_with_its_complete_patch_set_attached(self):
        code, out, calls = self.run_step("release/HerdrDroid-1.2.0.apk")
        self.assertEqual(0, code, out)
        self.assertEqual(1, calls.count("release create"), calls)
        self.assertIn("HerdrDroid-1.0.0-to-1.2.0.zst", calls)
        self.assertIn("HerdrDroid-1.1.0-to-1.2.0.zst", calls)
        self.assertIn("HerdrDroid-1.2.0-updates.json", calls)
        self.assertNotIn("--clobber", calls)
        self.assertTrue((self.ws / "out/patches-1.2.0/HerdrDroid-1.0.0-to-1.2.0.zst").is_file())
        self.assertTrue((self.ws / "out/patches-1.2.0/HerdrDroid-1.2.0-updates.json").is_file())


if __name__ == "__main__":
    unittest.main()
