"""2.3.7 (hd237-advice-approvals, step 1): every queue request kind through request()/notice().

Each row is one kind; the test runs it and records asked or the reason it is
left out. Per-agent dialog texts join this table once inventoried.
"""
import importlib.util
import json
import unittest
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"


def load():
    spec = importlib.util.spec_from_file_location("advice_table", SOURCE)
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


class ApprovalsTable(unittest.TestCase):
    def test_normal_row_is_asked(self):
        got = a.request(row())
        self.assertIsNotNone(got)
        self.assertEqual(got["command"], "look")
        self.assertFalse(got["masked"])

    def test_non_open_bad_id_blank_command_are_left_out(self):
        self.assertIsNone(a.request(row(status="decided")))
        self.assertIsNone(a.request(row(id="bad id!")))
        self.assertIsNone(a.request(row(digest="xyz")))
        self.assertIsNone(a.request(row(command="   ")))

    def test_sensitive_reason_and_summary_are_blanked(self):
        got = a.request(row(reason="the password hunter2", summary="api_key=abc123"))
        self.assertIsNotNone(got)
        self.assertEqual(got["reason"], "")
        self.assertEqual(got["summary"], "")
        self.assertEqual(got["command"], "look")

    def test_command_over_8192_is_sent_cut(self):
        # Step 2 gap 3: send its start with cut true instead of dropping it.
        got = a.request(row(command="x" * 8193))
        self.assertIsNotNone(got)
        self.assertTrue(got["cut"])
        self.assertTrue(got["command"] and ("x" * 9000).startswith(got["command"]))

    def test_masked_command_keeps_the_rest(self):
        # Step 2 gap 2 (2.3.24): hide only the value, keep the rest of the command.
        got = a.request(row(command="deploy --token s3cret", masked=True))
        self.assertIsNotNone(got)
        self.assertEqual(got["command"], "deploy --token •••")
        self.assertTrue(got["masked"])

    def test_secret_word_in_command_keeps_the_rest(self):
        # Step 2 gap 2, same rule on both sides.
        got = a.request(row(command="login --password hunter2"))
        self.assertIsNotNone(got)
        self.assertEqual(got["command"], "login --password •••")
        self.assertTrue(got["masked"])

    def test_cut_flag_survives(self):
        got = a.request(row(cut=True))
        self.assertIsNotNone(got)
        self.assertTrue(got["cut"])

    def test_notice_keeps_a_fitting_row(self):
        target = {"pane_id": "p1", "tab": "lead"}
        body, selected = a.notice([dict(row(), question="x", options=[])], target)
        self.assertEqual(len(selected), 1)
        self.assertIn("R-1", body)

    def test_notice_drops_a_row_that_fits_no_notice(self):
        # Today the row is left out of this notice; step 2 sends its start instead.
        target = {"pane_id": "p1", "tab": "lead"}
        big = dict(row(id="R-9"), command="y" * 8000, question="x", options=[])
        body, selected = a.notice([big], target)
        self.assertEqual(selected, [])
        self.assertNotIn("R-9", body)

    # One approval capture per agent; the plugin asks (dict) or the row says why not.
    AGENTS = ["agy", "claude", "codex", "copilot", "grok", "hermes", "junie",
              "kiro", "omp", "opencode", "pi", "vibe"]

    def capture(self, agent):
        name = {"hermes": "sim-approval", "opencode": "permission"}.get(agent, "approval")
        root = Path(__file__).resolve().parents[3]
        return (root / "app/src/test/resources/screens" / agent / "sim" / (name + ".ansi")).read_text()

    def pane(self, agent):
        return dict(agent=agent, tab="t", pane_id="p1", agent_status="blocked", revision=1)

    def test_worker_asks_unrestricted_permissions_with_same_id_and_digest(self):
        for agent in self.AGENTS:
            with self.subTest(agent=agent):
                phone = a.question(self.pane(agent), self.capture(agent), worker=False)
                worker = a.question(self.pane(agent), self.capture(agent), worker=True)
                if phone and phone.get("restricted"):
                    self.assertIsNone(worker)
                else:
                    self.assertEqual(phone, worker)

    def test_every_agent_capture_is_asked_or_names_its_drop(self):
        asked, dropped = [], []
        for agent in self.AGENTS:
            try:
                got = a.question(self.pane(agent), self.capture(agent))
            except FileNotFoundError:
                dropped.append((agent, "no capture file"))
                continue
            (asked if got else dropped).append((agent, got["question"][:40] if got else "dialog() None"))
        print("\nasked: " + json.dumps(asked))
        print("dropped: " + json.dumps(dropped))
        self.assertEqual([n for n, _ in dropped], [])


if __name__ == "__main__":
    unittest.main()
