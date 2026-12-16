#!/usr/bin/env python3
"""Tests for scripts/check-robolectric-prefetch.sh.

The check reads a workflow and fails when the Robolectric prefetch is not called before the step that
runs the tests. It greps the file text, so a comment that mentions `testDebugUnitTest` must not be
read as a test call: build.yml documents "Every testDebugUnitTest call must pass -Proborazzi..." in
a comment above the Tests step, and reading that comment as a call made the check report the prefetch
as "called after testDebugUnitTest" on a workflow that is correctly ordered.

Run directly: python3 -I tools/tests/test_prefetch_order.py
"""
import os
import subprocess
import sys
import tempfile
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CHECK = os.path.join(ROOT, "scripts", "check-robolectric-prefetch.sh")


def write_workflow(directory, name, body):
    path = os.path.join(directory, name)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as fh:
        fh.write(body)
    return path


GOOD = """\
jobs:
  test:
    steps:
      - uses: actions/cache/restore@4
        with:
          key: robolectric-${{ steps.robolectric.outputs.version }}
      - name: Robolectric prefetch
        run: bash scripts/prefetch-robolectric.sh
      - uses: actions/cache/save@4
        if: always()
        with:
          path: ~/.m2/robolectric
      - name: Tests
        run: ./gradlew -Proborazzi.test.verify=true testDebugUnitTest
"""

# The comment mentions testDebugUnitTest and sits above the prefetch, exactly as build.yml does.
GOOD_WITH_COMMENT = """\
jobs:
  test:
    steps:
      # Every testDebugUnitTest call must pass -Proborazzi.test.verify=true, or the golden is never compared.
      - uses: actions/cache/restore@4
        with:
          key: robolectric-${{ steps.robolectric.outputs.version }}
      - name: Robolectric prefetch
        run: bash scripts/prefetch-robolectric.sh
      - uses: actions/cache/save@4
        if: always()
        with:
          path: ~/.m2/robolectric
      - name: Tests
        run: ./gradlew -Proborazzi.test.verify=true testDebugUnitTest
"""

# A real problem: the prefetch genuinely comes after the tests.
BAD_ORDER = """\
jobs:
  test:
    steps:
      - uses: actions/cache/restore@4
        with:
          key: robolectric-${{ steps.robolectric.outputs.version }}
      - uses: actions/cache/save@4
        if: always()
        with:
          path: ~/.m2/robolectric
      - name: Tests
        run: ./gradlew -Proborazzi.test.verify=true testDebugUnitTest
      - name: Robolectric prefetch
        run: bash scripts/prefetch-robolectric.sh
"""


class PrefetchOrderTests(unittest.TestCase):
    def _run(self, build_body, lane_body):
        with tempfile.TemporaryDirectory() as tmp:
            write_workflow(tmp, ".github/workflows/build.yml", build_body)
            write_workflow(tmp, ".github/workflows/lane-gate.yml", lane_body)
            script = os.path.join(tmp, "check.sh")
            with open(CHECK) as src:
                body = src.read()
            # The check names the two workflows relative to the repository root.
            with open(script, "w") as fh:
                fh.write(body)
            return subprocess.run(["bash", script], cwd=tmp,
                                  capture_output=True, text=True, timeout=120)

    def test_a_comment_naming_the_test_task_is_not_read_as_a_call(self):
        """A comment above the prefetch must not be taken for the test step."""
        r = self._run(GOOD_WITH_COMMENT, GOOD_WITH_COMMENT)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_the_plain_wiring_still_passes(self):
        r = self._run(GOOD, GOOD)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_a_real_out_of_order_prefetch_still_fails(self):
        """The guard must not become toothless: a genuine late prefetch is still reported."""
        r = self._run(BAD_ORDER, GOOD)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("after testDebugUnitTest", r.stdout)


if __name__ == "__main__":
    unittest.main()