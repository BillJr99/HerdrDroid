"""Coordinator plugin: normalized replies, no message bodies, typing hold."""

import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1] / "cogload.py"
SPEC = importlib.util.spec_from_file_location("cogload", ROOT)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class CogloadTest(unittest.TestCase):
    def setUp(self):
        self.calls = []

    def runner(self, replies):
        def run(argv):
            self.calls.append(list(argv))
            return replies.get(tuple(argv[1:]), (127, "", ""))
        return run

    def test_the_generic_tool_name_comes_first_and_another_prefix_still_works(self):
        with tempfile.TemporaryDirectory() as home:
            folder = Path(home) / "bin"
            folder.mkdir()
            with mock.patch.dict(os.environ, {"HOME": home, "PATH": "/nonexistent"}):
                self.assertEqual(str(folder / "user-kanban.py"), MODULE.tool_path("COGLOAD_KANBAN", MODULE.KANBAN_BIN))
                for name in ("my-kanban.py", "user-kanban.py"):
                    (folder / name).write_text("")
                    self.assertEqual(str(folder / name), MODULE.tool_path("COGLOAD_KANBAN", MODULE.KANBAN_BIN))

    def test_health_keeps_known_fields_only(self):
        raw = json.dumps({"panes": [{
            "tab": "claude", "model": "opus", "reasoning": "low", "context_pct": 41,
            "quota_pct": 12.5, "quota_age": "10m", "skills": ["caveman", "Ponytail", "sk-secret"],
            "queued": 2, "quota_hold": False, "stale": True, "screen": "do not keep",
        }]})
        out = MODULE.execute(
            "health", {}, 1000, self.runner({("--json",): (0, raw, "")}), Path("missing"), Path("hold"))
        self.assertEqual(out["panes"], [{
            "tab": "claude", "model": "opus", "reasoning": "low", "context_pct": 41,
            "quota_pct": 12.5, "quota_age": "10m", "skills": ["caveman"], "queued": 2,
            "quota_hold": False, "stale": True,
        }])
        self.assertNotIn("screen", out["panes"][0])

    def test_queue_json_drops_message_text(self):
        raw = json.dumps({"worker": "running", "entries": [{
            "id": "q1", "tab": "pi", "state": "pending", "age_s": 4, "caller": "claude",
            "text": "token sk-abc",
        }]})
        out = MODULE.execute(
            "queue", {}, 1000, self.runner({("--queue-status", "--json"): (0, raw, "")}),
            Path("missing"), Path("hold"))
        self.assertTrue(out["worker"])
        self.assertEqual(out["entries"][0]["id"], "q1")
        self.assertNotIn("text", out["entries"][0])
        self.assertEqual(len(self.calls), 1)

    def test_queue_text_fallback_when_json_flag_fails(self):
        text = "worker: running (queue)\npending: 1\n  claude           id=abc age=3s state=pending caller=grok\n"
        out = MODULE.execute(
            "queue", {}, 1000,
            self.runner({
                ("--queue-status", "--json"): (2, "unrecognized", ""),
                ("--queue-status",): (0, text, ""),
            }),
            Path("missing"), Path("hold"))
        self.assertEqual(out["entries"][0]["id"], "abc")
        self.assertEqual(out["entries"][0]["tab"], "claude")
        self.assertTrue(out["worker"])

    def test_cancel_rejects_a_path(self):
        with self.assertRaises(MODULE.Failure):
            MODULE.execute("cancel", {"id": "../x"}, 1000, self.runner({}), Path("m"), Path("h"))
        self.assertEqual(self.calls, [])

    def test_merge_refuses_copilot(self):
        with self.assertRaises(MODULE.Failure):
            MODULE.execute("merge", {"tab": "copilot"}, 1000, self.runner({}), Path("m"), Path("h"))

    def test_an_older_board_tool_is_asked_by_its_own_command_name(self):
        card = json.dumps({"id": "c1", "title": "Ask", "status": "review"})
        got = MODULE.execute("needs", {}, 1000, self.runner({("needs-bill", "--json"): (0, card, "")}), Path("m"), Path("h"))
        self.assertEqual("c1", got["cards"][0]["id"])
        self.assertEqual(["needs-user", "needs-bill"], [call[1] for call in self.calls])

    def test_needs_and_since_mark(self):
        needs = json.dumps({"cards": [{"id": "c1", "title": "Ask", "status": "waiting-on-user",
                                        "owner": "claude", "next": "Bill", "why": "menu", "note": "secret"}]})
        since = json.dumps({"marker": "2026-12-05T00:00:00Z", "cards": [
            {"id": "c2", "title": "Done", "status": "done", "owner": "pi"}]})
        replies = {
            ("needs-user", "--json"): (0, needs, ""),
            ("since", "--mark"): (0, "", ""),
            ("since", "--json"): (0, since, ""),
        }
        got = MODULE.execute("needs", {}, 1000, self.runner(replies), Path("m"), Path("h"))
        self.assertEqual(got["cards"][0]["why"], "menu")
        self.assertNotIn("note", got["cards"][0])
        marked = MODULE.execute("since", {"mark": True}, 1000, self.runner(replies), Path("m"), Path("h"))
        self.assertEqual(marked["marker"], "2026-12-05T00:00:00Z")
        self.assertEqual(marked["cards"][0]["id"], "c2")
        self.assertEqual(
            [call[1:] for call in self.calls],
            [["needs-user", "--json"], ["since", "--json"], ["since", "--mark"]],
        )

    def test_decisions_skip_secrets_and_a_missing_file(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "decisions.jsonl"
            self.assertEqual(
                MODULE.execute("decisions", {}, 1000, self.runner({}), path, Path(folder) / "t")["decisions"], [])
            path.write_text(
                '{"ts":"t1","quote":"do it","rule":"lean","section":"thrift","card":"c"}\n'
                '{"ts":"t2","quote":"sk-abc","rule":"no","section":"s","card":"c"}\n'
                'not json\n',
                encoding="utf-8")
            rows = MODULE.execute("decisions", {}, 1000, self.runner({}), path, Path(folder) / "t")["decisions"]
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["quote"], "do it")

    def test_quiet_forced_holds_and_a_pulse_expires(self):
        with tempfile.TemporaryDirectory() as folder:
            hold = Path(folder) / "typing.json"
            forced = MODULE.execute("quiet", {"typing": False, "forced": True}, 1000, self.runner({}), Path("m"), hold)
            self.assertTrue(forced["hold"])
            later = MODULE.read_hold(hold, 1000 + MODULE.HOLD_S + 5)
            self.assertTrue(later["hold"])
            aged = MODULE.read_hold(hold, 1000 + MODULE.FORCED_MAX_S + 1)
            self.assertFalse(aged["hold"])
            again = MODULE.execute(
                "quiet", {"typing": False, "forced": True}, 1000 + 800, self.runner({}), Path("m"), hold)
            self.assertTrue(again["hold"])
            self.assertEqual(json.loads(hold.read_text(encoding="utf-8"))["forced_at"], 1000)
            slid = MODULE.read_hold(hold, 1000 + MODULE.FORCED_MAX_S + 1)
            self.assertFalse(slid["hold"])
            pulse = MODULE.execute("quiet", {"typing": True, "forced": False}, 2000, self.runner({}), Path("m"), hold)
            self.assertTrue(pulse["hold"])
            stale = MODULE.read_hold(hold, 2000 + MODULE.HOLD_S + 1)
            self.assertFalse(stale["hold"])

    def test_gate_exit_codes(self):
        with tempfile.TemporaryDirectory() as folder:
            hold = Path(folder) / "typing.json"
            env_state = str(Path(folder))
            script = str(ROOT)
            clear = subprocess.run([sys.executable, "-I", "-B", script, "gate"], cwd=folder,
                                   capture_output=True, text=True, env={"COGLOAD_STATE": env_state, "PATH": "/usr/bin"})
            self.assertEqual(clear.returncode, 1)
            self.assertEqual(clear.stdout.strip(), "clear")
            MODULE.write_hold(hold, False, True, time.time())
            held = subprocess.run([sys.executable, "-I", "-B", script, "gate"], cwd=folder,
                                  capture_output=True, text=True, env={"COGLOAD_STATE": env_state, "PATH": "/usr/bin"})
            self.assertEqual(held.returncode, 0)
            self.assertEqual(held.stdout.strip(), "hold")

    def test_live_health_array_keeps_pane_and_context(self):
        # Live health --json on 2026-12-05: a JSON array, pane and ctx_pct.
        raw = """[
          {"pane":"claude","pane_id":"w2:p5","status":"working","model":"?","effort":"?",
           "ctx_pct":116.8,"quota_pct":61.0,"quota_age":930.4,"quota_hold":false,
           "skills":[],"queued":0,"stale":false,"cooldown":false},
          {"pane":"muse","model":"muse-wonder-full-1.0","effort":"medium","ctx_pct":null,
           "quota_pct":10.0,"skills":["caveman"],"queued":0,"stale":false}
        ]"""
        out = MODULE.execute("health", {}, 1000, self.runner({("--json",): (0, raw, "")}), Path("m"), Path("h"))
        claude = out["panes"][0]
        self.assertEqual(claude["tab"], "claude")
        self.assertEqual(claude["context_pct"], 116.8)
        self.assertEqual(claude["reasoning"], "?")
        self.assertNotIn("pane_id", claude)
        self.assertEqual(out["panes"][1]["skills"], ["caveman"])
        self.assertIsNone(out["panes"][1]["context_pct"])

    def test_live_needs_and_since_json_lines(self):
        # needs-user --json and since --json print one card object per line. A single object,
        # a bare array, and empty success are the other shapes the same commands can emit.
        needs = "\n".join([
            json.dumps({
                "id": "hd2215-menu-tidy", "title": "tidy the chat menu", "status": "waiting",
                "owner": "claude", "next": "merge", "requested": "", "asana": "",
                "reasons": ["menu-pending"], "depends_on": [],
            }),
            json.dumps({
                "id": "disk-and-push-crons", "title": "Replace push-CI cron", "status": "review",
                "owner": "hermes", "reasons": ["menu-pending", "next-names-user"],
            }),
        ])
        got = MODULE.execute(
            "needs", {}, 1000, self.runner({("needs-user", "--json"): (0, needs, "")}), Path("m"), Path("h"))
        self.assertEqual(got["cards"][0]["reasons"], ["menu-pending"])
        self.assertNotIn("asana", got["cards"][0])
        self.assertEqual(got["cards"][1]["id"], "disk-and-push-crons")
        one = json.dumps({"id": "hd2215-menu-tidy", "title": "tidy", "status": "waiting", "reasons": ["menu-pending"]})
        single = MODULE.execute(
            "needs", {}, 1000, self.runner({("needs-user", "--json"): (0, one, "")}), Path("m"), Path("h"))
        self.assertEqual(single["cards"][0]["id"], "hd2215-menu-tidy")
        bare = json.dumps([{"id": "c9", "title": "Nine", "status": "review"}])
        array = MODULE.execute(
            "needs", {}, 1000, self.runner({("needs-user", "--json"): (0, bare, "")}), Path("m"), Path("h"))
        self.assertEqual(array["cards"][0]["id"], "c9")
        empty = MODULE.execute(
            "needs", {}, 1000, self.runner({("needs-user", "--json"): (0, "", "")}), Path("m"), Path("h"))
        self.assertEqual(empty["cards"], [])
        since = json.dumps({
            "id": "hermes-ki28-restore", "title": "restore", "status": "done", "owner": "hermes",
            "marker": "2026-12-05T18:00:00+00:00", "requested": "", "asana": "",
        })
        looked = MODULE.execute(
            "since", {}, 1000, self.runner({("since", "--json"): (0, since, "")}), Path("m"), Path("h"))
        self.assertEqual(looked["marker"], "2026-12-05T18:00:00+00:00")
        self.assertEqual(looked["cards"][0]["marker"], "2026-12-05T18:00:00+00:00")
        bad = self.runner({("since", "--json"): (2, "not json", ""), ("since", "--mark"): (0, "{}", "")})
        with self.assertRaises(MODULE.Failure):
            MODULE.execute("since", {"mark": True}, 1000, bad, Path("m"), Path("h"))
        self.assertNotIn(["since", "--mark"], [call[1:] for call in self.calls])

    def test_info_over_stdio(self):
        done = subprocess.run(
            [sys.executable, "-I", "-B", str(ROOT), "info"],
            input="{}", capture_output=True, text=True, timeout=10)
        self.assertEqual(done.returncode, 0)
        reply = json.loads(done.stdout)
        self.assertTrue(reply["ok"])
        self.assertEqual(reply["interface_version"], 1)
        self.assertEqual(reply["plugin_id"], "herdrdroid.cogload")


if __name__ == "__main__":
    unittest.main()
