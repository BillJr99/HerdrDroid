"""Tests for tools/ci/emulator_boot.sh using a fake adb on PATH."""

from __future__ import annotations

import os
import stat
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "tools" / "ci" / "emulator_boot.sh"
BUILD_YML = REPO_ROOT / ".github" / "workflows" / "build.yml"


def _write_executable(path: Path, body: str) -> None:
    path.write_text(body, encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


class EmulatorBootTest(unittest.TestCase):
    def _run_with_fake_adb(
        self,
        adb_script: str,
        test_cmd: list[str],
        *,
        extra_env: dict[str, str] | None = None,
        extra_tools: dict[str, str] | None = None,
    ) -> tuple[subprocess.CompletedProcess[str], Path, Path]:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        tmp_path = Path(tmp.name)
        bin_dir = tmp_path / "bin"
        bin_dir.mkdir()
        adb_log = tmp_path / "adb.log"
        restart_log = tmp_path / "restart.log"
        _write_executable(bin_dir / "adb", adb_script)
        for name, body in (extra_tools or {}).items():
            _write_executable(bin_dir / name, body)

        env = os.environ.copy()
        env["PATH"] = f"{bin_dir}:{env.get('PATH', '')}"
        env["FAKE_ADB_LOG"] = str(adb_log)
        env["FAKE_ADB_STATE_DIR"] = str(tmp_path)
        env["EMULATOR_BOOT_TIMEOUT"] = "1"
        env["EMULATOR_POLL_INTERVAL"] = "0"
        env["EMULATOR_RESTART_CMD"] = f"echo restarted >> '{restart_log}'"
        if extra_env:
            env.update(extra_env)

        proc = subprocess.run(
            ["bash", str(SCRIPT), *test_cmd],
            cwd=str(REPO_ROOT),
            env=env,
            capture_output=True,
            text=True,
            timeout=30,
        )
        return proc, adb_log, restart_log

    def test_adb_unreachable_once_then_fine_retries_once_and_exits_zero(self) -> None:
        adb_script = """#!/usr/bin/env bash
echo "$*" >> "$FAKE_ADB_LOG"
# The script waits on one device: drop the "-s <serial>" pair adb is given.
if [ "$1" = "-s" ]; then shift 2; fi
killed="$FAKE_ADB_STATE_DIR/killed"
case "$1" in
  kill-server)
    touch "$killed"
    exit 0
    ;;
  start-server)
    if [ ! -f "$killed" ]; then
      echo "Unable to connect to adb daemon on port: 5037" >&2
      exit 1
    fi
    exit 0
    ;;
  get-state)
    if [ ! -f "$killed" ]; then
      echo "Unable to connect to adb daemon on port: 5037" >&2
      exit 1
    fi
    echo "device"
    exit 0
    ;;
  shell)
    echo "1"
    exit 0
    ;;
esac
exit 0
"""
        tmp_marker = tempfile.NamedTemporaryFile(delete=False)
        tmp_marker.close()
        self.addCleanup(lambda: Path(tmp_marker.name).unlink(missing_ok=True))

        proc, adb_log, restart_log = self._run_with_fake_adb(
            adb_script,
            ["bash", "-c", f"echo ran >> '{tmp_marker.name}'; exit 0"],
        )
        self.assertEqual(proc.returncode, 0, f"stderr={proc.stderr}\nstdout={proc.stdout}")
        adb_calls = adb_log.read_text(encoding="utf-8").splitlines()
        self.assertEqual(adb_calls.count("kill-server"), 1)
        self.assertEqual(restart_log.read_text(encoding="utf-8").splitlines(), ["restarted"])
        self.assertEqual(Path(tmp_marker.name).read_text(encoding="utf-8").splitlines(), ["ran"])

    def test_adb_always_unreachable_retries_once_then_exits_nonzero(self) -> None:
        adb_script = """#!/usr/bin/env bash
echo "$*" >> "$FAKE_ADB_LOG"
# The script waits on one device: drop the "-s <serial>" pair adb is given.
if [ "$1" = "-s" ]; then shift 2; fi
if [ "$1" = "kill-server" ]; then
  exit 0
fi
echo "Unable to connect to adb daemon on port: 5037" >&2
exit 1
"""
        tmp_marker = tempfile.NamedTemporaryFile(delete=False)
        tmp_marker.close()
        self.addCleanup(lambda: Path(tmp_marker.name).unlink(missing_ok=True))

        proc, adb_log, restart_log = self._run_with_fake_adb(
            adb_script,
            ["bash", "-c", f"echo ran >> '{tmp_marker.name}'; exit 0"],
        )
        self.assertNotEqual(proc.returncode, 0)
        adb_calls = adb_log.read_text(encoding="utf-8").splitlines()
        self.assertEqual(adb_calls.count("kill-server"), 1)
        self.assertEqual(restart_log.read_text(encoding="utf-8").splitlines(), ["restarted"])
        self.assertEqual(Path(tmp_marker.name).read_text(encoding="utf-8"), "")

    def test_boot_timeout_retries_once_then_succeeds(self) -> None:
        adb_script = """#!/usr/bin/env bash
echo "$*" >> "$FAKE_ADB_LOG"
# The script waits on one device: drop the "-s <serial>" pair adb is given.
if [ "$1" = "-s" ]; then shift 2; fi
killed="$FAKE_ADB_STATE_DIR/killed"
case "$1" in
  kill-server)
    touch "$killed"
    exit 0
    ;;
  start-server)
    exit 0
    ;;
  get-state)
    echo "device"
    exit 0
    ;;
  shell)
    if [ ! -f "$killed" ]; then
      echo ""
      exit 0
    fi
    echo "1"
    exit 0
    ;;
esac
exit 0
"""
        proc, adb_log, restart_log = self._run_with_fake_adb(adb_script, ["true"])
        self.assertEqual(proc.returncode, 0, f"stderr={proc.stderr}\nstdout={proc.stdout}")
        adb_calls = adb_log.read_text(encoding="utf-8").splitlines()
        self.assertEqual(adb_calls.count("kill-server"), 1)
        self.assertEqual(restart_log.read_text(encoding="utf-8").splitlines(), ["restarted"])

    def test_real_test_failure_does_not_retry_and_preserves_exit_code(self) -> None:
        adb_script = """#!/usr/bin/env bash
echo "$*" >> "$FAKE_ADB_LOG"
# The script waits on one device: drop the "-s <serial>" pair adb is given.
if [ "$1" = "-s" ]; then shift 2; fi
case "$1" in
  start-server) exit 0 ;;
  get-state) echo "device"; exit 0 ;;
  shell) echo "1"; exit 0 ;;
esac
exit 0
"""
        tmp_marker = tempfile.NamedTemporaryFile(delete=False)
        tmp_marker.close()
        self.addCleanup(lambda: Path(tmp_marker.name).unlink(missing_ok=True))

        proc, adb_log, restart_log = self._run_with_fake_adb(
            adb_script,
            ["bash", "-c", f"echo ran >> '{tmp_marker.name}'; exit 42"],
        )
        self.assertEqual(proc.returncode, 42)
        adb_calls = adb_log.read_text(encoding="utf-8").splitlines()
        self.assertEqual(adb_calls.count("kill-server"), 0)
        self.assertFalse(restart_log.exists())
        self.assertEqual(Path(tmp_marker.name).read_text(encoding="utf-8").splitlines(), ["ran"])

    def test_emulator_is_found_under_android_home_when_not_on_path(self) -> None:
        """The GitHub runner puts only platform-tools on PATH, so the default `emulator` lookup misses.

        The AVD restart must use ${ANDROID_HOME}/emulator/emulator and fail loudly when that
        binary is missing, not return 0 having restarted nothing (review: the retry is a no-op).
        """
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        tmp_path = Path(tmp.name)
        sdk = tmp_path / "sdk"
        emulator_dir = sdk / "emulator"
        emulator_dir.mkdir(parents=True)
        emulator_log = tmp_path / "emulator.log"
        _write_executable(
            emulator_dir / "emulator",
            f"""#!/usr/bin/env bash
if [ "$1" = "-list-avds" ]; then
  echo test-avd
  exit 0
fi
echo "$@" >> '{emulator_log}'
exit 0
""",
        )
        adb_script = """#!/usr/bin/env bash
echo "$*" >> "$FAKE_ADB_LOG"
# The script waits on one device: drop the "-s <serial>" pair adb is given.
if [ "$1" = "-s" ]; then shift 2; fi
killed="$FAKE_ADB_STATE_DIR/killed"
case "$1" in
  kill-server)
    touch "$killed"
    exit 0
    ;;
  start-server)
    if [ ! -f "$killed" ]; then
      echo "Unable to connect to adb daemon on port: 5037" >&2
      exit 1
    fi
    exit 0
    ;;
  get-state)
    if [ ! -f "$killed" ]; then
      echo "Unable to connect to adb daemon on port: 5037" >&2
      exit 1
    fi
    echo "device"
    exit 0
    ;;
  shell)
    if [ ! -f "$killed" ]; then
      echo ""
      exit 0
    fi
    echo "1"
    exit 0
    ;;
esac
exit 0
"""
        proc, adb_log, restart_log = self._run_with_fake_adb(
            adb_script,
            ["true"],
            extra_env={
                "ANDROID_HOME": str(sdk),
                "EMULATOR_RESTART_CMD": "",
                "AVD_NAME": "test-avd",
            },
        )
        self.assertEqual(proc.returncode, 0, f"stderr={proc.stderr}\nstdout={proc.stdout}")
        # The emulator is launched in the background, so give it a moment to write its log.
        launched: list[str] = []
        for _ in range(50):
            if emulator_log.exists():
                launched = emulator_log.read_text(encoding="utf-8").splitlines()
                break
            time.sleep(0.02)
        # The real emulator under ANDROID_HOME ran with the AVD, not a PATH lookup that missed.
        self.assertEqual(
            launched,
            ["-avd test-avd -no-snapshot-load -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -camera-back none"],
        )
        self.assertFalse(restart_log.exists(), "EMULATOR_RESTART_CMD empty must not run a restart command")

    def test_missing_emulator_binary_fails_loudly(self) -> None:
        """A retry that restarts nothing is worse than a clear error: the second wait fails the same way."""
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        tmp_path = Path(tmp.name)
        sdk = tmp_path / "sdk"
        sdk.mkdir()
        adb_script = """#!/usr/bin/env bash
echo "$*" >> "$FAKE_ADB_LOG"
# The script waits on one device: drop the "-s <serial>" pair adb is given.
if [ "$1" = "-s" ]; then shift 2; fi
case "$1" in
  kill-server) exit 0 ;;
  *) echo "Unable to connect to adb daemon on port: 5037" >&2; exit 1 ;;
esac
exit 0
"""
        proc, adb_log, restart_log = self._run_with_fake_adb(
            adb_script,
            ["true"],
            extra_env={"ANDROID_HOME": str(sdk), "EMULATOR_RESTART_CMD": ""},
        )
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("emulator", proc.stderr.lower())
        self.assertFalse(restart_log.exists(), "no AVD restart runs without an emulator binary")

    def test_wait_targets_the_device_the_runner_launched(self) -> None:
        """android-emulator-runner exports EMULATOR_PORT; the wait must be about that device.

        The runner waits for the device itself before running `script`, so this script's wait is
        a second check on the same emulator the tests use, not on whatever adb happens to list
        (review: the script otherwise waits on a device that is not the one under test).
        """
        adb_script = """#!/usr/bin/env bash
echo "$*" >> "$FAKE_ADB_LOG"
if [ "$1" = "-s" ]; then shift 2; fi
case "$1" in
  start-server) exit 0 ;;
  get-state) echo "device"; exit 0 ;;
  shell) echo "1"; exit 0 ;;
esac
exit 0
"""
        proc, adb_log, _ = self._run_with_fake_adb(
            adb_script,
            ["true"],
            extra_env={"EMULATOR_PORT": "5556"},
        )
        self.assertEqual(proc.returncode, 0, f"stderr={proc.stderr}\nstdout={proc.stdout}")
        calls = adb_log.read_text(encoding="utf-8").splitlines()
        self.assertIn("-s emulator-5556 get-state", calls)
        self.assertNotIn("get-state", [c for c in calls if "-s emulator-5556" not in c])

    _RESTART_ADB = """#!/usr/bin/env bash
if [ "$1" = "-s" ]; then shift 2; fi
killed="$FAKE_ADB_STATE_DIR/killed"
case "$1" in
  kill-server) touch "$killed"; exit 0 ;;
  start-server|get-state) [ -f "$killed" ] || exit 1; [ "$1" = get-state ] && echo device; exit 0 ;;
  shell) [ -f "$killed" ] && echo 1; exit 0 ;;
esac
exit 0
"""

    @staticmethod
    def _kill_group(popen: subprocess.Popen) -> None:
        try:
            os.killpg(popen.pid, 9)
        except ProcessLookupError:
            pass

    def _restart_run(self, avd: str, procs: dict[str, list[str]]):
        """Run a real restart with fake emulator processes; returns (proc, alive-by-key, tmp dir)."""
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        tmp_path = Path(tmp.name)
        emulator_dir = tmp_path / "sdk" / "emulator"
        emulator_dir.mkdir(parents=True)
        _write_executable(emulator_dir / "emulator", "#!/usr/bin/env bash\nexit 0\n")
        fake_dir = tmp_path / "fake"
        fake_dir.mkdir()
        sleeper = fake_dir / "emulator-wrapper"
        _write_executable(sleeper, "#!/usr/bin/env bash\nsleep 300\n")
        # A wrapper process and a qemu process each carry the AVD on their command line.
        qemu = fake_dir / "qemu-system-x86_64"
        _write_executable(qemu, "#!/usr/bin/env bash\nsleep 300\n")
        started = {}
        for key, args in procs.items():
            exe = qemu if key.startswith("qemu") else sleeper
            started[key] = subprocess.Popen([str(exe), *args], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                         start_new_session=True)
            self.addCleanup(self._kill_group, started[key])
        time.sleep(0.3)
        env = {
            "ANDROID_HOME": str(tmp_path / "sdk"),
            "EMULATOR_RESTART_CMD": "",
            "AVD_NAME": avd,
            "TMPDIR": str(tmp_path),
            "RUNNER_TEMP": "",
        }
        proc, _, _ = self._run_with_fake_adb(self._RESTART_ADB, ["true"], extra_env=env)
        time.sleep(0.3)
        alive = {key: p.poll() is None for key, p in started.items()}
        return proc, alive, tmp_path

    def test_restart_kills_both_wrapper_and_qemu_shapes_of_only_that_avd(self) -> None:
        procs = {
            "wrapper": ["-avd", "test-avd", "-no-window"],
            "qemu": ["-avd", "test-avd"],
            "other": ["-avd", "other-avd"],
            "prefix": ["-avd", "test-avd2"],
        }
        proc, alive, _ = self._restart_run("test-avd", procs)
        self.assertEqual(proc.returncode, 0, f"stderr={proc.stderr}")
        self.assertEqual(alive, {"wrapper": False, "qemu": False, "other": True, "prefix": True})

    def test_restart_treats_avd_name_as_fixed_text_not_regex(self) -> None:
        procs = {"wrapper": ["-avd", "test-avd"], "qemu": ["-avd", "tXst-avd"]}
        proc, alive, _ = self._restart_run("t.st-avd", procs)
        self.assertEqual(proc.returncode, 0, f"stderr={proc.stderr}")
        self.assertEqual(alive, {"wrapper": True, "qemu": True})

    def test_restart_logs_to_one_file_per_avd_not_one_per_retry(self) -> None:
        _, _, tmp_path = self._restart_run("test-avd", {})
        self.assertEqual(sorted(p.name for p in tmp_path.glob("emulator-retry*")), ["emulator-retry-test-avd.log"])

    def test_workflow_invokes_emulator_boot_script(self) -> None:
        content = BUILD_YML.read_text(encoding="utf-8")
        # Pinned to the emulator runner's `script:` line, not a comment that merely names the file.
        self.assertRegex(content, r"(?m)^\s*script: bash tools/ci/emulator_boot\.sh ")


if __name__ == "__main__":
    unittest.main()
