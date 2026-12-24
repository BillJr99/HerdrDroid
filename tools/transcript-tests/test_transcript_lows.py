"""Small transcript fixes: claude_tasks skips vanished .output files, mask_shell masks before it cuts.
Run: python3 -I tools/transcript-tests/test_transcript_lows.py"""
import json
import os
import sys
import tempfile
import types
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "transcript.py")


def load(home):
    os.environ["HOME"] = home
    with open(SCRIPT) as fh:
        src = fh.read().rstrip()
    assert src.endswith("main()")
    mod = types.ModuleType("transcript_under_test")
    mod.__file__ = SCRIPT
    exec(compile(src[: -len("main()")], SCRIPT, "exec"), mod.__dict__)
    mod.HOME = home
    return mod


class ClaudeTasks(unittest.TestCase):
    def test_vanished_output_file_is_skipped(self):
        with tempfile.TemporaryDirectory() as home:
            t = load(home)
            cwd = "/w/proj"
            log = os.path.join(home, "sess-%d.jsonl" % os.getpid())
            with open(log, "w") as fh:
                fh.write("{}\n")
            tdir = t.claude_task_dir(cwd, log)
            os.makedirs(tdir, exist_ok=True)
            target = os.path.join(tdir, "abc.output")
            with open(target, "w") as fh:
                fh.write("x")
            self.addCleanup(os.unlink, target)
            real_stat = os.stat

            def flaky_stat(path, *args, **kwargs):
                if os.path.realpath(path) == os.path.realpath(target):
                    raise FileNotFoundError(path)
                return real_stat(path, *args, **kwargs)

            with mock.patch("os.stat", side_effect=flaky_stat):
                rows = t.claude_tasks(cwd, log, [])
            self.assertEqual(rows, [])


class MaskShell(unittest.TestCase):
    def test_a_secret_at_the_cut_shows_no_part_of_itself(self):
        """Mask first, then cut: half a token no longer looks like one."""
        with tempfile.TemporaryDirectory() as home:
            t = load(home)
            secret = "gh" + "p_" + "Q7" * 18
            for pad in range(170, 240):
                out = t.mask_shell("echo " + "x" * pad + " " + secret, 240)
                self.assertNotIn("Q7Q7", out, pad)
                out = t.mask_shell("echo " + "x" * pad + " PASSWORD='" + "two words " * 9 + "'", 240)
                self.assertNotIn("two words", out, pad)


if __name__ == "__main__":
    unittest.main(verbosity=1)
