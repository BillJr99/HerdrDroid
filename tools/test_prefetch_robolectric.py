"""Behaviour tests for scripts/prefetch-robolectric.sh with a fake Maven repo on PATH.

The script reads the Robolectric version and the SDK levels from the repo, then downloads
each android-all-instrumented jar, its .sha512, and the pom into a local Maven repository.
These tests point ROBOLECTRIC_REPO_URL at a fake curl that serves a temporary repo, so the
checksum, retry and failure-handling behaviour is exercised without Maven Central.
"""

from __future__ import annotations

import hashlib
import os
import shutil
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts" / "prefetch-robolectric.sh"

FAKE_CURL = """#!/usr/bin/env bash
out=""; url=""
while [ $# -gt 0 ]; do
  case "$1" in
    -o) out=$2; shift 2 ;;
    --connect-timeout|--retry) shift 2 ;;
    -*) shift ;;
    *) url=$1; shift ;;
  esac
done
rel=${url#"$FAKE_BASE_URL"/}
src="$FAKE_REPO_DIR/$rel"
[ -f "$src" ] || exit 1
if [ -n "$out" ]; then cp "$src" "$out"; else cat "$src"; fi
"""


def _exec(path: Path, body: str) -> None:
    path.write_text(body, encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


class PrefetchRobolectricTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        self.repo = self.dir / "repo"
        self.m2 = self.dir / "m2"
        self.bin = self.dir / "bin"
        self.bin.mkdir(parents=True)
        _exec(self.bin / "curl", FAKE_CURL)
        self.jar_bytes = b"fake android-all jar"
        self.jar_sha = hashlib.sha512(self.jar_bytes).hexdigest()
        self.pom_bytes = b"<project/>"
        self.pom_sha = hashlib.sha512(self.pom_bytes).hexdigest()
        self._write_metadata()
        self._write_artifact("14-robolectric-10818077-i6", self.jar_sha)

    def _write_metadata(self) -> None:
        d = self.repo / "org/robolectric/android-all-instrumented"
        d.mkdir(parents=True, exist_ok=True)
        (d / "maven-metadata.xml").write_text(
            "<metadata><version>14-robolectric-10818077-i6</version>"
            "<version>13-robolectric-9030017-i6</version></metadata>",
            encoding="utf-8",
        )
        self._write_artifact("13-robolectric-9030017-i6", self.jar_sha)

    def _write_artifact(self, version: str, jar_sha: str) -> None:
        d = self.repo / "org/robolectric/android-all-instrumented" / version
        d.mkdir(parents=True, exist_ok=True)
        stem = f"android-all-instrumented-{version}"
        (d / f"{stem}.jar").write_bytes(self.jar_bytes)
        (d / f"{stem}.jar.sha512").write_text(jar_sha, encoding="utf-8")
        (d / f"{stem}.pom").write_bytes(self.pom_bytes)
        (d / f"{stem}.pom.sha512").write_text(self.pom_sha, encoding="utf-8")

    def run_script(self, *, script: Path = SCRIPT, cwd: Path = ROOT) -> subprocess.CompletedProcess[str]:
        env = os.environ.copy()
        env["PATH"] = f"{self.bin}:{env.get('PATH', '')}"
        env["FAKE_BASE_URL"] = "https://fake/maven2"
        env["FAKE_REPO_DIR"] = str(self.repo)
        env["ROBOLECTRIC_REPO_URL"] = "https://fake/maven2"
        env["M2_REPOSITORY"] = str(self.m2)
        return subprocess.run(
            ["bash", str(script)], cwd=str(cwd), env=env, text=True,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60,
        )

    def jar_path(self, version: str) -> Path:
        return self.m2 / "org/robolectric/android-all-instrumented" / version / f"android-all-instrumented-{version}.jar"

    def test_valid_jars_are_fetched_and_the_run_succeeds(self) -> None:
        proc = self.run_script()
        self.assertEqual(proc.returncode, 0, proc.stdout)
        for version in ("14-robolectric-10818077-i6", "13-robolectric-9030017-i6"):
            self.assertTrue(self.jar_path(version).is_file(), proc.stdout)

    def test_a_checksum_mismatch_is_rejected_and_the_run_still_succeeds(self) -> None:
        # Publish a checksum that does not match the jar; the script must not leave the jar.
        d = self.repo / "org/robolectric/android-all-instrumented" / "14-robolectric-10818077-i6"
        (d / "android-all-instrumented-14-robolectric-10818077-i6.jar.sha512").write_text("0" * 128, encoding="utf-8")
        proc = self.run_script()
        self.assertEqual(proc.returncode, 0, proc.stdout)
        self.assertIn("checksum", proc.stdout.lower())
        self.assertFalse(self.jar_path("14-robolectric-10818077-i6").exists(), proc.stdout)

    def test_an_existing_bad_jar_is_replaced(self) -> None:
        version = "14-robolectric-10818077-i6"
        bad = self.jar_path(version)
        bad.parent.mkdir(parents=True, exist_ok=True)
        bad.write_bytes(b"truncated")
        proc = self.run_script()
        self.assertEqual(proc.returncode, 0, proc.stdout)
        self.assertEqual(bad.read_bytes(), self.jar_bytes, proc.stdout)

    def _populate_m2(self, version: str) -> Path:
        d = self.m2 / "org/robolectric/android-all-instrumented" / version
        d.mkdir(parents=True, exist_ok=True)
        stem = f"android-all-instrumented-{version}"
        (d / f"{stem}.jar").write_bytes(self.jar_bytes)
        (d / f"{stem}.jar.sha512").write_text(self.jar_sha, encoding="utf-8")
        (d / f"{stem}.pom").write_bytes(self.pom_bytes)
        (d / f"{stem}.pom.sha512").write_text(self.pom_sha, encoding="utf-8")
        return d

    def test_a_warm_cache_does_not_hit_the_network(self) -> None:
        # A cache with a valid jar, checksum, pom and pom checksum already on disk in M2_REPOSITORY
        # for every configured SDK must not fetch anything (not even maven-metadata.xml).
        versions = ("14-robolectric-10818077-i6", "13-robolectric-9030017-i6")
        for version in versions:
            self._populate_m2(version)

        # A curl that counts calls and fails, plus a no-op sleep so failures surface immediately.
        hits = self.dir / "curl-hits"
        _exec(
            self.bin / "curl",
            "#!/usr/bin/env bash\necho \"$*\" >> " + str(hits) + "\nexit 7\n",
        )
        _exec(self.bin / "sleep", "#!/usr/bin/env bash\nexit 0\n")

        proc = self.run_script()
        self.assertEqual(proc.returncode, 0, proc.stdout)
        calls = hits.read_text(encoding="utf-8").splitlines() if hits.is_file() else []
        self.assertEqual([], calls, "warm cache must make zero network calls: " + "\n".join(calls))
        for version in versions:
            self.assertIn(f"{version} already present", proc.stdout)
            self.assertEqual(self.jar_path(version).read_bytes(), self.jar_bytes, proc.stdout)

    def test_missing_pom_checksum_is_repaired(self) -> None:
        # Removing a cached .pom.sha512 makes the cache entry incomplete; the script must repair it.
        for version in ("14-robolectric-10818077-i6", "13-robolectric-9030017-i6"):
            self._populate_m2(version)
        pom_sha = (
            self.m2
            / "org/robolectric/android-all-instrumented/14-robolectric-10818077-i6"
            / "android-all-instrumented-14-robolectric-10818077-i6.pom.sha512"
        )
        pom_sha.unlink()

        proc = self.run_script()
        self.assertEqual(proc.returncode, 0, proc.stdout)
        self.assertTrue(pom_sha.is_file(), proc.stdout)
        self.assertEqual(pom_sha.read_text(encoding="utf-8").strip(), self.pom_sha, proc.stdout)

    def test_the_save_step_is_guarded(self) -> None:
        # The save step must not run on a warm cache hit (the key is immutable) and must not run
        # when the version step produced nothing.
        import yaml

        for name in ("build.yml", "lane-gate.yml"):
            steps = yaml.safe_load((ROOT / ".github/workflows" / name).read_text(encoding="utf-8"))
            save = next(
                s
                for job in steps["jobs"].values()
                for s in job["steps"]
                if s.get("name") == "Save Robolectric android-all jars"
            )
            restore = next(
                s
                for job in steps["jobs"].values()
                for s in job["steps"]
                if s.get("name") == "Restore Robolectric android-all jars"
            )
            self.assertEqual("robolectric-cache", restore.get("id"))
            self.assertIn("cache-hit", save.get("if", ""))
            self.assertIn("steps.robolectric.outputs.version", save.get("if", ""))

    def test_corrupted_cached_jar_is_refetched_and_repaired(self) -> None:
        for version in ("14-robolectric-10818077-i6", "13-robolectric-9030017-i6"):
            self._populate_m2(version)
        jar = self.jar_path("14-robolectric-10818077-i6")
        jar.write_bytes(b"corrupted-jar")

        proc = self.run_script()
        self.assertEqual(proc.returncode, 0, proc.stdout)
        self.assertEqual(jar.read_bytes(), self.jar_bytes, proc.stdout)

    def test_an_unknown_robolectric_version_fails(self) -> None:
        temp = self.dir / "unknown"
        (temp / "scripts").mkdir(parents=True)
        (temp / "app").mkdir()
        (temp / "app" / "build.gradle.kts").write_text(
            'testImplementation("org.robolectric:robolectric:9.9")\n', encoding="utf-8"
        )
        shutil.copy(SCRIPT, temp / "scripts" / "prefetch-robolectric.sh")
        proc = self.run_script(script=temp / "scripts" / "prefetch-robolectric.sh", cwd=temp)
        self.assertEqual(proc.returncode, 1, proc.stdout)
        self.assertIn("unknown Robolectric version", proc.stdout)


if __name__ == "__main__":
    unittest.main()
