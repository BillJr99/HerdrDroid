#!/usr/bin/env python3
"""Checks on .github/workflows/build.yml (run: python3 -I tools/test-shards/test_workflow.py)."""
import os
import re
import unittest

import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
GATES = {"repo-checks", "lint", "build", "unit-tests-summary", "ui-emulator"}


def load():
    with open(os.path.join(ROOT, ".github", "workflows", "build.yml"), encoding="utf-8") as f:
        return yaml.safe_load(f)


class WorkflowTest(unittest.TestCase):
    def test_summary_covers_every_shard_in_the_matrix(self):
        jobs = load()["jobs"]
        self.assertIn("unit-tests", jobs)
        shards = jobs["unit-tests"]
        summary = jobs["unit-tests-summary"]
        needs = summary["needs"]
        self.assertIn("unit-tests", [needs] if isinstance(needs, str) else needs)
        count = summary["env"]["SHARDS"]
        self.assertEqual(shards["env"]["SHARDS"], count)
        self.assertEqual(sorted(shards["strategy"]["matrix"]["shard"]), list(range(count)))
        for name in ("shards.py", "test_shards.py"):
            self.assertTrue(os.path.isfile(os.path.join(ROOT, "tools", "test-shards", name)), name)

    def test_release_waits_for_every_gate_job(self):
        needs = set(load()["jobs"]["release"]["needs"])
        self.assertEqual(GATES - needs, set())

    def test_every_gradle_job_waits_for_the_compile_job(self):
        """A compile error must stop one machine, not eleven."""
        jobs = load()["jobs"]
        self.assertEqual(jobs["compile"]["needs"], "reuse")
        for name in ("lint", "build", "unit-tests", "ui-emulator"):
            needs = jobs[name]["needs"]
            self.assertIn("compile", [needs] if isinstance(needs, str) else needs, name)

    def test_compiled_code_is_shared_and_only_a_help(self):
        jobs = load()["jobs"]
        up = next(s for s in jobs["compile"]["steps"] if "upload-artifact" in str(s.get("uses")))
        for name in ("lint", "unit-tests", "ui-emulator"):
            down = next(s for s in jobs[name]["steps"] if s.get("name") == "Compiled code")
            self.assertEqual((down["with"]["name"], down["with"]["path"]), (up["with"]["name"], up["with"]["path"]))
            self.assertIs(down["continue-on-error"], True, name)
            self.assertIn("--build-cache", str(jobs[name]["steps"]), name)
        # The job that holds the signing key takes nothing from another job.
        self.assertNotIn("download-artifact", str(jobs["build"]["steps"]))

    def test_each_server_starts_for_every_class_that_uses_it(self):
        """A class that reads a server's address without the server would skip its tests in silence."""
        steps = {s.get("name"): s for s in load()["jobs"]["unit-tests"]["steps"]}
        pick = steps["This shard's test classes"]["run"]
        users = {"HD_WS_": set(), "HD_HC_": set()}
        for d in ("test", "sharedTest"):
            for folder, _, files in os.walk(os.path.join(ROOT, "app", "src", d)):
                for name in files:
                    if name.endswith((".kt", ".java")):
                        with open(os.path.join(folder, name), encoding="utf-8") as f:
                            text = f.read()
                        for key in users:
                            if key in text:
                                users[key].add(os.path.splitext(name)[0])
        self.assertEqual(users, {"HD_WS_": {"WsBridgeTest"}, "HD_HC_": {"BackendE2ETest"}},
                         "name the new class in the step that picks the servers")
        self.assertIn("ws=WsBridgeTest herdr=BackendE2ETest", pick)
        self.assertEqual(steps["WebSocket test server"]["if"], "steps.classes.outputs.ws == 'true'")
        self.assertEqual(steps["herdr test server"]["if"], "steps.classes.outputs.herdr == 'true'")

    def test_a_pull_request_of_an_own_branch_does_not_run_twice(self):
        w = load()
        self.assertIn("github.event_name", w["concurrency"]["group"], "a skipped run must not cancel the real one")
        for name in ("repo-checks", "compile"):
            self.assertIn("head.repo.full_name != github.repository", w["jobs"][name]["if"], name)

    def test_build_job_is_read_only_without_stored_credentials(self):
        build = load()["jobs"]["build"]
        self.assertEqual(build.get("permissions"), {"contents": "read"})
        checkouts = [s for s in build["steps"] if str(s.get("uses", "")).startswith("actions/checkout")]
        self.assertTrue(checkouts)
        for s in checkouts:
            self.assertIs(s.get("with", {}).get("persist-credentials"), False)

    def test_summary_fails_when_the_aggregate_fails(self):
        """A shard that uploads nothing must fail the summary job, not pass as green."""
        step = next(s for s in load()["jobs"]["unit-tests-summary"]["steps"] if s.get("name") == "Totals")
        script = step["run"]
        self.assertTrue(
            "set -e" in script or "|| exit 1" in script or "if ! " in script,
            "the Totals step must fail when shards.py aggregate exits non-zero",
        )

    def test_release_refuses_to_publish_without_an_apk(self):
        """The release job must not create a release when no APK was downloaded."""
        step = next(s for s in load()["jobs"]["release"]["steps"] if s.get("name") == "Release")
        script = step["run"]
        self.assertTrue(
            "[ -f \"$f\" ]" in script and "apk[@]" in script,
            "the Release step must check that out/*.apk matched a real file before publishing",
        )

    def test_contributing_names_every_python_test_job(self):
        """CONTRIBUTING must say which Python tests run in build and which in the shards."""
        with open(os.path.join(ROOT, "CONTRIBUTING.md"), encoding="utf-8") as f:
            text = f.read()
        self.assertIn("tmp-pane", text)
        self.assertIn("transcript", text)
        self.assertIn("plugin", text)

    def test_release_job_keeps_write_access(self):
        w = load()
        self.assertEqual(w["permissions"], {"contents": "read"})
        self.assertEqual(w["jobs"]["release"]["permissions"], {"contents": "write"})

    def test_shard_results_are_overwritten_on_a_rerun(self):
        """A rerun must replace the shard's old results, or the summary reads the failed attempt's artifact."""
        steps = load()["jobs"]["unit-tests"]["steps"]
        uploads = [
            s for s in steps
            if str(s.get("uses", "")).startswith("actions/upload-artifact")
            and "shard-${{ matrix.shard }}" in str(s.get("with", {}).get("name", ""))
        ]
        self.assertEqual(len(uploads), 2, "the shard results and reports uploads must both exist")
        # The summary downloads by the same shard pattern, so the fresh artifacts are the ones it reads.
        summary = load()["jobs"]["unit-tests-summary"]["steps"]
        download = next(s for s in summary if str(s.get("uses", "")).startswith("actions/download-artifact"))
        self.assertEqual(download["with"]["pattern"], "test-results-shard-*")
        for s in uploads:
            self.assertIs(
                s["with"].get("overwrite"),
                True,
                "the shard upload must overwrite the previous attempt's artifact",
            )

    def test_always_run_uploads_overwrite_the_previous_attempt(self):
        """A --failed rerun must replace the report artifacts, or upload-artifact 409s and the rerun stays red."""
        for wf in ("build.yml", "lane-gate.yml"):
            with open(os.path.join(ROOT, ".github", "workflows", wf), encoding="utf-8") as f:
                w = yaml.safe_load(f)
            uploads = [s for j in w["jobs"].values() for s in j["steps"]
                       if str(s.get("uses", "")).startswith("actions/upload-artifact")]
            always = [s for s in uploads if s.get("if") == "always()"]
            self.assertTrue(always, f"{wf}: expected at least one if: always() upload")
            for s in always:
                self.assertIs(
                    s["with"].get("overwrite"),
                    True,
                    f"{wf}: {s['with'].get('name')} must overwrite the previous attempt's artifact",
                )

    def test_sharded_tests_keep_scoped_retry(self):
        """Shard runs must pass shard args to both attempts and keep the scoped download retry."""
        step = next(s for s in load()["jobs"]["unit-tests"]["steps"] if s.get("name") == "Tests")
        script = step["run"]
        self.assertIn("tools/test-shards/shards.py list", str(load()["jobs"]["unit-tests"]["steps"]))
        self.assertIn("< shard-classes.txt", script)
        self.assertEqual(script.count('testDebugUnitTest "${args[@]}"'), 2)
        self.assertIn("MavenArtifactFetcher", script)

    def test_every_plugin_with_tests_is_in_the_build(self):
        """The recommendations plugin's own tests were in no job until 2.3.6, and red tests went unseen."""
        runs = " ".join(str(st.get("run", "")) + " " + str(st.get("working-directory", ""))
                        for job in load()["jobs"].values() for st in job.get("steps", []))
        # plugins/{a,b}/tests is written out as plugins/a/tests plugins/b/tests before the search.
        for names in re.findall(r"plugins/\{([a-z,-]+)\}/tests", runs):
            runs += "".join(f" plugins/{n}/tests" for n in names.split(","))
        plugins = os.path.join(ROOT, "plugins")
        left_out = [n for n in sorted(os.listdir(plugins))
                    if os.path.isdir(os.path.join(plugins, n, "tests")) and f"plugins/{n}/tests" not in runs]
        self.assertEqual([], left_out)

    def test_a_try_branch_does_not_start_the_full_build(self):
        on = load()[True]  # YAML reads the key `on` as true
        self.assertEqual(["**", "!try/**"], on["push"]["branches"])

    def test_quick_tests_are_started_by_hand_only_and_check_the_names(self):
        with open(os.path.join(ROOT, ".github", "workflows", "quick-tests.yml"), encoding="utf-8") as f:
            text = f.read()
        self.assertEqual(["workflow_dispatch"], list(yaml.safe_load(text)[True]))
        # The names reach the shell through the environment, never through the script text.
        steps = yaml.safe_load(text)["jobs"]["quick"]["steps"]
        self.assertFalse([st for st in steps if "inputs." in str(st.get("run", ""))])
        self.assertIn("^[A-Za-z0-9_.]+$", text)
    def test_a_main_push_with_a_green_full_run_of_the_same_sha_skips(self):
        """builds-when-needed-1227 item 2: a main push whose sha already has a trusted green
        build.yml run ends early; a tag, a dispatch and a PR never skip. The decision itself is
        exercised offline by tools/test-shards/test_reuse_check.py."""
        w = load()
        jobs = w["jobs"]
        self.assertIn("reuse", jobs)
        reuse = jobs["reuse"]
        self.assertEqual(reuse.get("outputs", {}).get("skip"), "${{ steps.check.outputs.skip }}")
        self.assertEqual(reuse.get("permissions"), {"contents": "read", "actions": "read"})
        check = next(s for s in reuse["steps"] if s.get("name") == "Same sha already green on main?")
        self.assertIn("tools/ci/reuse_check.py", check["run"])
        # the event and ref reach the script through the environment, never shell interpolation
        self.assertEqual(check["env"]["EVENT_NAME"], "${{ github.event_name }}")
        self.assertEqual(check["env"]["REF"], "${{ github.ref }}")
        self.assertNotIn("github.ref", check["run"])
        # the script demands the gate jobs and the real APK artifact before it may skip
        script = os.path.join(ROOT, "tools", "ci", "reuse_check.py")
        with open(script, encoding="utf-8") as f:
            body = f.read()
        for gate in ("repo-checks", "compile", "lint", "build", "unit tests summary", "ui-emulator"):
            self.assertIn(gate, body)
        self.assertIn("HerdrDroid-apk", body)
        self.assertIn("artifacts", body)
        # the early run still holds the APK of this sha, so bill-hd-publish can download it
        carry = next(s for s in reuse["steps"] if s.get("name") == "Carry the APK from the green run")
        self.assertIn("gh run download", carry["run"])
        self.assertTrue([s for s in reuse["steps"] if s.get("with", {}).get("name") == "HerdrDroid-apk"],
                        "the early run must re-upload the green run's HerdrDroid-apk")
        for name in ("repo-checks", "compile", "lint", "build", "unit-tests", "unit-tests-summary", "ui-emulator"):
            needs = jobs[name]["needs"]
            self.assertIn("reuse", [needs] if isinstance(needs, str) else needs, name)
            self.assertIn("needs.reuse.outputs.skip", jobs[name]["if"], name)


if __name__ == "__main__":
    unittest.main()
