"""The loop plugin's server program, against a scripted herdr."""
import importlib.util
import json
import os
from pathlib import Path
import stat
import unittest

PLUGIN = Path(__file__).resolve().parents[1]
REPO = Path(__file__).resolve().parents[3]
FAKE = Path(__file__).resolve().parent / "fake_herdr.py"
spec = importlib.util.spec_from_file_location("loop", PLUGIN / "loop.py")
loop = importlib.util.module_from_spec(spec)
spec.loader.exec_module(loop)

EMPTY = "● Reading the sample file.\n\n────────\n❯ \n────────\n  claude-3.7 · 3 background tasks\n"
DRAFT = "● Reading the sample file.\n\n────────\n❯ half a message\n────────\n  claude-3.7\n"
NOBOX = "● Reading the sample file.\n  no box on this screen\n"
ANSI = __import__("re").compile(r"\x1b\[[0-9;?]*[a-zA-Z]")


class Rig(unittest.TestCase):
    def setUp(self):
        import tempfile
        self.tmp = tempfile.TemporaryDirectory()
        self.home = Path(self.tmp.name)
        self.fake = self.home / "fake"
        self.fake.mkdir()
        loop.HOME = self.home
        loop.STATE = self.home / "state"
        loop.LOOPS = loop.STATE / "loops"
        loop.CONFIG = self.home / "agent-startup.json"
        os.environ["HERDR_BIN_PATH"] = str(FAKE)
        os.environ["FAKE_HERDR_HOME"] = str(self.fake)
        loop.STATE.mkdir(parents=True, mode=0o700, exist_ok=True)
        (loop.STATE / "token").write_text("T\n", encoding="utf-8")
        self.pane("idle")

    def tearDown(self):
        self.tmp.cleanup()

    def pane(self, status="idle", agent="claude", pane="w1:p1", tab="t1", label="claude",
             terminal="t1", session="s1"):
        snap = {"result": {"snapshot": {
            "tabs": [{"tab_id": tab, "label": label}],
            "panes": [{"pane_id": pane, "label": label}],
            "agents": [{"pane_id": pane, "tab_id": tab, "agent": agent, "agent_status": status,
                        "terminal_id": terminal,
                        "agent_session": {"kind": "id", "value": session, "agent": agent}}],
        }}}
        (self.fake / "snapshot.json").write_text(json.dumps(snap), encoding="utf-8")

    def screen(self, text=EMPTY):
        (self.fake / "screen.txt").write_text(text, encoding="utf-8")

    def config(self, data):
        loop.CONFIG.write_text(json.dumps(data), encoding="utf-8")

    def reset(self):
        for name in ("snapshots", "reads"):
            (self.fake / name).unlink(missing_ok=True)

    def typed(self):
        path = self.fake / "typed.txt"
        if not path.exists():
            return []
        return [line.split("\t", 1)[1].rstrip("\n") for line in path.read_text().splitlines() if "\t" in line]

    def start(self, **over):
        data = dict(token="T", pane="w1:p1", prompt="Status?", rounds=3)
        data.update(over)
        return loop.execute("start", data)

    def loops(self):
        return loop.execute("list", {})["loops"]

    def once(self):
        return loop.execute("once", {})


class ProgramCommands(Rig):
    """Point 1: the program user-loop answers start, list, stop, info, once."""

    def test_start_requires_token(self):
        with self.assertRaises(loop.Failure) as bad:
            self.start(token="")
        self.assertEqual("token", bad.exception.response["error"]["code"])
        with self.assertRaises(loop.Failure):
            self.start(token="wrong")
        self.assertEqual([], self.loops())

    def test_start_list_info_stop_once(self):
        self.screen()
        started = self.start()
        self.assertEqual("w1:p1", started["loop"]["pane"])
        self.assertEqual(1, len(self.loops()))
        info = loop.execute("info", {})
        self.assertEqual(1, info["loops"])
        self.assertTrue(info["token"])
        self.assertFalse(info["running"])
        self.reset()
        self.assertEqual(1, self.once()["rounds"])
        self.assertEqual(["Status?"], self.typed())
        loop.execute("stop", {"pane": "w1:p1"})
        self.assertEqual([], self.loops())

    def test_info_is_read_only(self):
        self.screen()
        self.start()
        before = (loop.LOOPS / "w1:p1.json").read_bytes()
        loop.execute("info", {})
        self.assertEqual(before, (loop.LOOPS / "w1:p1.json").read_bytes())


class Readiness(Rig):
    """Point 2: only the idle, empty, question-free pane of the same occupant gets the prompt."""

    def test_idle_empty_same_agent_types(self):
        self.screen()
        self.start()
        self.reset()
        self.assertEqual({"rounds": 1, "skipped": 0, "stopped": 0}, self.once())
        self.assertEqual(["Status?"], self.typed())

    def test_busy_blocked_and_draft_are_skipped(self):
        for status, text in (("working", EMPTY), ("blocked", EMPTY), ("idle", DRAFT)):
            with self.subTest(status=status):
                self.pane(status)
                self.screen(text)
                self.start()
                self.reset()
                result = self.once()
                self.assertEqual(0, result["rounds"])
                self.assertEqual(1, result["skipped"])
                self.assertEqual([], self.typed())
                loop.execute("stop", {"pane": "w1:p1"})

    def test_agent_or_session_changed_is_skipped(self):
        self.screen()
        self.start()
        self.pane("idle", session="s2")
        self.reset()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())

    def test_pane_gone_stops_the_loop(self):
        self.screen()
        self.start()
        (self.fake / "snapshot.json").write_text(json.dumps({"result": {"snapshot": {
            "tabs": [], "panes": [], "agents": []}}}), encoding="utf-8")
        self.reset()
        self.assertEqual(1, self.once()["stopped"])
        self.assertEqual([], self.loops())

    def test_slash_prompt_refused_at_start(self):
        self.screen()
        for prompt in ("/clear", "!shell", "#memory", " /clear"):
            with self.subTest(prompt=prompt):
                with self.assertRaises(loop.Failure) as bad:
                    self.start(prompt=prompt)
                self.assertEqual("prompt", bad.exception.response["error"]["code"])
        self.assertEqual([], self.loops())

    def test_control_character_refused(self):
        self.screen()
        with self.assertRaises(loop.Failure) as bad:
            self.start(prompt="a\x01b")
        self.assertEqual("prompt", bad.exception.response["error"]["code"])


class StopRules(Rig):
    """Point 3: rounds or a last-line phrase, and at least one is required."""

    def test_stop_after_rounds(self):
        self.screen()
        self.start(rounds=2)
        self.reset()
        self.assertEqual(1, self.once()["rounds"])
        self.assertEqual(1, len(self.loops()))
        self.reset()
        self.assertEqual({"rounds": 0, "skipped": 0, "stopped": 0}, self.once())
        loops = loop.read_loops()
        loops[0]["next_round"] = 0
        loop.write_loop(loops[0])
        self.reset()
        self.assertEqual(1, self.once()["stopped"])
        self.assertEqual([], self.loops())

    def test_stop_after_phrase(self):
        self.screen("● Working\nAll finished\n\n────────\n❯ \n────────\n")
        self.start(phrase="All finished")
        self.reset()
        self.assertEqual(1, self.once()["stopped"])
        self.assertEqual([], self.typed())
        self.assertEqual([], self.loops())

    def test_phrase_only_gets_a_hard_end(self):
        self.screen()
        self.start(rounds=None, phrase="done")
        self.assertEqual(loop.MAX_PHRASE_ROUNDS, self.loops()[0]["rounds"])

    def test_a_stop_rule_is_required(self):
        self.screen()
        with self.assertRaises(loop.Failure) as bad:
            self.start(rounds=None)
        self.assertEqual("stop", bad.exception.response["error"]["code"])
        self.assertEqual([], self.loops())


class Interval(Rig):
    """Point 4: at least five minutes between rounds, and never a question answer."""

    def test_interval_minimum(self):
        self.screen()
        with self.assertRaises(loop.Failure) as bad:
            self.start(interval=4)
        self.assertEqual("interval", bad.exception.response["error"]["code"])
        self.start(interval=5)
        self.assertEqual(5, self.loops()[0]["interval"])

    def test_next_round_is_at_least_five_minutes(self):
        self.screen()
        self.start(interval=5)
        self.reset()
        self.once()
        loops = loop.read_loops()
        loops[0]["next_round"] = 0
        loop.write_loop(loops[0])
        self.reset()
        self.once()
        self.assertGreaterEqual(self.loops()[0]["next_round"], loop.time.time() + 5 * 60 - 5)

    def test_unclear_send_counts_as_one_round_and_is_not_retyped(self):
        self.screen()
        self.start(rounds=5)
        (self.fake / "fail_prompt").write_text("1", encoding="utf-8")
        self.reset()
        first = self.once()
        self.assertEqual(1, first["rounds"])
        self.assertEqual("not confirmed", self.loops()[0]["last"]["reason"])
        self.assertEqual([], self.typed())
        # The next tick is not due yet, so the same prompt is not typed again.
        self.reset()
        self.assertEqual({"rounds": 0, "skipped": 0, "stopped": 0}, self.once())
        loops = loop.read_loops()
        loops[0]["next_round"] = 0
        loop.write_loop(loops[0])
        (self.fake / "fail_prompt").unlink()
        self.reset()
        self.assertEqual(1, self.once()["rounds"])
        self.assertEqual(["Status?"], self.typed())


class State(Rig):
    """Point 5: state rights, one lock, and the prompt is never printed."""

    def test_state_rights(self):
        self.screen()
        self.start()
        self.reset()
        self.once()
        self.assertEqual(0o700, stat.S_IMODE(loop.STATE.stat().st_mode))
        self.assertEqual(0o600, stat.S_IMODE((loop.LOOPS / "w1:p1.json").stat().st_mode))
        self.assertEqual(0o600, stat.S_IMODE((loop.STATE / "lock").stat().st_mode))
        self.assertEqual(0o600, stat.S_IMODE((loop.STATE / "state.lock").stat().st_mode))

    def test_prompt_never_printed(self):
        self.screen()
        self.start()
        self.reset()
        self.once()
        shown = json.dumps(self.loops()) + json.dumps(loop.execute("info", {})) + json.dumps(self.once())
        self.assertNotIn("Status?", shown)

    def test_info_creates_no_lock(self):
        loop.execute("info", {})
        self.assertFalse((loop.STATE / "lock").exists())

    def test_stop_is_not_undone_by_a_round(self):
        self.screen()
        self.start()
        loop.execute("stop", {"pane": "w1:p1"})
        # A round that was already running when the stop landed sees the missing file and stops.
        self.assertEqual("stopped", loop.do_round({"pane": "w1:p1", "id": "old"}, loop.time.time()))
        self.assertEqual([], self.loops())

    def test_a_changed_loop_id_stops_the_round(self):
        self.screen()
        self.start()
        loops = loop.read_loops()
        loops[0]["id"] = "other"
        loop.write_loop(loops[0])
        self.assertEqual("stopped", loop.do_round({"pane": "w1:p1", "id": "old"}, loop.time.time()))
        self.assertEqual(1, len(self.loops()))


class Private(Rig):
    """Point 6: the advice private-pane reader, and nothing typed when it is unreadable."""

    def test_private_pane_refused_at_start(self):
        self.config({"never_open": ["claude"]})
        self.screen()
        with self.assertRaises(loop.Failure) as bad:
            self.start()
        self.assertEqual("private", bad.exception.response["error"]["code"])

    def test_private_pane_skipped_at_round(self):
        self.screen()
        self.start()
        self.config({"never_open": ["claude"]})
        self.reset()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())

    def test_unreadable_private_list_types_nothing(self):
        self.screen()
        self.start()
        loop.CONFIG.write_text("{not json", encoding="utf-8")
        self.reset()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())
        with self.assertRaises(loop.Failure):
            self.start()


class Runner(Rig):
    """Two copies at once, a per-loop error, and the agent race."""

    def test_two_runners_one_wins(self):
        self.screen()
        self.start()
        fd = loop.take_lock()
        self.assertIsNotNone(fd)
        try:
            self.assertTrue(loop.locked())
            self.assertEqual({"rounds": 0, "skipped": 0, "stopped": 0, "busy": True}, self.once())
            self.assertTrue(loop.execute("run", {})["running"])
        finally:
            os.close(fd)
        self.reset()
        self.assertEqual(1, self.once()["rounds"])

    def test_agent_change_between_check_and_typing(self):
        self.pane("idle", agent="claude")
        self.screen()
        self.start()
        (self.fake / "change_after").write_text("2", encoding="utf-8")
        (self.fake / "change_agent").write_text("codex", encoding="utf-8")
        self.reset()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())

    def test_status_change_between_check_and_typing(self):
        self.screen()
        self.start()
        (self.fake / "change_after").write_text("2", encoding="utf-8")
        (self.fake / "change_status").write_text("working", encoding="utf-8")
        self.reset()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())

    def test_draft_between_check_and_typing(self):
        self.screen()
        self.start()
        (self.fake / "screen2.txt").write_text(DRAFT, encoding="utf-8")
        (self.fake / "read_after").write_text("2", encoding="utf-8")
        self.reset()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())

    def test_one_bad_loop_does_not_stop_the_others(self):
        self.screen()
        self.start()
        bad = dict(loop.read_loops()[0])
        bad["interval"] = "not a number"
        bad["next_round"] = 0
        loop.write_loop(bad)
        # A second, good loop on another pane, both in the list.
        snap = json.loads((self.fake / "snapshot.json").read_text())
        agent = snap["result"]["snapshot"]["agents"][0]
        snap["result"]["snapshot"]["agents"].append(dict(agent, pane_id="w1:p2", terminal_id="t2",
            agent_session={"kind": "id", "value": "s2", "agent": "claude"}))
        snap["result"]["snapshot"]["panes"].append({"pane_id": "w1:p2", "label": "claude"})
        (self.fake / "snapshot.json").write_text(json.dumps(snap), encoding="utf-8")
        self.start(pane="w1:p2")
        self.reset()
        result = self.once()
        self.assertEqual(1, result["rounds"])
        self.assertEqual(1, result["skipped"])


class Labels(Rig):
    """Point 2, M3: a tab label with a space is still a pane."""

    def test_label_with_a_space_is_not_dropped(self):
        self.pane("idle", label="my agent")
        self.screen()
        self.start()
        self.reset()
        self.assertEqual(1, self.once()["rounds"])
        self.assertEqual(["Status?"], self.typed())


class StartBox(Rig):
    """M4: a pane whose box cannot be read is refused at start, and skips are recorded."""

    def test_no_box_refused_at_start(self):
        self.screen(NOBOX)
        with self.assertRaises(loop.Failure) as bad:
            self.start()
        self.assertEqual("agent", bad.exception.response["error"]["code"])
        self.assertEqual([], self.loops())

    def test_skip_is_recorded_and_listed(self):
        self.screen()
        self.start()
        self.pane("working")
        self.reset()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual("busy", self.loops()[0]["last"]["reason"])

    def test_existing_loop_needs_replace(self):
        self.screen()
        self.start()
        with self.assertRaises(loop.Failure) as bad:
            self.start()
        self.assertEqual("exists", bad.exception.response["error"]["code"])
        again = self.start(replace=True, prompt="Other?")
        self.assertEqual("Other?", loop.read_loops()[0]["prompt"])

    def test_missing_identity_refused_at_start(self):
        self.screen()
        self.pane("idle", terminal="")
        with self.assertRaises(loop.Failure) as bad:
            self.start()
        self.assertEqual("identity", bad.exception.response["error"]["code"])


class Captures(Rig):
    """H3: a real Claude screen gives a box and a last line above it, not a footer."""

    def test_real_capture_has_an_empty_box(self):
        capture = REPO / "app/src/test/resources/screens/claude/background-agent-2.1.352/idle.ansi"
        self.assertTrue(capture.is_file(), "the Claude capture is missing")
        text = ANSI.sub("", capture.read_text(errors="replace")).strip()
        self.assertEqual("empty", loop.box_state(text))

    def test_phrase_counts_with_lines_after_it_and_not_in_the_prompt(self):
        tail = "\n\n✻ Cooked for 45s\n\n────────\n❯ \n────────\n  ? for shortcuts\n"
        ask = "❯ Go on. When finished write ALL DONE\n  on its own line.\n\n"
        self.assertTrue(loop.phrase_said("ALL DONE", ask + "● Tests pass.\n\n  **ALL DONE**" + tail))
        self.assertTrue(loop.phrase_said("ALL DONE", ask + "● ALL DONE" + tail))
        self.assertFalse(loop.phrase_said("ALL DONE", ask + "● Two tests left." + tail))
        self.assertFalse(loop.phrase_said("ALL DONE", ask + "● Not ALL DONE yet." + tail))
        # Said to an earlier prompt, not to the newest.
        self.assertFalse(loop.phrase_said("ALL DONE", "● ALL DONE\n\n" + ask + "● Working on it." + tail))
        self.assertFalse(loop.phrase_said("ALL DONE", "● ALL DONE"))


class Shipped(Rig):
    """L1 and L2: the manifest and the shared private-pane reader."""

    def test_private_panes_is_the_advice_reader(self):
        advice = (REPO / "plugins/advice/private_panes.py").read_bytes()
        self.assertEqual(advice, (PLUGIN / "private_panes.py").read_bytes())

    def test_manifest_hash_matches_loop_py(self):
        manifest = (PLUGIN / "plugin.toml").read_text(encoding="utf-8")
        import hashlib
        digest = hashlib.sha256((PLUGIN / "loop.py").read_bytes()).hexdigest()
        self.assertIn(digest, manifest)
        shipped = (REPO / "plugins/shipped.sha256").read_text(encoding="utf-8")
        self.assertIn(digest + " loop/loop.py", shipped)
        self.assertIn("loop/plugin.toml", shipped)

    def test_no_stdin_name(self):
        self.assertTrue(hasattr(loop, "NO_STDIN"))


if __name__ == "__main__":
    unittest.main()
