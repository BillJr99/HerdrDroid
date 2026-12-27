"""The loop plugin's server program, against a scripted herdr."""
import importlib.util
import json
import os
from pathlib import Path
import stat
import unittest

PLUGIN = Path(__file__).resolve().parents[1]
FAKE = Path(__file__).resolve().parent / "fake_herdr.py"
spec = importlib.util.spec_from_file_location("loop", PLUGIN / "loop.py")
loop = importlib.util.module_from_spec(spec)
spec.loader.exec_module(loop)

EMPTY = "● Reading the sample file.\n\n────────\n❯ \n────────\n  claude-3.7 · 3 background tasks\n"
DRAFT = "● Reading the sample file.\n\n────────\n❯ half a message\n────────\n  claude-3.7\n"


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

    def pane(self, status="idle", agent="claude", pane="w1:p1", tab="t1", label="claude"):
        snap = {"result": {"snapshot": {
            "tabs": [{"tab_id": tab, "label": label}],
            "panes": [{"pane_id": pane, "label": label}],
            "agents": [{"pane_id": pane, "tab_id": tab, "agent": agent, "agent_status": status}],
        }}}
        (self.fake / "snapshot.json").write_text(json.dumps(snap), encoding="utf-8")

    def screen(self, text=EMPTY):
        (self.fake / "screen.txt").write_text(text, encoding="utf-8")

    def config(self, data):
        (loop.CONFIG).write_text(json.dumps(data), encoding="utf-8")

    def reset_snapshots(self):
        (self.fake / "snapshots").unlink(missing_ok=True)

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
        self.reset_snapshots()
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
    """Point 2: only the idle, empty, question-free pane of the same agent gets the prompt."""

    def test_idle_empty_same_agent_types(self):
        self.screen()
        self.start()
        self.reset_snapshots()
        result = self.once()
        self.assertEqual({"rounds": 1, "skipped": 0, "stopped": 0}, result)
        self.assertEqual(["Status?"], self.typed())

    def test_busy_blocked_and_draft_are_skipped(self):
        for status, text in (("working", EMPTY), ("blocked", EMPTY), ("idle", DRAFT)):
            with self.subTest(status=status):
                self.pane(status)
                self.screen(text)
                self.start()
                self.reset_snapshots()
                result = self.once()
                self.assertEqual(0, result["rounds"])
                self.assertEqual(1, result["skipped"])
                self.assertEqual([], self.typed())
                loop.execute("stop", {"pane": "w1:p1"})

    def test_agent_changed_is_skipped(self):
        self.screen()
        self.start()
        self.pane("idle", agent="codex")
        self.reset_snapshots()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())

    def test_pane_gone_stops_the_loop(self):
        self.screen()
        self.start()
        self.pane("idle")
        (self.fake / "snapshot.json").write_text(json.dumps({"result": {"snapshot": {
            "tabs": [], "panes": [], "agents": []}}}), encoding="utf-8")
        self.reset_snapshots()
        self.assertEqual(1, self.once()["stopped"])
        self.assertEqual([], self.loops())

    def test_slash_prompt_refused_at_start(self):
        self.screen()
        with self.assertRaises(loop.Failure) as bad:
            self.start(prompt="/clear")
        self.assertEqual("prompt", bad.exception.response["error"]["code"])
        self.assertEqual([], self.loops())


class StopRules(Rig):
    """Point 3: rounds or a last-line phrase, and at least one is required."""

    def test_stop_after_rounds(self):
        self.screen()
        self.start(rounds=2)
        self.reset_snapshots()
        self.assertEqual(1, self.once()["rounds"])
        self.assertEqual(1, len(self.loops()))
        # The next round is due only after the interval, so a second call now does nothing.
        self.reset_snapshots()
        self.assertEqual({"rounds": 0, "skipped": 0, "stopped": 0}, self.once())
        loops = loop.read_loops()
        loops[0]["next_round"] = 0
        loop.write_loop(loops[0])
        self.reset_snapshots()
        self.assertEqual(1, self.once()["stopped"])
        self.assertEqual([], self.loops())

    def test_stop_after_phrase(self):
        self.screen("● Working\nAll finished\n\n────────\n❯ \n────────\n")
        self.start(phrase="finished")
        self.reset_snapshots()
        self.assertEqual(1, self.once()["stopped"])
        self.assertEqual([], self.typed())
        self.assertEqual([], self.loops())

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
        self.reset_snapshots()
        self.once()
        loops = loop.read_loops()
        loops[0]["next_round"] = 0
        loop.write_loop(loops[0])
        self.reset_snapshots()
        self.once()
        nxt = self.loops()[0]["next_round"]
        self.assertGreaterEqual(nxt, loop.time.time() + 5 * 60 - 5)


class State(Rig):
    """Point 5: state rights, one lock, and the prompt is never printed."""

    def test_state_rights(self):
        self.screen()
        self.start()
        self.reset_snapshots()
        self.once()
        self.assertEqual(0o700, stat.S_IMODE(loop.STATE.stat().st_mode))
        self.assertEqual(0o600, stat.S_IMODE((loop.LOOPS / "w1:p1.json").stat().st_mode))
        self.assertEqual(0o600, stat.S_IMODE((loop.STATE / "lock").stat().st_mode))

    def test_prompt_never_printed(self):
        self.screen()
        self.start()
        self.reset_snapshots()
        self.once()
        shown = json.dumps(self.loops()) + json.dumps(loop.execute("info", {})) + json.dumps(self.once())
        self.assertNotIn("Status?", shown)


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
        self.reset_snapshots()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())

    def test_unreadable_private_list_types_nothing(self):
        self.screen()
        self.start()
        loop.CONFIG.write_text("{not json", encoding="utf-8")
        self.reset_snapshots()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())
        with self.assertRaises(loop.Failure):
            self.start()


class Runner(Rig):
    """Two copies at once: the one lock lets one through."""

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
        self.reset_snapshots()
        self.assertEqual(1, self.once()["rounds"])

    def test_agent_change_between_check_and_typing(self):
        self.pane("idle", agent="claude")
        self.screen()
        self.start()
        (self.fake / "change_after").write_text("2", encoding="utf-8")
        (self.fake / "change_agent").write_text("codex", encoding="utf-8")
        self.reset_snapshots()
        self.assertEqual(1, self.once()["skipped"])
        self.assertEqual([], self.typed())


if __name__ == "__main__":
    unittest.main()
