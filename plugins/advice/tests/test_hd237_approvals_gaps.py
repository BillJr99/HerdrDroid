"""2.3.7 (hd237-advice-approvals, step 2): one red test per plugin-side gap."""
import importlib.util
import unittest
from unittest.mock import patch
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
    def test_masked_text_keeps_the_rest(self):
        # Gap 2 (2.3.24): hide only the value; a row the server already masked keeps its words.
        got = a.request(row(command="deploy --token s3cret", masked=True))
        self.assertIsNotNone(got)
        self.assertEqual(got["command"], "deploy --token •••")
        self.assertTrue(got["masked"])

    def test_secret_text_keeps_the_rest(self):
        got = a.request(row(command="login --password hunter2"))
        self.assertIsNotNone(got)
        self.assertEqual(got["command"], "login --password •••")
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



    def test_hidden_request_does_not_accept_yes_or_echo_metadata(self):
        for change in (dict(masked=True), dict(cut=True), dict(command="demo --token SAMPLE")):
            item = a.request(row(summary="ALPHA", reason="ALPHA", cwd="ALPHA", **change))
            with patch.object(a, "read", return_value=dict(item, v=1, answer="yes")):
                self.assertFalse(a.answered(item))
            if not item["cut"]:
                self.assertNotIn("ALPHA", str(item))
                self.assertNotIn("SAMPLE", str(item))

    def test_notice_budget_includes_headers_and_json(self):
        for text in ("x" * 9000, chr(96) * 8000):
            body, selected = a.notice([a.request(row(command=text))], dict(pane_id="lead", tab="lead"), True)
            self.assertEqual(1, len(selected))
            self.assertTrue(selected[0]["cut"])
            self.assertLessEqual(len(body), 8192)

    def test_telegram_and_unreadable_privacy(self):
        p = dict(agent="hermes", tab="Hermes-Telegram-2", label="worker", pane_id="p1")
        for lists in (None, (set(), set())):
            with patch.object(a, "private_lists", return_value=lists):
                self.assertFalse(a.allowed(p, {}, None))
                self.assertFalse(a.public_request(a.request(row(tab=p["tab"])), {}, {}, None))

    def test_telegram_aliases_and_masked_dialog_replies(self):
        p = dict(agent="hermes", tab="worker", label="worker", pane_id="p1", agent_status="blocked")
        with patch.object(a, "private_lists", return_value=(set(), set())):
            for alias in ("Hermes Telegram", "hermes_telegram", "hermes-telegram-2"):
                with self.subTest(alias=alias):
                    self.assertFalse(a.allowed(dict(p, tab=alias), {}, None))
        self.assertEqual(a.question(p, hermes_text(), worker=False), a.question(p, hermes_text(), worker=True))
        item = a.question(p, hermes_text().replace("touch demo-marker.txt", "demo --password SAMPLE"))
        self.assertIsNone(a.question(p, hermes_text().replace("touch demo-marker.txt", "demo --password SAMPLE"), worker=True))
        with patch.object(a, "read", return_value=dict(item, v=2, answer="Allow once")):
            self.assertFalse(a.answered(item))

    def test_hermes_history_and_changed_occupant(self):
        p = dict(agent="hermes", tab="t", pane_id="p1", agent_status="blocked", terminal_id="t1", state_change_seq=1)
        text = hermes_text()
        first = a.question(p, text)
        self.assertIsNotNone(first)
        self.assertIsNone(a.question(dict(p, agent_status="done"), text + "\nComplete."))
        for change in (dict(terminal_id="t2"), dict(state_change_seq=2)):
            self.assertNotEqual(first, a.question(dict(p, **change), text))
        self.assertEqual(first, a.question(p, "1. Old\n2. Earlier\n" + text))


if __name__ == "__main__":
    unittest.main()
