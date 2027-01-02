"""Staged question hook, using a temporary store and no live agent settings."""
import fcntl
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

TOOL = Path(__file__).resolve().parents[1] / "user-question"


class QuestionHookTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.tool = importlib.util.module_from_spec(importlib.util.spec_from_loader("test_tool", loader=None))
        exec(compile(TOOL.read_bytes(), str(TOOL), "exec"), self.tool.__dict__)
        self.tool.home = lambda: self.tmp.name
        self.pane = dict(agent="claude", tab="t1", pane="p1", occupant=["claude", "term", "session"])
        self.resolve = self.tool.current_pane
        self.tool.current_pane = lambda **kwargs: self.pane
        self.now = 1000
        self.ask = dict(header="Colors", question="Which colors?", multiSelect=True,
                        options=[dict(label="Green (Recommended)", description="Matches the background"),
                                 dict(label="Blue", description="Matches the sky")])
        self.event = dict(hook_event_name="PreToolUse", tool_name="AskUserQuestion",
                          tool_input=dict(questions=[self.ask]))
        with self.tool.queue(self.now):
            self.lock = open(Path(self.tool.folder()) / "delivery.lock", "w")
        os.fchmod(self.lock.fileno(), 0o600)
        self.lock.write("1")
        self.lock.flush()
        os.utime(self.lock.fileno(), (self.now, self.now))
        self.addCleanup(self.lock.close)
        fcntl.flock(self.lock, fcntl.LOCK_EX)

    def poll(self, env=None):
        if env is None:
            env = {"SSH_CONNECTION": "test", "HERDRDROID_QUESTION_CARDS": "1"}
        self.tool.run(["list", "--json"], None, env, lambda: ["sshd"], lambda: self.now)

    def hook(self):
        return self.tool.question_hook(json.dumps(self.event).encode(), self.now)

    def test_pane_checks_share_three_seconds_then_keep_dialog(self):
        self.poll()
        self.tool.current_pane = self.resolve
        tool = Path(self.tmp.name, "bin", "herdr")
        tool.parent.mkdir()
        tool.touch(mode=0o700)
        proc = self.tool.subprocess
        replies = [
            proc.CompletedProcess([], 0, '{"result":{"process_info":{"pane_id":"p1","shell_pid":42}}}'),
            proc.CompletedProcess([], 0, "42 1 shell"),
            proc.TimeoutExpired("herdr", 1),
        ]
        with patch.dict(os.environ, HERDR_PANE_ID="p1"), patch.object(os, "getppid", return_value=42), \
                patch.object(self.tool.time, "monotonic", side_effect=[0, 0, 1, 2]), \
                patch.object(proc, "run", side_effect=replies) as run:
            self.assertIsNone(self.hook())
        self.assertEqual([3, 2, 1], [call.kwargs.get("timeout") for call in run.call_args_list])
        self.assertFalse(self.tool.load()[0])

    def test_busy_queue_keeps_dialog(self):
        self.poll()
        with open(Path(self.tool.folder()) / "lock", "rb") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            self.assertIsNone(self.hook())
        self.assertFalse(self.tool.load()[0])

    def test_action_in_option_label_keeps_dialog(self):
        self.poll()
        for label in ("Run tests", "Delete files", "Publish release (Recommended)"):
            self.ask["options"][0]["label"] = label
            self.assertIsNone(self.hook())
        self.assertFalse(self.tool.load()[0])

    def test_private_list_needs_login_and_signal_to_refresh_cards(self):
        args = ["list", "--json", "--private"]
        env = {"SSH_CONNECTION": "test"}
        self.tool.run(args, None, env, lambda: ["sshd"], lambda: self.now)
        self.assertIsNone(self.hook())
        env["HERDRDROID_QUESTION_CARDS"] = "1"
        with self.assertRaises(self.tool.Stop):
            self.tool.run(args, None, env, lambda: ["herdr"], lambda: self.now)
        self.assertIsNone(self.hook())
        self.tool.run(args, None, env, lambda: ["sshd"], lambda: self.now)
        self.assertIsNotNone(self.hook())

    def test_no_filing_without_recent_phone_and_worker(self):
        self.assertIsNone(self.hook())
        self.poll({"SSH_CONNECTION": "test"})
        self.assertIsNone(self.hook())
        self.poll({"HERDRDROID_QUESTION_CARDS": "1", "HERDR_PANE_ID": "p1"})
        self.assertIsNone(self.hook())
        self.poll()
        self.now += 600
        self.assertIsNone(self.hook())
        self.poll()
        self.lock.close()
        self.assertIsNone(self.hook())
        self.assertFalse(self.tool.load()[0])

    def test_private_or_unverified_asker_keeps_dialog(self):
        self.poll()
        with patch.object(self.tool, "is_private", return_value=True):
            self.assertIsNone(self.hook())
        self.pane["occupant"] = None
        self.assertIsNone(self.hook())
        self.pane = None
        self.assertIsNone(self.hook())
        self.assertFalse(self.tool.load()[0])

    def test_only_question_tools_can_file(self):
        self.poll()
        for name in ("Bash", "ExitPlanMode", "mcp__test__AskUserQuestion"):
            self.event["tool_name"] = name
            self.assertIsNone(self.hook())
        self.event["tool_name"] = "AskUserQuestion"
        self.ask["options"][0]["label"] = "Approve once"
        self.assertIsNone(self.hook())
        self.assertIsNone(self.tool.question_hook(b"{", self.now))
        self.assertFalse(self.tool.load()[0])

    def test_stops_only_after_filing_and_does_not_choose_an_answer(self):
        self.poll()
        self.event["tool_input"]["questions"].append(dict(self.ask, question="Which trim?", multiSelect=False))
        reply = self.hook()
        self.assertEqual(reply, self.hook())
        row, = self.tool.load()[0].values()
        self.assertEqual("open", row["state"])
        self.assertEqual([], row["answers"])
        self.assertEqual([True, False], [q["multi"] for q in row["questions"]])
        self.assertTrue(all(q["free_text"] and q["default"] is None for q in row["questions"]))
        # The agent's own mark travels as the structured recommendation, never as an answer or a default.
        self.assertEqual(["Green"], row["questions"][0]["recommended"])
        self.assertEqual("Green", row["questions"][1]["recommended"])
        self.assertTrue(all(q["recommended_reason"] is None for q in row["questions"]))
        decision = reply["hookSpecificOutput"]
        self.assertEqual("PreToolUse", decision["hookEventName"])
        self.assertEqual("deny", decision["permissionDecision"])
        self.assertIn(row["id"], decision["permissionDecisionReason"])
        self.assertNotIn("Green", json.dumps(reply))

    def test_exactly_two_minutes_and_not_a_second_more(self):
        self.poll()
        self.now += 121
        self.assertIsNone(self.hook())
        self.now -= 1
        self.assertIsNotNone(self.hook())

    def test_future_marker_or_a_missing_worker_never_files(self):
        self.poll()
        self.now -= 1
        self.assertIsNone(self.hook())
        self.now += 1
        self.lock.close()
        Path(self.lock.name).rename(Path(self.lock.name).with_suffix(".old"))
        self.assertIsNone(self.hook())
        self.assertFalse(self.tool.load()[0])

    def test_permissions_and_approvals_stay_in_the_agent(self):
        self.poll()
        for event in ("PermissionRequest", "PostToolUse"):
            self.event["hook_event_name"] = event
            self.assertIsNone(self.hook())
        self.event["hook_event_name"] = "PreToolUse"
        for text in ("Approve this change?", "May I run this command?", "Allow access?"):
            self.ask["question"] = text
            self.assertIsNone(self.hook())
        self.assertFalse(self.tool.load()[0])

    def test_unsupported_prompt_or_failed_write_keeps_the_dialog(self):
        self.poll()
        with patch.object(self.tool, "write", side_effect=OSError):
            self.assertIsNone(self.hook())
        self.event["tool_input"]["questions"].append(dict(self.ask, preview="details"))
        self.assertIsNone(self.hook())
        self.assertFalse(self.tool.load()[0])

    def test_receipt_is_one_line_and_contains_no_choice(self):
        self.poll()
        receipt = self.hook()["hookSpecificOutput"]["permissionDecisionReason"]
        self.assertRegex(receipt, r"^Queued as QN-[a-f0-9]{8}\. Continue other work while the user decides\.$")
        self.assertEqual(1, len(receipt.splitlines()))

    def test_one_off_sender_and_stale_worker_keep_dialog(self):
        self.poll()
        self.lock.truncate(0)
        self.assertIsNone(self.hook())
        self.lock.write("1")
        self.lock.flush()
        os.utime(self.lock.fileno(), (self.now - 121, self.now - 121))
        self.assertIsNone(self.hook())
        self.assertFalse(self.tool.load()[0])

    def test_wrong_agent_and_nested_session_keep_dialog(self):
        self.poll()
        self.event["agent_id"] = "nested"
        self.assertIsNone(self.hook())
        del self.event["agent_id"]
        self.pane["agent"] = "other"
        self.assertIsNone(self.hook())
        self.assertFalse(self.tool.load()[0])
