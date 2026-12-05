"""Coordinator plugin: normalized replies, no message bodies, typing hold."""

import importlib.util
import json
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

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

    def test_needs_and_since_mark(self):
        needs = json.dumps({"cards": [{"id": "c1", "title": "Ask", "status": "waiting-on-user",
                                        "owner": "claude", "next": "Bill", "why": "menu", "note": "secret"}]})
        since = json.dumps({"marker": "2026-12-05T00:00:00Z", "cards": [
            {"id": "c2", "title": "Done", "status": "done", "owner": "pi"}]})
        replies = {
            ("needs-bill", "--json"): (0, needs, ""),
            ("since", "--mark"): (0, "", ""),
            ("since", "--json"): (0, since, ""),
        }
        got = MODULE.execute("needs", {}, 1000, self.runner(replies), Path("m"), Path("h"))
        self.assertEqual(got["cards"][0]["why"], "menu")
        self.assertNotIn("note", got["cards"][0])
        marked = MODULE.execute("since", {"mark": True}, 1000, self.runner(replies), Path("m"), Path("h"))
        self.assertEqual(marked["marker"], "2026-12-05T00:00:00Z")
        self.assertEqual(marked["cards"][0]["id"], "c2")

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
