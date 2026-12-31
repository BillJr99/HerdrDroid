"""Automatic choices and worker lifecycle with simulated panes."""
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

    def test_submit_reviews_match_the_phone(self):
        import json
        p = dict(agent="claude", pane_id="p1", agent_status="blocked")
        fixture = SOURCE.parents[2] / "app/src/test/resources/submit-reviews-2322.json"
        for case in json.loads(fixture.read_text()):
            with self.subTest(review=case["question"]):
                text = case["screen"]
                self.assertEqual(case["question"], a.question(p, text)["question"])
                self.assertIsNone(a.auto_key(p, text, "Submit answers", {}))
                self.assertEqual("1", a.auto_key(p, text, "Submit answers", ON))
                self.assertIsNone(a.auto_key(p, text.replace("→ SQLite", "→ ").replace("  SQLite", "  "), "Submit answers", ON))

    def test_final_review_requires_the_question_switch_and_all_answers(self):
        p = dict(agent="claude", pane_id="p1", agent_status="blocked")
        for review in ("← ☒ Color  ☒ Font  ✔ Submit →\nReview your answers\n● Color\n→ Blue\n● Font\n→ Sans\nReady to submit your answers?",
                       "Ask  Color ✔   Font ✔   Submit\nColor:  Blue\nFont:   Sans"):
            text = review + "\n❯ 1. Submit answers\n  2. Cancel"
            def key(frame, cfg):
                return a.auto_key(p, frame, "Submit answers", cfg)
            self.assertIsNone(key(text, {}))
            self.assertIsNone(key(text, dict(auto_answer_approvals=True)))
            self.assertEqual("1", key(text, dict(auto_answer_questions=True)))
            old = a.question(p, text)
            self.assertIn("Blue", old["question"])
            self.assertNotEqual(old["digest"], a.question(p, text.replace("Blue", "Red"))["digest"])
            for bad in ("Not answered", "…", "Some questions are unanswered"):
                self.assertIsNone(key(text.replace("Blue", bad), ON))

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


class Lifecycle(unittest.TestCase):
    def setUp(self):
        import json
        import tempfile
        from unittest.mock import patch
        self.a = load()
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.a.STATE = root
        self.a.STARTUP = root / "setup"
        self.a.COORD = root / "lead"
        self.a.HOLDS = root / "holds"
        self.a.SUGGESTIONS = root / "suggestions"
        self.a.SUGGESTIONS.mkdir()
        self.a.save("lead", dict(version=1, coordinator="lead"))
        self.cfg = dict(mode="always", auto_answer_questions=True, auto_minutes=3)
        self.a.execute("config", self.cfg)
        self.panes = {name: dict(pane_id=name, tab=name, label=name, agent="claude", terminal_id=name,
                                 state_change_seq=42, agent_status="blocked" if name == "writer" else "idle")
                      for name in ("lead", "writer")}
        self.text = "Pick a color?\n❯ 1. Blue\n  2. Green\nEnter to select"
        self.a.tool = lambda *args, **kwargs: None
        self.a.private_lists = lambda: ([], [])
        self.a.private_error = lambda: ""
        self.a.snapshot = lambda _: self.panes
        self.a.screen = lambda _, pid: self.text if pid == "writer" else "Ready.\n❯"
        self.a.call = lambda *args: self.fail("unexpected live call")
        self.notices = []
        self.a.submit = lambda args, heartbeat: self.notices.append(args[-1]) or True
        self.w = self.a.Worker()
        self.clock = self.enterContext(patch.object(self.a, "auto_clock", return_value=("boot", 1000)))
        self.send = self.enterContext(patch.object(self.a, "send_choice"))
        self.w.step(1000)
        item = self.w.questions["writer"]
        notice = next(json.loads(line) for line in self.notices[0].splitlines() if line.startswith("{"))
        self.word = notice["auto_word"]
        self.suggestion = dict(item, v=2, by="lead", answer="Green", reason="A choice.")
        self.path = self.a.SUGGESTIONS / (item["id"] + ".json")

    def step(self, tick, boot="boot"):
        self.clock.return_value = (boot, tick)
        self.w.step(tick)
        return self.a.info()["automatic"].get("writer")

    def recommend(self):
        import json
        self.path.write_text(json.dumps(dict(self.suggestion, auto_word=self.word)))
        return self.step(1200)

    def test_exact_advice_waits_two_minutes_then_sends_once(self):
        import json
        self.path.write_text(json.dumps(self.suggestion))
        self.assertIsNone(self.step(1180))
        self.assertEqual(120, self.recommend()["remaining"])
        self.assertEqual(1, self.step(1319)["remaining"])
        self.assertIsNone(self.step(1320))
        self.w = self.a.Worker()
        self.step(1400)
        self.send.assert_called_once_with(self.w.herdr, "writer", "2")
        self.assertEqual("Green", self.a.info()["auto_history"][-1]["answer"])

    def test_changed_bytes_restart_timer(self):
        self.recommend()
        self.path.write_text(self.path.read_text() + " ")
        self.assertEqual(120, self.step(1320)["remaining"])
        self.send.assert_not_called()

    def test_keep_waiting_persists(self):
        token = self.recommend()["id"]
        self.a.execute("keep-waiting", {"id": token})
        self.w = self.a.Worker()
        self.assertIsNone(self.step(1500))
        self.send.assert_not_called()

    def test_draft_blocks_dispatch(self):
        self.recommend()
        self.panes["writer"]["draft"] = True
        self.assertIsNone(self.step(1400))
        self.send.assert_not_called()

    def test_reboot_cannot_reuse_word(self):
        self.recommend()
        self.assertIsNone(self.step(1400, "other"))
        self.send.assert_not_called()


    def test_private_source_or_adviser_cancels_timer(self):
        self.recommend()
        for name in ("writer", "lead"):
            self.a.private_lists = lambda: ([name], [])
            self.assertIsNone(self.step(1500))
            self.send.assert_not_called()

    def test_new_occupant_does_not_inherit_advice(self):
        self.recommend()
        self.panes["writer"]["terminal_id"] = "new"
        self.assertIsNone(self.step(1500))
        self.send.assert_not_called()

    def test_readback_failure_consumes_the_attempt(self):
        self.recommend()
        def fail_read(*args):
            if self.send.called:
                raise OSError("lost connection")
            return self.text if args[-1] == "writer" else "Ready."
        self.a.screen = fail_read
        with self.assertRaises(OSError):
            self.step(1500)
        self.a.screen = lambda *args: self.text
        self.w = self.a.Worker()
        self.step(1600)
        self.send.assert_called_once()
        self.assertFalse(self.a.info()["auto_history"][-1]["cleared"])

    def test_last_screen_change_blocks_input(self):
        self.recommend()
        original = self.a.screen
        count = 0
        def screen(herdr, pid):
            nonlocal count
            count += pid == "writer"
            return "New prompt" if count >= 3 else original(herdr, pid)
        self.a.screen = screen
        self.step(1320)
        self.send.assert_not_called()

    def test_rejects_bad_author_and_earlier_word(self):
        self.suggestion["by"] = "other"
        self.assertIsNone(self.recommend())
        self.suggestion["by"] = "lead"
        self.word = "old"
        self.assertIsNone(self.recommend())
        self.send.assert_not_called()

    def test_hold_on_source_cancels_send(self):
        self.recommend()
        self.a.save("holds", {"limit/writer": {"sticky": True}})
        self.step(1500)
        self.send.assert_not_called()

    def test_unknown_permissions_and_persistent_grants_never_use_question_switch(self):
        for prompt, label in (("Would you like to delete files?", "Yes"),
                              ("Choose a scope?", "For all future requests"),
                              ("Select one?", "Do not ask again"),
                              ("Choose?", "Start all three")):
            menu = prompt + "\n1. " + label + "\n2. No\nEnter to select"
            self.assertIsNone(self.a.auto_key(self.panes["writer"], menu, label, ON))

    def test_android_screen_fixtures_only_direct_keys(self):
        screens = SOURCE.parents[2] / "app/src/test/resources/screens"
        for agent, fixture, choice, key in [
            ("claude", "derived-2.2.8-corpus/019-claude-bash-permission.txt", "Yes", "1"),
            ("codex", "derived-1.4.9/0201-run-command-session-only-and-skip-varian.txt", "Yes, proceed (y)", "y"),
            ("opencode", "derived-1.4.9/0701-permission-prompt-all-tools.txt", "Allow once", None),
        ]:
            with self.subTest(agent=agent):
                text = (screens / agent / fixture).read_text()
                pane = dict(self.panes["writer"], agent=agent)
                self.assertEqual(key, self.a.auto_key(pane, text, choice, ON))
                self.assertIsNone(self.a.auto_key(pane, text, choice, {"auto_answer_questions": True}))

    def test_no_delegation_or_destructive_question_can_issue_a_word(self):
        for prompt, label in (("Divide this job between three agents?", "Yes"),
                              ("Delete the selected files?", "Yes"),
                              ("Which agents should share the work?", "Alice and Bob"),
                              ("Pick an action?", "Distribute the work")):
            self.text = prompt + "\n1. " + label + "\n2. No\nEnter to select"
            self.panes["writer"]["state_change_seq"] += 1
            self.step(1300)
            self.assertNotIn("writer", self.w.words, prompt)
            self.step(1800)
            self.send.assert_not_called()

    def delayed(self, change):
        from contextlib import contextmanager
        original = self.a.auto_lock
        token = self.recommend()["id"]

        @contextmanager
        def late():
            with original():
                change(token)
                yield
        self.a.auto_lock = late
        self.step(1400)
        self.send.assert_not_called()
        self.assertEqual([], self.a.info()["auto_history"])

    def test_draft_during_lock(self):
        self.delayed(lambda _: self.panes["writer"].update(draft=True))

    def test_terminal_during_lock(self):
        self.delayed(lambda _: self.panes["writer"].update(terminal_id="changed"))

    def test_pause_during_lock(self):
        self.delayed(lambda _: self.a.save("lead", dict(version=1, coordinator="lead", paused=True)))

    def test_veto_during_lock_leaves_no_history(self):
        self.delayed(lambda token: self.a.save("auto-veto", {token: True}))

    def test_preexisting_hold_prevents_word(self):
        self.a.save("holds", {"limit/writer": {"sticky": True}})
        self.step(1200)
        self.assertFalse(self.w.words)

    def test_two_phones_preserve_remote_config_until_explicit_off(self):
        self.assertTrue(self.a.info()["auto_answer_questions"])
        self.assertEqual(3, self.a.info()["auto_minutes"])
        self.a.execute("config", dict(mode="always", preserve_auto=True))
        self.assertTrue(self.a.info()["auto_answer_questions"])
        self.a.execute("config", dict(mode="always", auto_answer_questions=False, auto_answer_approvals=False))
        self.assertFalse(self.a.info()["auto_answer_questions"])
        self.a.execute("config", dict(mode="always", preserve_auto=True))
        self.assertFalse(self.a.info()["auto_answer_questions"])

if __name__ == "__main__":
    unittest.main()
