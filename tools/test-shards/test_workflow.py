#!/usr/bin/env python3
"""Checks on .github/workflows/build.yml (run: python3 -I tools/test-shards/test_workflow.py)."""
import os
import unittest

import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
GATES = {"repo-checks", "lint", "build", "unit-tests-summary", "ui-emulator"}


def load():
    with open(os.path.join(ROOT, ".github", "workflows", "build.yml"), encoding="utf-8") as f:
        return yaml.safe_load(f)


class WorkflowTest(unittest.TestCase):
    def test_release_waits_for_every_gate_job(self):
        needs = set(load()["jobs"]["release"]["needs"])
        self.assertEqual(GATES - needs, set())

    def test_build_job_is_read_only_without_stored_credentials(self):
        build = load()["jobs"]["build"]
        self.assertEqual(build.get("permissions"), {"contents": "read"})
        checkouts = [s for s in build["steps"] if str(s.get("uses", "")).startswith("actions/checkout")]
        self.assertTrue(checkouts)
        for s in checkouts:
            self.assertIs(s.get("with", {}).get("persist-credentials"), False)

    def test_release_job_keeps_write_access(self):
        w = load()
        self.assertEqual(w["permissions"], {"contents": "read"})
        self.assertEqual(w["jobs"]["release"]["permissions"], {"contents": "write"})


if __name__ == "__main__":
    unittest.main()
