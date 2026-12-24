"""Small transcript fixes: claude_tasks skips vanished .output files, mask_shell truncates first.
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
    def test_huge_command_is_truncated_before_parsing(self):
        with tempfile.TemporaryDirectory() as home:
            t = load(home)
            import shlex
            seen = []
            real_split = shlex.split

            def recording(text, *args, **kwargs):
                seen.append(len(text))
                return real_split(text, *args, **kwargs)

            cmd = "run " + "x" * 200000
            with mock.patch("shlex.split", side_effect=recording):
                out = t.mask_shell(cmd, 240)
            self.assertTrue(seen)
            self.assertLessEqual(max(seen), 240)
            self.assertLessEqual(len(out), 241)
            self.assertTrue(out.startswith("run "))


if __name__ == "__main__":
    unittest.main(verbosity=1)
