"""2.3.10 (hd238-auto-answer, slice 1): default-off settings and eligibility.

settings() accepts the two new auto-answer keys (both default off, strict
bool). auto_answer_eligible() is the never-list gate the later send path
will call: "" when eligible, else a short reason. Queue-tool items never
reach it: kind is only "question" or "approval".
"""
import importlib.util
import unittest
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"


def load():
    spec = importlib.util.spec_from_file_location("advice_auto_answer", SOURCE)
    a = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(a)
    return a


a = load()

ON = {"auto_answer_questions": True, "auto_answer_approvals": True}


def question(**kw):
    base = dict(pane="writer", tab="t2", agent="other",
                question="Pick one yes no", options=["yes", "no"])
    base.update(kw)
    return base


def approval(**kw):
    base = dict(pane="writer", tab="t2", agent="other", cwd="/work",
                reason="Run it", summary="List it", id="R-1",
                digest="a" * 64, command="look",
                status="open", cut=False, masked=False)
    base.update(kw)
    return base


def suggestion_yes(**kw):
    base = dict(v=1, id="R-1", digest="a" * 64, answer="yes",
                by="lead", reason="Looks right.")
    base.update(kw)
    return base


def suggestion_pick(**kw):
    base = dict(v=2, pane="writer", question="Pick one yes no",
                answer=["yes"], by="lead", reason="First one.")
    base.update(kw)
    return base


class SettingsKeys(unittest.TestCase):
    def test_new_keys_default_off(self):
        cfg = a.settings({"mode": "always"})
        self.assertFalse(cfg.get("auto_answer_questions", False))
        self.assertFalse(cfg.get("auto_answer_approvals", False))

    def test_new_keys_accepted_when_bool(self):
        cfg = a.settings({"mode": "always", **ON})
        self.assertTrue(cfg["auto_answer_questions"])
        self.assertTrue(cfg["auto_answer_approvals"])

    def test_new_keys_reject_non_bool(self):
        with self.assertRaises(ValueError):
            a.settings({"mode": "always", "auto_answer_questions": "yes"})


class EligibilityToggles(unittest.TestCase):
    def test_questions_off_by_default(self):
        self.assertNotEqual(
            "", a.auto_answer_eligible({}, "question", question(),
                                       suggestion_pick(), False))

    def test_approvals_off_by_default(self):
        self.assertNotEqual(
            "", a.auto_answer_eligible({}, "approval", approval(),
                                       suggestion_yes(), False))

    def test_question_toggle_does_not_enable_approvals(self):
        cfg = {"auto_answer_questions": True}
        self.assertNotEqual(
            "", a.auto_answer_eligible(cfg, "approval", approval(),
                                       suggestion_yes(), False))

    def test_unknown_kind_never_eligible(self):
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "queue", approval(),
                                       suggestion_yes(), False))


class EligibilityRecommendations(unittest.TestCase):
    def test_eligible_approval(self):
        self.assertEqual(
            "", a.auto_answer_eligible(ON, "approval", approval(),
                                       suggestion_yes(), False))

    def test_eligible_question(self):
        self.assertEqual(
            "", a.auto_answer_eligible(ON, "question", question(),
                                       suggestion_pick(), False))

    def test_no_suggestion_is_left_out(self):
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "approval", approval(), None, False))

    def test_digest_mismatch_is_left_out(self):
        bad = suggestion_yes(digest="b" * 64)
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "approval", approval(), bad, False))

    def test_coordinators_own_request_is_left_out(self):
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "approval", approval(),
                                       suggestion_yes(), True))


class EligibilityNeverList(unittest.TestCase):
    def test_code_pattern_in_command_is_left_out(self):
        item = approval(command="deploy --token hunter2")
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "approval", item,
                                       suggestion_yes(), False))

    def test_masked_approval_is_left_out(self):
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "approval", approval(masked=True),
                                       suggestion_yes(), False))

    def test_cut_approval_is_left_out(self):
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "approval", approval(cut=True),
                                       suggestion_yes(), False))

    def test_question_without_options_is_left_out(self):
        item = question(question=["Type it"], options=[])
        sug = suggestion_pick(question=["Type it"])
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "question", item, sug, False))

    def test_question_pick_outside_options_is_left_out(self):
        sug = suggestion_pick(answer=["maybe"])
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "question", question(), sug, False))

    def test_always_allow_pick_is_left_out(self):
        item = question(question=["Pick one", "yes", "Always allow"],
                        options=["yes", "Always allow"])
        sug = suggestion_pick(question=["Pick one", "yes", "Always allow"],
                              answer=["Always allow"])
        self.assertNotEqual(
            "", a.auto_answer_eligible(ON, "question", item, sug, False))


class AutomaticWorker(unittest.TestCase):
    def test_switch_off_replaces_both_saved_flags(self):
        import tempfile
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as tmp, patch.object(a, "STATE", Path(tmp)):
            a.execute("config", dict(mode="always", **ON))
            cfg = a.execute("config", {"mode": "always"})
            self.assertFalse(cfg.get("auto_answer_questions"))
            self.assertFalse(cfg.get("auto_answer_approvals"))

    def test_minutes_are_bounded_integers(self):
        self.assertEqual(7, a.settings({"auto_minutes": 7})["auto_minutes"])
        for n in (0, -1, True, "7", 1441):
            with self.assertRaises(ValueError):
                a.settings({"auto_minutes": n})

    def test_only_explicit_single_keys(self):
        menu = "Pick a color?\n❯ 1. Blue\n  2. Green\nEnter to select"
        for agent in ("claude", "codex"):
            pane = dict(agent=agent, pane_id="p1", agent_status="blocked")
            self.assertEqual("2", a.auto_key(pane, menu, "Green", ON))
            for text in ("Split this job?", "Allow this command?", "Enter your code?"):
                self.assertIsNone(a.auto_key(pane, menu.replace("Pick a color?", text), "Green", ON))
            for pick in ("Always allow", "Type something", "Change mode"):
                self.assertIsNone(a.auto_key(pane, menu.replace("Green", pick), pick, ON))

    def test_command_uses_its_own_switch(self):
        pane = dict(agent="codex", pane_id="p1", agent_status="blocked")
        menu = ("Would you like to run the following command?\n$ pwd\n"
                "› 1. Yes, proceed (y)\n2. Yes, and always allow\nPress enter to confirm")
        self.assertIsNone(a.auto_key(pane, menu, "Yes, proceed (y)", {"auto_answer_questions": True}))
        self.assertEqual("y", a.auto_key(pane, menu, "Yes, proceed (y)", ON))
        self.assertIsNone(a.auto_key(pane, menu, "Yes, and always allow", ON))
        self.assertIsNone(a.auto_key(pane, menu.replace("pwd", "pwd …"), "Yes, proceed (y)", ON))


if __name__ == "__main__":
    unittest.main()
