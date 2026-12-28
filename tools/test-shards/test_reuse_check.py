#!/usr/bin/env python3
"""Offline behavior tests for tools/ci/reuse_check.py (builds-when-needed-1227 item 2).

The real step talks to `gh`; these tests put a stub `gh` first on PATH and exercise the whole
script: a non-main event, an empty lookup, a failed lookup, bad JSON, a red run, a run whose jobs
are incomplete or not clean, a run with no APK artifact, and the one case that may skip.

Run from the repository root: python3 -I tools/test-shards/test_reuse_check.py
"""
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "tools" / "ci" / "reuse_check.py"
# The names `gh run view --json jobs` reports, matching tools/ci/reuse_check.py.
GATES = ("repo-checks", "compile", "lint", "build", "unit tests summary", "ui-emulator")

STUB = """#!/usr/bin/env python3
import os, sys
a = sys.argv[1:]
mode = os.environ.get("STUB_MODE", "")
if mode == "list_fail":
    sys.stderr.write("gh run list failed\\n")
    sys.exit(1)
if a[:2] == ["run", "list"]:
    if mode == "list_bad_json":
        sys.stdout.write("{not json\\n")
        sys.exit(0)
    sys.stdout.write(os.environ.get("STUB_LIST", "[]") + "\\n")
    sys.exit(0)
if a[:2] == ["run", "view"]:
    if mode == "view_fail":
        sys.exit(1)
    sys.stdout.write(os.environ.get("STUB_JOBS", '{"jobs": []}') + "\\n")
    sys.exit(0)
if a[:1] == ["api"]:
    if mode == "artifacts_fail":
        sys.exit(1)
    sys.stdout.write(os.environ.get("STUB_ARTIFACTS", '{"artifacts": []}') + "\\n")
    sys.exit(0)
sys.exit(2)
"""


def jobs(gates=GATES, extra=None, bad=None):
    out = []
    for name in gates:
        out.append({"name": name, "conclusion": "failure" if bad == name else "success"})
    for job in extra or []:
        out.append(job)
    return {"jobs": out}


def run_list(runs):
    return json.dumps(runs)


def green(database_id, sha):
    return {"databaseId": database_id, "headSha": sha, "status": "completed", "conclusion": "success"}


class ReuseCheckTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.bin = Path(self.tmp.name) / "bin"
        self.bin.mkdir()
        stub = self.bin / "gh"
        stub.write_text(STUB, encoding="utf-8")
        stub.chmod(0o755)
        self.sha = "a" * 40

    def tearDown(self):
        self.tmp.cleanup()

    def run_check(self, **env):
        e = dict(os.environ)
        # A CI step has GITHUB_OUTPUT; these tests read stdout unless they ask for the file.
        e.pop("GITHUB_OUTPUT", None)
        e["PATH"] = str(self.bin) + os.pathsep + e.get("PATH", "")
        e.setdefault("EVENT_NAME", "push")
        e.setdefault("REF", "refs/heads/main")
        e.setdefault("SHA", self.sha)
        e.setdefault("REPOSITORY", "BillJr99/HerdrDroid")
        e.update(env)
        proc = subprocess.run([sys.executable, "-I", str(SCRIPT)], capture_output=True,
                              text=True, env=e, cwd=str(ROOT))
        out = {}
        for line in proc.stdout.splitlines():
            if "=" in line:
                key, value = line.split("=", 1)
                out[key] = value
        return proc, out

    def test_a_pull_request_never_skips_and_does_not_call_gh(self):
        proc, out = self.run_check(EVENT_NAME="pull_request", STUB_MODE="list_fail")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(out, {"skip": "false", "reuse_run": ""})

    def test_a_dispatch_never_skips(self):
        proc, out = self.run_check(EVENT_NAME="workflow_dispatch", STUB_MODE="list_fail")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(out["skip"], "false")

    def test_a_tag_push_never_skips(self):
        proc, out = self.run_check(REF="refs/tags/v2.3.8", STUB_MODE="list_fail")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(out["skip"], "false")

    def test_no_run_for_the_sha_runs_the_full_build(self):
        proc, out = self.run_check(STUB_LIST=run_list([]))
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(out["skip"], "false")

    def test_a_failed_lookup_runs_the_full_build(self):
        proc, out = self.run_check(STUB_MODE="list_fail")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(out["skip"], "false")

    def test_unparsable_lookup_output_runs_the_full_build(self):
        proc, out = self.run_check(STUB_MODE="list_bad_json")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(out["skip"], "false")

    def test_a_red_run_runs_the_full_build(self):
        red = green(1, self.sha)
        red["conclusion"] = "failure"
        proc, out = self.run_check(STUB_LIST=run_list([red]))
        self.assertEqual(out["skip"], "false")

    def test_a_run_for_another_sha_does_not_count(self):
        other = green(1, "b" * 40)
        proc, out = self.run_check(STUB_LIST=run_list([other]))
        self.assertEqual(out["skip"], "false")

    def test_a_job_lookup_failure_runs_the_full_build(self):
        proc, out = self.run_check(STUB_LIST=run_list([green(1, self.sha)]), STUB_MODE="view_fail")
        self.assertEqual(out["skip"], "false")

    def test_a_missing_gate_job_runs_the_full_build(self):
        proc, out = self.run_check(STUB_LIST=run_list([green(1, self.sha)]),
                                   STUB_JOBS=json.dumps(jobs(gates=GATES[:-1])))
        self.assertEqual(out["skip"], "false")

    def test_a_failed_gate_job_runs_the_full_build(self):
        proc, out = self.run_check(STUB_LIST=run_list([green(1, self.sha)]),
                                   STUB_JOBS=json.dumps(jobs(bad="lint")))
        self.assertEqual(out["skip"], "false")

    def test_a_skipped_release_job_is_fine(self):
        proc, out = self.run_check(
            STUB_LIST=run_list([green(7, self.sha)]),
            STUB_JOBS=json.dumps(jobs(extra=[{"name": "release", "conclusion": "skipped"}])),
            STUB_ARTIFACTS=json.dumps({"artifacts": [{"name": "HerdrDroid-apk"}]}))
        self.assertEqual(out, {"skip": "true", "reuse_run": "7"})

    def test_a_missing_apk_artifact_runs_the_full_build(self):
        proc, out = self.run_check(
            STUB_LIST=run_list([green(1, self.sha)]), STUB_JOBS=json.dumps(jobs()),
            STUB_ARTIFACTS=json.dumps({"artifacts": [{"name": "test-results"}]}))
        self.assertEqual(out["skip"], "false")

    def test_an_artifact_lookup_failure_runs_the_full_build(self):
        proc, out = self.run_check(STUB_LIST=run_list([green(1, self.sha)]),
                                   STUB_JOBS=json.dumps(jobs()), STUB_MODE="artifacts_fail")
        self.assertEqual(out["skip"], "false")

    def test_a_trusted_green_run_with_the_apk_skips(self):
        proc, out = self.run_check(
            STUB_LIST=run_list([green(42, self.sha)]), STUB_JOBS=json.dumps(jobs()),
            STUB_ARTIFACTS=json.dumps({"artifacts": [{"name": "HerdrDroid-apk"}]}))
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(out, {"skip": "true", "reuse_run": "42"})

    def test_it_picks_the_newest_trusted_run(self):
        proc, out = self.run_check(
            STUB_LIST=run_list([green(10, self.sha), green(20, self.sha)]),
            STUB_JOBS=json.dumps(jobs()),
            STUB_ARTIFACTS=json.dumps({"artifacts": [{"name": "HerdrDroid-apk"}]}))
        self.assertEqual(out, {"skip": "true", "reuse_run": "20"})

    def test_it_writes_github_output_when_the_step_provides_it(self):
        with tempfile.TemporaryDirectory() as tmp:
            out_file = os.path.join(tmp, "output")
            proc, out = self.run_check(
                GITHUB_OUTPUT=out_file,
                STUB_LIST=run_list([green(5, self.sha)]), STUB_JOBS=json.dumps(jobs()),
                STUB_ARTIFACTS=json.dumps({"artifacts": [{"name": "HerdrDroid-apk"}]}))
            self.assertEqual(proc.stdout, "")
            text = Path(out_file).read_text(encoding="utf-8")
        self.assertEqual(text, "skip=true\nreuse_run=5\n")


if __name__ == "__main__":
    unittest.main()
