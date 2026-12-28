"""hd236 B4/B6: a pi pane owns its own log, not another pane's newer one in the same folder.
Run: python3 -I tools/transcript-tests/test_pi_live_session.py"""
import json
import os
import sys
import tempfile
import time
import types
import unittest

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


class PiLiveSession(unittest.TestCase):
    def setUp(self):
        self._home = tempfile.TemporaryDirectory()
        self.home = self._home.name
        self.t = load(self.home)
        self.cwd = "/w/proj"
        self.now = int(time.time())
        self.t.pane_procs = lambda pane: ([{"age": self.now - self.started}], set())

    def tearDown(self):
        self._home.cleanup()

    def log(self, sid, began, wrote=None, agent="pi"):
        root = (".pi", "agent") if agent == "pi" else (".omp", "agent")
        folder = os.path.join(self.home, *root, "sessions", self.t.pi_folder_names(self.cwd)[0])
        os.makedirs(folder, exist_ok=True)
        path = os.path.join(folder, "%d_%s.jsonl" % (began * 1000, sid))
        with open(path, "w") as fh:
            fh.write(json.dumps({"type": "session", "timestamp": began * 1000, "id": sid}) + "\n")
        when = (wrote if wrote is not None else began) * 1000
        os.utime(path, (when / 1000.0, when / 1000.0))
        return path

    def live(self, hsid):
        return self.t.live_session("pi", self.cwd, "pane", hsid)

    def test_two_panes_in_one_folder_each_get_their_own_log(self):
        a, b = "a" * 32, "b" * 32
        self.started = self.now - 100
        la = self.log(a, self.now - 90)
        lb = self.log(b, self.now - 40)
        self.assertEqual(la, self.live(a)["ref"])
        self.assertEqual(lb, self.live(b)["ref"])

    def test_a_continued_older_session_is_kept_when_it_is_still_written(self):
        old, other = "c" * 32, "d" * 32
        self.started = self.now - 100
        kept = self.log(old, self.now - 300, wrote=self.now - 5)
        newer = self.log(other, self.now - 90)
        self.assertEqual(kept, self.live(old)["ref"])
        self.assertNotEqual(newer, self.live(old)["ref"])

    def test_a_real_restart_with_one_new_log_takes_the_new_log(self):
        old, new = "e" * 32, "f" * 32
        self.started = self.now - 100
        stale = self.log(old, self.now - 300, wrote=self.now - 150)
        fresh = self.log(new, self.now - 90)
        got = self.live(old)
        self.assertEqual(fresh, got["ref"])
        self.assertNotEqual(stale, got["ref"])

    def test_a_restart_with_two_candidates_guesses_nothing(self):
        old, n1, n2 = "1" * 32, "2" * 32, "3" * 32
        self.started = self.now - 100
        stale = self.log(old, self.now - 300, wrote=self.now - 150)
        self.log(n1, self.now - 90)
        self.log(n2, self.now - 80)
        got = self.live(old)
        self.assertEqual(stale, got["ref"])
        self.assertNotEqual("pi-live", got["how"])

    def test_an_unknown_session_with_two_fresh_logs_guesses_nothing(self):
        self.started = self.now - 100
        self.log("2" * 32, self.now - 90)
        self.log("3" * 32, self.now - 80)
        self.assertIsNone(self.live("5" * 32))

    def test_an_unknown_session_with_one_fresh_log_takes_it(self):
        new = "4" * 32
        self.started = self.now - 100
        fresh = self.log(new, self.now - 90)
        self.assertEqual(fresh, self.live("5" * 32)["ref"])


if __name__ == "__main__":
    unittest.main(verbosity=1)
