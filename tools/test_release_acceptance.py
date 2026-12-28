"""Exercise the release scripts with fake GitHub and Android transports."""

import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
APK = "release/HerdrDroid-2.2.17.apk"
TARGET = "a" * 40
DISPATCH = "b" * 40
APK_BYTES = b"candidate APK fixture"
DIGEST = hashlib.sha256(APK_BYTES).hexdigest()


class ReleaseAcceptanceTest(unittest.TestCase):
    def setUp(self):
        workspace = tempfile.TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.workspace = Path(workspace.name)
        apk = self.workspace / APK
        apk.parent.mkdir()
        apk.write_bytes(APK_BYTES)

    def bash(self, script, **env):
        return subprocess.run(
            ["bash", "-e", "-c", script],
            cwd=self.workspace,
            env={**os.environ, **env},
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            check=False,
        )

    def publish(self, added=None, reject_target=False):
        """Run the workflow's Create releases step. [added]: the commit that git log names as
        the one that added the APK; the dispatch commit is GITHUB_SHA."""
        workflow = (ROOT / ".github/workflows/release-apk.yml").read_text()
        yaml_script = workflow.split("      - name: Create releases\n", 1)[1].split("        run: |\n", 1)[1]
        # The workflow gained a second step after this one (2.3.10 smaller-update patches); the
        # script under test is only the Create releases step, so stop at the next step name.
        yaml_script = yaml_script.split("\n      - name: ", 1)[0]
        script = re.sub(r"^          ", "", yaml_script, flags=re.MULTILINE)
        return self.bash(
            '''
git() {
    if [[ "$1" == log ]]; then printf '%s\n' "$ADDED"; else cat "$FILES"; fi
}
gh() {
    if [[ "$*" == "release view "* ]]; then return 1; fi
    if [[ "$*" == "run list "* ]]; then
        if [[ " $* " == *" --commit $RECEIPT_COMMIT "* ]]; then echo 123; fi
        return 0
    fi
    if [[ "$*" == "run download "* ]]; then
        mkdir -p "${@: -1}"
        printf '%s\n' "$DIGEST" > "${@: -1}/accepted.sha256"
        return 0
    fi
    if [[ "$*" == "release create "* ]]; then
        local s="$*"
        s="${s#*--target }"
        printf '%s\n' "${s%% *}" >> release-attempts
        [[ " $* " != *" --target $TARGET "* || "$REJECT_TARGET" != true ]]
        return
    fi
    return 1
}
''' + script,
            FILES=APK, ADDED=added or TARGET, TARGET=TARGET, GITHUB_SHA=DISPATCH,
            GITHUB_EVENT_NAME="workflow_dispatch", DIGEST=DIGEST,
            REJECT_TARGET=str(reject_target).lower(),
        )

    def test_dispatch_uses_receipt_from_apk_commit_and_tags_that_commit(self):
        result = self.publish()
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertIn(TARGET, (self.workspace / "release-attempts").read_text())

    def test_apk_added_by_the_dispatch_commit_tags_that_commit(self):
        # The APK was added by this run's own commit: there is no earlier receipt commit to pin,
        # and the release is made on the dispatch commit it already has.
        result = self.publish(added=DISPATCH)
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertIn(DISPATCH, (self.workspace / "release-attempts").read_text())

    def test_refused_receipt_target_falls_back_to_the_dispatch_commit(self):
        # GitHub refuses a tag on some old commits (403 on the integration); the documented
        # fallback tags the run's own commit, which still carries the same committed APK.
        result = self.publish(reject_target=True)
        self.assertEqual(0, result.returncode, result.stdout)
        attempts = (self.workspace / "release-attempts").read_text().splitlines()
        self.assertEqual([TARGET, DISPATCH], attempts)

    def run_replay(self, status, instrumentation):
        (self.workspace / "release-acceptance-cases.txt").write_text(f"{status} Recorded directory picker\n")
        return self.bash(
            '''
adb() {
    case "$1 $2" in
        "shell pm") echo package:/data/app/base.apk ;;
        "pull /data/app/base.apk") cp "$APK" "$3" ;;
        "shell am") printf '%s\n' "$INSTRUMENTATION" ;;
        "install "*) ;;
        *) return 1 ;;
    esac
}
export -f adb
bash "$SCRIPT" "$APK" signed-test.apk
''',
            APK=APK, SCRIPT=str(ROOT / "tools/release-acceptance.sh"), INSTRUMENTATION=instrumentation,
        )

    def test_replay_is_verified_only_after_successful_instrumentation(self):
        result = self.run_replay("REPLAY", "OK (6 tests)")
        self.assertEqual(0, result.returncode, result.stdout)
        receipt = self.workspace / "out/release-acceptance"
        self.assertEqual(DIGEST, (receipt / "accepted.sha256").read_text().strip())
        self.assertEqual("COVERED Recorded directory picker\n", (receipt / "cases.txt").read_text())

    def test_replay_with_failed_instrumentation_has_no_receipt(self):
        result = self.run_replay("REPLAY", "FAILURES!!!")
        self.assertNotEqual(0, result.returncode, result.stdout)
        self.assertFalse((self.workspace / "out/release-acceptance/accepted.sha256").exists())

    def test_pending_case_blocks_receipt_even_after_instrumentation_passes(self):
        result = self.run_replay("PENDING", "OK (6 tests)")
        self.assertNotEqual(0, result.returncode, result.stdout)
        self.assertFalse((self.workspace / "out/release-acceptance/accepted.sha256").exists())

    def test_any_positive_test_count_is_accepted_and_zero_is_rejected(self):
        ok = self.run_replay("REPLAY", "OK (5 tests)")
        self.assertEqual(0, ok.returncode, ok.stdout)
        zero = self.run_replay("REPLAY", "OK (0 tests)")
        self.assertNotEqual(0, zero.returncode, zero.stdout)

    def test_pull_fallback_uses_exec_out_cat(self):
        (self.workspace / "release-acceptance-cases.txt").write_text("REPLAY Recorded case\n")
        result = self.bash(
            '''
adb() {
    case "$1 $2" in
        "shell pm") echo package:/data/app/base.apk ;;
        "pull /data/app/base.apk") return 1 ;;
        "exec-out cat") cat "$APK" ;;
        "shell am") printf '%s\n' "OK (5 tests)" ;;
        "install "*) ;;
        *) return 1 ;;
    esac
}
export -f adb
bash "$SCRIPT" "$APK" signed-test.apk
''',
            APK=APK, SCRIPT=str(ROOT / "tools/release-acceptance.sh"),
        )
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertEqual(DIGEST, (self.workspace / "out/release-acceptance/accepted.sha256").read_text().strip())


if __name__ == "__main__":
    unittest.main()
