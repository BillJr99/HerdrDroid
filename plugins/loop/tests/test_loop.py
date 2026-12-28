"""The loop plugin's server program, against a scripted herdr."""
import hashlib
import importlib.util
import subprocess
import sys
from unittest import mock
import json
import os
import re
from pathlib import Path
import stat
import unittest

TEST_TOKEN = "a" * 64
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
        token = loop.STATE / "token"
        token.write_text(hashlib.sha256(TEST_TOKEN.encode("ascii")).hexdigest(), encoding="ascii")
        token.chmod(0o600)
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

    def typed_text(self):
        path = self.fake / "typed.txt"
        if not path.exists():
            return ""
        raw = path.read_text()
        return raw.split("\t", 1)[1] if "\t" in raw else ""

    def start(self, **over):
        data = dict(token=TEST_TOKEN, pane="w1:p1", prompt="Status?", rounds=3, occupant=["claude", "t1", "s1"])
        if over.pop("replace", False):
            old = loop.read_loop(over.get("pane", data["pane"]))
            if old:
                data.update(replace=True, id=old["id"])
        data.update(over)
        return loop.execute("start", data)

    def loops(self):
        return loop.execute("list", {})["loops"]

    def once(self):
        return loop.execute("once", {})


class ProgramCommands(Rig):
    """Point 1: the program user-loop answers start, list, stop, info, once."""

    def test_start_binds_the_confirmed_session(self):
        self.screen()
        for target in (None, ["claude", "t1", "old"], ["claude", "old", "s1"], ["pi", "t1", "s1"]):
            with self.subTest(target=target), self.assertRaises(loop.Failure):
                self.start(occupant=target)
        self.assertEqual([], self.loops())

    def test_replace_and_stop_all_do_not_accept_an_old_list(self):
        self.screen()
        first = self.start()["loop"]
        next_loop = self.start(replace=True)["loop"]
        with self.assertRaises(loop.Failure):
            self.start(replace=True, id=first["id"])
        with self.assertRaises(loop.Failure):
            loop.execute("stop-all", {"ids": {first["pane"]: first["id"]}})
        self.assertEqual([next_loop], self.loops())
        loop.execute("stop-all", {"ids": {first["pane"]: next_loop["id"]}})
        self.assertEqual([], self.loops())
        self.start()

    def test_option_is_literal_prompt_text(self):
        self.screen()
        self.start(prompt="--help")
        self.once()
        self.assertEqual(["--help"], self.typed())

    def test_list_reports_worker_and_only_public_supported_targets(self):
        self.screen()
        def targets():
            result = loop.execute("list", {})
            self.assertFalse(result["running"])
            self.assertEqual(loop.VERSION, result["version"])
            return result["targets"]
        self.assertEqual({"w1:p1": ["claude", "t1", "s1"]}, targets())
        for agent in ("hermes", "", "unknown"):
            self.pane(agent=agent)
            self.assertEqual({}, targets())
        self.pane()
        self.config({"never_open": ["claude"]})
        self.assertEqual({}, targets())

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
        loop.execute("stop", {"pane": "w1:p1", "id": loop.read_loop("w1:p1")["id"]})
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
                loop.execute("stop", {"pane": "w1:p1", "id": loop.read_loop("w1:p1")["id"]})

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
        before = loop.time.time()
        self.once()
        self.assertGreaterEqual(self.loops()[0]["next_round"], before + 5 * 60)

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
        loop.execute("stop", {"pane": "w1:p1", "id": loop.read_loop("w1:p1")["id"]})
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
        self.start(pane="w1:p2", occupant=["claude", "t2", "s2"])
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
        self.assertEqual("empty", loop.box_state(text, "claude"))

    def test_phrase_counts_with_lines_after_it_and_not_in_the_prompt(self):
        tail = "\n\n✻ Cooked for 45s\n\n────────\n❯ \n────────\n  ? for shortcuts\n"
        ask = "❯ Go on. When finished write ALL DONE\n  on its own line.\n\n"
        self.assertTrue(loop.phrase_said("ALL DONE", ask + "● Tests pass.\n\n  **ALL DONE**" + tail, "claude"))
        self.assertTrue(loop.phrase_said("ALL DONE", ask + "● ALL DONE" + tail, "claude"))
        self.assertFalse(loop.phrase_said("ALL DONE", ask + "● Two tests left." + tail, "claude"))
        self.assertFalse(loop.phrase_said("ALL DONE", ask + "● Not ALL DONE yet." + tail, "claude"))
        # Said to an earlier prompt, not to the newest.
        self.assertFalse(loop.phrase_said("ALL DONE", "● ALL DONE\n\n" + ask + "● Working on it." + tail, "claude"))
        self.assertFalse(loop.phrase_said("ALL DONE", "● ALL DONE", "claude"))


class ReviewSafety(Rig):
    def test_final_round_survives_process_loss_after_typing(self):
        self.screen()
        self.start(rounds=1)
        with mock.patch.object(loop, "remove_loop", side_effect=InterruptedError):
            self.once()
        self.assertEqual(["Status?"], self.typed())
        loop.due_rounds(loop.time.time() + 3600)
        self.assertEqual(["Status?"], self.typed())
        self.assertFalse(self.loops())

    def test_stale_stop_cannot_remove_a_replacement(self):
        self.screen()
        old = self.start()["loop"]
        new = self.start(replace=True)["loop"]
        with self.assertRaises(loop.Failure):
            loop.execute("stop", {"pane": old["pane"], "id": old["id"]})
        self.assertEqual([new], self.loops())
        loop.execute("stop", {"pane": new["pane"], "id": new["id"]})
        self.assertEqual([], self.loops())

    def test_clock_changes_and_stale_due_list_never_repeat_a_round(self):
        self.screen()
        stale = self.start()["loop"]
        later = stale["started"] + 86400
        loop.due_rounds(later)
        loop.due_rounds(later - 86400)
        loop.do_round(stale, later)
        self.assertEqual(["Status?"], self.typed())
        loop.due_rounds(later + 300)
        self.assertEqual(["Status?"] * 2, self.typed())

    def test_empty_first_line_of_draft_and_question_markers_are_not_a_box(self):
        self.screen()
        for bad in (EMPTY.replace("❯ ", "❯ \n  draft continues"), "Question?\n> ",
                    "Approve?\n❯ 1. Allow\n  2. Reject\n> ", "• Queued follow-up inputs\n" + EMPTY,
                    EMPTY + "\nEnter to select · Esc to cancel", EMPTY + "\n> "):
            with self.subTest(screen=bad):
                self.screen()
                self.start(replace=True)
                self.screen(bad)
                self.once()
                self.assertEqual([], self.typed())

    def test_missing_session_refused(self):
        self.screen()
        self.pane(session="")
        with self.assertRaises(loop.Failure):
            self.start()

    def test_prompt_controls_and_command_on_later_line(self):
        self.screen()
        for bad in ("plain\n /command", "plain\n!command", "plain\n#memory", "x\x7f", "x\x85",
                    "x\u2028/command", "x\ud800", "x" * 64001):
            with self.assertRaises(loop.Failure):
                self.start(prompt=bad, replace=True)
        self.start(prompt="First line\nSecond line")
        self.once()
        self.assertIn("First line\nSecond line", (self.fake / "typed.txt").read_text())

    def test_state_contains_only_a_verifier(self):
        self.screen()
        verifier = hashlib.sha256(TEST_TOKEN.encode("ascii")).hexdigest()
        (loop.STATE / "token").write_text(verifier)
        with self.assertRaises(loop.Failure):
            self.start(token=verifier)
        self.start()
        self.assertNotIn(TEST_TOKEN, json.dumps(self.loops()))
        self.assertNotIn(TEST_TOKEN, json.dumps(loop.info()))

    def test_token_link_and_permissive_file_refused(self):
        self.screen()
        token = loop.STATE / "token"
        token.chmod(0o644)
        with self.assertRaises(loop.Failure):
            self.start()
        token.chmod(0o600)
        target = token.rename(self.home / "verifier")
        token.symlink_to(target)
        with self.assertRaises(loop.Failure):
            self.start()

    def test_recovery_requires_matching_enabled_installation(self):
        row = dict(plugin_id=loop.PLUGIN_ID, enabled=True, plugin_root=str(PLUGIN), version=loop.VERSION)
        for change, expected in [({}, True), ({"enabled": False}, False), ({"plugin_root": "/other"}, False),
                                 ({"version": "other"}, False), ({"enabled": "false"}, False)]:
            payload = json.dumps({"result": {"plugins": [dict(row, **change)]}})
            with mock.patch.object(loop, "call", return_value=payload):
                self.assertEqual(expected, loop.enabled_here())

    def test_recovery_skips_disabled_unknown_and_running(self):
        with mock.patch.object(loop, "call", return_value="{}"), mock.patch.object(subprocess, "Popen") as launch:
            self.assertFalse(loop.execute("ensure", {})["running"])
            fd = loop.take_lock()
            try:
                self.assertTrue(loop.execute("ensure", {})["running"])
            finally:
                os.close(fd)
            launch.assert_not_called()

    def test_recovery_detaches_once_and_rechecks_lock(self):
        with mock.patch.object(loop, "enabled_here", return_value=True), mock.patch.object(loop, "locked", side_effect=[False, True]), \
                mock.patch.object(subprocess, "Popen") as launch:
            self.assertTrue(loop.execute("ensure", {})["running"])
            launch.assert_called_once()
            self.assertTrue(launch.call_args.kwargs["start_new_session"])
            self.assertEqual(subprocess.DEVNULL, launch.call_args.kwargs["stdin"])

    def test_shutdown_does_not_claim_success_without_a_runner_lock(self):
        self.screen()
        self.start()
        (loop.STATE / "lock").symlink_to(self.home / "nowhere")
        with mock.patch.object(loop.time, "sleep"), self.assertRaises(loop.Failure):
            loop.execute("shutdown", {})
        self.assertEqual(1, len(loop.read_loops()))

    def test_loop_directory_link_refused(self):
        self.screen()
        other = self.home / "other"
        other.mkdir()
        loop.LOOPS.symlink_to(other, target_is_directory=True)
        with self.assertRaises(loop.Failure):
            self.start()
        self.assertFalse(list(other.iterdir()))

    def test_shutdown_clears_loops_and_joins_the_worker(self):
        self.screen()
        self.start()
        self.pane("working")
        env = dict(os.environ, HERDR_PLUGIN_STATE_DIR=str(loop.STATE))
        code = ("import sys; from pathlib import Path; sys.path.insert(0, sys.argv[1]); "
                "import loop; loop.CONFIG = Path(sys.argv[2]); loop.execute('run', {})")
        with subprocess.Popen([sys.executable, "-I", "-B", "-c", code, str(PLUGIN), str(loop.CONFIG)],
                              env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as worker:
            try:
                for _ in range(200):
                    if loop.locked():
                        break
                    loop.time.sleep(0.01)
                self.assertTrue(loop.locked())
                self.assertFalse(loop.execute("shutdown", {})["running"])
                worker.wait(timeout=5)
                self.assertEqual(0, worker.returncode)
                self.assertFalse(self.loops())
                self.assertFalse(loop.locked())
                with self.assertRaises(loop.Failure):
                    self.start()
            finally:
                if worker.poll() is None:
                    worker.terminate()


class ComposerCorpus(Rig):
    root = REPO / "app/src/test/resources/screens"
    agents = "claude codex agy pi omp opencode muse copilot kiro vibe".split()

    def reply(self, raw, agent):
        _, top, _ = loop.composer(raw, agent)
        lines = raw.splitlines()
        lines.insert(top, "● FINISHED")
        return "\n".join(lines)

    def test_capture_matrix(self):
        for agent in self.agents:
            directory = self.root / agent
            idle = sorted(f for f in directory.rglob("*.ansi") if
                          re.search(r"(^|-)(idle|empty)(-|\.)", f.name) and
                          "busy" not in str(f.relative_to(directory)) and "suggestion" not in f.name)
            dialogs = set()
            drafts = set()
            for meta in directory.rglob("*.expect*"):
                if meta.name.endswith(".expect.json"):
                    spec = json.loads(meta.read_text())
                elif meta.suffix == ".expect":
                    spec = dict(row.split(": ", 1) for row in meta.read_text().splitlines() if ": " in row)
                else:
                    continue
                stem = meta.name.split(".expect")[0]
                for ext in (".txt", ".ansi"):
                    f = meta.with_name(stem + ext)
                    if not f.is_file():
                        continue
                    if spec.get("card") in ("options", "terminal-review", "fallback", "card"):
                        dialogs.add(f)
                    if spec.get("kind") == "draft":
                        drafts.add(f)
            drafts.update(directory.rglob("draft.ansi"))
            def empty(f):
                return loop.box_state(f.read_text(), agent) == "empty"
            accepted = [f for f in idle if empty(f)]
            bad = [str(f.relative_to(directory)) for f in sorted(dialogs | drafts) if empty(f)]
            print(agent, "idle", len(accepted), "/", len(idle), "dialogs", len(dialogs), "drafts", len(drafts), "unsafe", bad)
            with self.subTest(agent=agent):
                self.assertTrue(accepted)
                self.assertFalse(bad)
                for capture in accepted:
                    raw = capture.read_text()
                    _, top, _ = loop.composer(raw, agent)
                    lines = raw.splitlines()
                    lines.insert(top + 1, "continued draft")
                    self.assertNotEqual("empty", loop.box_state("\n".join(lines), agent), capture)
                    self.assertNotEqual("empty", loop.box_state("\n".join(lines[:top + 1]), agent), capture)
                raw = accepted[0].read_text()
                self.assertTrue(loop.phrase_said("FINISHED", self.reply(raw, agent), agent))
                self.assertFalse(loop.phrase_said("NOT FINISHED", raw, agent))
                _, top, _ = loop.composer(raw, agent)
                boundary = {"omp": "╰─", "opencode": "┃"}.get(agent, ">")
                older = "● FINISHED\n" + boundary + " next request\n" + "\n".join(raw.splitlines()[top:])
                self.assertFalse(loop.phrase_said("FINISHED", older, agent))

    def test_unknown_agent_and_unstyled_cursor_are_not_empty(self):
        self.assertIsNone(loop.box_state(EMPTY, "unknown"))
        self.assertIsNone(loop.box_state(EMPTY, None))
        self.assertNotEqual("empty", loop.box_state("────────\n \n────────\nfolder\n0.0%/128k", "pi"))
        self.assertNotEqual("empty", loop.box_state("────────\n  \x1b[7m \n────────\nfolder\n0.0%/128k", "pi"))

    def test_only_the_matching_agent_may_ignore_a_hint(self):
        raw = (self.root / "codex/run-as-command-2219/idle.ansi").read_text()
        hint = "Ask Codex to do anything"
        self.assertEqual("empty", loop.box_state(raw, "codex"))
        self.assertNotEqual("empty", loop.box_state(raw, "muse"))
        self.assertNotEqual("empty", loop.box_state(raw.replace(hint, hint + " else"), "codex"))
        self.assertNotEqual("empty", loop.box_state(raw.replace("\x1b[2m", ""), "codex"))
        self.assertNotEqual("empty", loop.box_state(raw.replace(hint, hint + "\n   typed"), "codex"))

    def test_chat_about_keys_is_not_a_dialog(self):
        self.assertEqual("empty", loop.box_state("Use Esc to cancel when asked.\n" + EMPTY, "claude"))
        self.assertIsNone(loop.box_state(EMPTY + "\nEnter to select · Esc to cancel", "claude"))

    def test_round_uses_the_live_agent_and_stops_on_its_reply(self):
        for agent, path in [("codex", "run-as-command-2219/idle.ansi"), ("pi", "sim/idle.ansi"),
                            ("omp", "sim/idle.ansi"), ("opencode", "sim/idle.ansi")]:
            with self.subTest(agent=agent):
                self.pane(agent=agent)
                raw = (self.root / agent / path).read_text()
                self.screen(raw)
                self.start(phrase="FINISHED", replace=True, occupant=[agent, "t1", "s1"])
                self.screen(self.reply(raw, agent))
                self.assertEqual(1, self.once()["stopped"])
                self.assertFalse(self.typed())


class GoalBoard(Rig):
    """2.3.10: a goal loop resumes a doing card for its pane, oldest or selected."""

    def card(self, ident, **fields):
        base = dict(id=ident, title="Card " + ident, status="doing", owner="claude",
                    next="Write the next piece", goal="", updated="2026-12-28T10:00:00-05:00",
                    depends_on=[], waiting_on=[])
        base.update(fields)
        return base

    def test_goal_start_needs_no_prompt_and_records_the_owner(self):
        self.screen()
        with self.assertRaises(loop.Failure) as bad:
            self.start(goal="Not A Card", prompt=None)
        self.assertEqual("goal", bad.exception.response["error"]["code"])
        started = self.start(goal="board", prompt=None)["loop"]
        self.assertEqual("board", started["goal"])
        self.assertEqual("claude", started["owner"])
        self.assertNotIn("prompt", started)
        self.assertIsNone(loop.read_loop("w1:p1")["prompt"])

    def test_goal_round_types_the_oldest_actionable_card(self):
        self.screen()
        cards = [
            self.card("b", updated="2026-12-28T11:00:00-05:00"),
            self.card("a", updated="2026-12-28T09:00:00-05:00", title="Older card", goal="Finish the lane"),
        ]
        self.start(goal="board", prompt=None)
        with mock.patch.object(loop, "board_cards", return_value=cards):
            self.assertEqual(1, self.once()["rounds"])
        self.assertEqual("Continue card a (Older card).\nGoal: Finish the lane\nNext step: Write the next piece\n",
                         self.typed_text())

    def test_goal_selected_card_is_revalidated_every_round(self):
        self.screen()
        cards = [self.card("a", title="Chosen"), self.card("b", updated="2026-12-28T09:00:00-05:00")]
        self.start(goal="a", prompt=None)
        with mock.patch.object(loop, "board_cards", return_value=cards):
            self.assertEqual(1, self.once()["rounds"])
        self.assertEqual("Continue card a (Chosen).\nNext step: Write the next piece\n", self.typed_text())
        (self.fake / "typed.txt").unlink(missing_ok=True)
        loops = loop.read_loops()
        loops[0]["next_round"] = 0
        loop.write_loop(loops[0])
        with mock.patch.object(loop, "board_cards", return_value=[self.card("a", status="done"), self.card("b")]):
            self.assertEqual(0, self.once()["rounds"])
        self.assertEqual([], self.typed())
        self.assertEqual("no card", loop.read_loop("w1:p1")["last"]["reason"])

    def test_goal_skips_cards_that_are_not_actionable(self):
        self.screen()
        cards = [
            self.card("no-step", next="none"),
            self.card("blank-step", next="  "),
            self.card("waiting", waiting_on=["a"]),
            self.card("blocked", status="blocked"),
            self.card("done", status="done"),
            self.card("other", owner="pi-tmp2"),
            self.card("dep-open", depends_on=["open"]),
            self.card("open", status="doing", next=""),
        ]
        self.start(goal="board", prompt=None)
        with mock.patch.object(loop, "board_cards", return_value=cards):
            self.assertEqual(0, self.once()["rounds"])
        self.assertEqual([], self.typed())
        self.assertEqual("no card", loop.read_loop("w1:p1")["last"]["reason"])

    def test_goal_dependency_done_is_actionable(self):
        self.screen()
        cards = [self.card("ready", depends_on=["closed"]), self.card("closed", status="done")]
        self.start(goal="board", prompt=None)
        with mock.patch.object(loop, "board_cards", return_value=cards):
            self.assertEqual(1, self.once()["rounds"])
        self.assertEqual(1, len(self.typed()))

    def test_goal_board_unreadable_skips(self):
        self.screen()
        self.start(goal="board", prompt=None)
        with mock.patch.object(loop, "board_cards", return_value=None):
            self.assertEqual(0, self.once()["rounds"])
        self.assertEqual("board unreadable", loop.read_loop("w1:p1")["last"]["reason"])
        self.assertEqual([], self.typed())

    def test_goal_stops_on_rounds_and_phrase(self):
        self.screen()
        cards = [self.card("a")]
        self.start(goal="board", prompt=None, rounds=1)
        with mock.patch.object(loop, "board_cards", return_value=cards):
            self.assertEqual(1, self.once()["stopped"])
        self.assertEqual([], self.loops())
        (self.fake / "typed.txt").unlink(missing_ok=True)
        self.screen()
        self.start(goal="board", prompt=None, phrase="FINISHED")
        self.screen("● Working\nFINISHED\n\n────────\n❯ \n────────\n")
        with mock.patch.object(loop, "board_cards", return_value=cards):
            self.assertEqual(1, self.once()["stopped"])
        self.assertFalse(self.typed())

    def test_goal_owner_comes_from_the_request(self):
        self.screen()
        self.assertEqual("pi-tmp9", self.start(goal="board", prompt=None, owner="pi-tmp9")["loop"]["owner"])
        self.assertEqual("claude", self.start(goal="board", prompt=None, owner="   ", replace=True)["loop"]["owner"])

    def test_goal_generated_prompt_is_guarded(self):
        self.screen()
        cards = [self.card("bad", title="Card\x7f")]
        self.start(goal="board", prompt=None)
        with mock.patch.object(loop, "board_cards", return_value=cards):
            self.assertEqual(0, self.once()["rounds"])
        self.assertEqual([], self.typed())
        self.assertEqual("bad prompt", loop.read_loop("w1:p1")["last"]["reason"])

    def test_goal_late_draft_is_not_typed(self):
        self.screen()
        (self.fake / "read_after").write_text("3")
        (self.fake / "screen2.txt").write_text(DRAFT)
        self.start(goal="board", prompt=None)
        with mock.patch.object(loop, "board_cards", return_value=[self.card("a")]):
            self.assertEqual(0, self.once()["rounds"])
        self.assertEqual([], self.typed())
        self.assertEqual("draft", loop.read_loop("w1:p1")["last"]["reason"])

    def test_goal_late_approval_is_not_typed(self):
        self.screen()
        (self.fake / "change_after").write_text("3")
        (self.fake / "change_status").write_text("blocked")
        self.start(goal="board", prompt=None)
        with mock.patch.object(loop, "board_cards", return_value=[self.card("a")]):
            self.assertEqual(0, self.once()["rounds"])
        self.assertEqual([], self.typed())
        self.assertEqual("question", loop.read_loop("w1:p1")["last"]["reason"])

    def test_goal_prompt_is_never_stored_or_printed(self):
        self.screen()
        self.start(goal="board", prompt=None)
        with mock.patch.object(loop, "board_cards", return_value=[self.card("a")]):
            self.once()
        self.assertNotIn("Continue card", json.dumps(self.loops()))
        self.assertNotIn("Write the next piece", json.dumps(self.loops()))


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
