"""2.3.7 (hd237-advice-approvals, step 2): one red test per plugin-side gap."""
import importlib.util
import unittest
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"


def load():
    spec = importlib.util.spec_from_file_location("advice_gaps", SOURCE)
    a = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(a)
    return a


a = load()


def row(**kw):
    base = dict(pane="writer", tab="t2", agent="other", cwd="/work", reason="Show folder",
                summary="List it", id="R-1", digest="a" * 64, command="look",
                status="open", cut=False, masked=False)
    base.update(kw)
    return base


def hermes_text():
    root = Path(__file__).resolve().parents[3]
    return (root / "app/src/test/resources/screens/hermes/sim/sim-approval.ansi").read_text()


class Gaps(unittest.TestCase):
    def test_masked_text_is_replaced(self):
        # Gap 2: ask with "the command is masked", never the text.
        got = a.request(row(command="deploy --token s3cret", masked=True))
        self.assertIsNotNone(got)
        self.assertEqual(got["command"], "the command is masked")
        self.assertTrue(got["masked"])

    def test_secret_text_is_replaced(self):
        got = a.request(row(command="login --password hunter2"))
        self.assertIsNotNone(got)
        self.assertEqual(got["command"], "the command is masked")
        self.assertTrue(got["masked"])

    def test_overlong_command_is_sent_cut(self):
        # Gap 3: send its start with cut true, never drop it silently.
        long = "x" * 9000
        got = a.request(row(command=long))
        self.assertIsNotNone(got)
        self.assertTrue(got["cut"])
        self.assertTrue(long.startswith(got["command"]))
        self.assertLessEqual(len(got["command"]), 8192)

    def test_hermes_approval_is_asked(self):
        # Gap 4: the hermes Dangerous Command box parses like other approvals.
        pane = dict(agent="hermes", tab="t", pane_id="p1", agent_status="blocked", revision=1)
        got = a.question(pane, hermes_text())
        self.assertIsNotNone(got)
        self.assertIn("touch demo-marker", got["question"] + got["context"])
        self.assertEqual(got["options"], ["Allow once", "Allow for this session",
                                          "Add to permanent allowlist", "Deny"])


if __name__ == "__main__":
    unittest.main()
