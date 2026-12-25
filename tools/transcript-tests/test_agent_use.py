"""The agent token reader in app/src/main/assets/agent_use.py, on made-up session logs.
Run: python3 -I tools/transcript-tests/test_agent_use.py"""
import json
import os
import sys
import tempfile
import time
import types
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "agent_use.py")


def load(home):
    """The script without its last line, which runs main() as soon as the file is loaded."""
    os.environ["HOME"] = home
    with open(SCRIPT) as fh:
        src = fh.read().rstrip()
    assert src.endswith("main()")
    mod = types.ModuleType("agent_use_under_test")
    mod.__file__ = SCRIPT
    exec(compile(src[: -len("main()")], SCRIPT, "exec"), mod.__dict__)
    mod.HOME = home
    return mod


def write(path, obj):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as fh:
        json.dump(obj, fh)


def lines(path, rows):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as fh:
        for r in rows:
            fh.write(json.dumps(r) + "\n")


CLAUDE_USAGE = {"input_tokens": 100, "cache_read_input_tokens": 10, "cache_creation_input_tokens": 5, "output_tokens": 20}


def claude_row(mid, day="2026-12-25", usage=None):
    return {"timestamp": day + "T10:00:00Z", "message": {"id": mid, "model": "claude-sonnet-4-5", "usage": usage or CLAUDE_USAGE}}


def codex_row(day, last, model="gpt-6.3-astra"):
    return {"timestamp": day + "T10:00:00Z", "type": "event_msg",
            "payload": {"type": "token_count", "model": model, "info": {"last_token_usage": last, "total_token_usage": last}}}


def pi_row(eid, day, usage, model="llmproxy/longcat"):
    return {"id": eid, "timestamp": day + "T10:00:00Z",
            "message": {"role": "assistant", "model": model, "usage": usage}}


class AgentUseTest(unittest.TestCase):
    def test_claude_counts_a_repeated_message_once(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-home-x", "s.jsonl")
            lines(p, [claude_row("m1"), claude_row("m1"), claude_row("m2", usage={"input_tokens": 50, "output_tokens": 7})])
            t = load(home)
            r = t.read({"agent": "claude", "cwd": "/home/x", "seconds": 2})
            self.assertEqual(len(r["rows"]), 1)
            row = r["rows"][0]
            self.assertEqual((row["input"], row["cached"], row["write"], row["output"], row["replies"]), (150, 10, 5, 27, 2))

    def test_codex_takes_the_last_turn_each_record(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".codex", "sessions", "2026", "12", "25", "r.jsonl")
            lines(p, [
                {"timestamp": "2026-12-25T10:00:00Z", "type": "session_meta", "payload": {"cwd": "/home/x", "model": "gpt-6.3-astra"}},
                codex_row("2026-12-25", {"input_tokens": 100, "cached_input_tokens": 10, "cache_write_input_tokens": 2, "output_tokens": 5, "reasoning_output_tokens": 1}),
                codex_row("2026-12-25", {"input_tokens": 200, "cached_input_tokens": 20, "cache_write_input_tokens": 3, "output_tokens": 7, "reasoning_output_tokens": 2}),
            ])
            t = load(home)
            row = t.read({"agent": "codex", "cwd": "/home/x", "seconds": 2})["rows"][0]
            # Cached input is a part of input, so it is taken out of the input count, not added to it.
            self.assertEqual((row["input"], row["cached"], row["write"], row["output"]), (270, 30, 5, 15))

    def test_pi_counts_a_copied_entry_once(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".pi", "agent", "sessions", "--home-x--", "p.jsonl")
            usage = {"input": 100, "output": 20, "reasoning": 3, "cacheRead": 10, "cacheWrite": 2, "totalTokens": 132, "cost": {"total": 0.5}}
            lines(p, [pi_row("e1", "2026-12-25", usage), pi_row("e1", "2026-12-25", usage),
                      pi_row("e2", "2026-12-25", {"input": 50, "output": 7, "reasoning": 1, "cost": {"total": 0.1}})])
            t = load(home)
            row = t.read({"agent": "pi", "cwd": "/home/x", "seconds": 2})["rows"][0]
            self.assertEqual((row["input"], row["cached"], row["write"], row["output"], row["cost"], row["replies"]), (150, 10, 2, 31, 0.6, 2))

    def test_a_growing_file_and_a_cut_last_line(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-home-x", "s.jsonl")
            lines(p, [claude_row("m1")])
            t = load(home)
            self.assertEqual(t.read({"agent": "claude", "cwd": "/home/x", "seconds": 2})["rows"][0]["input"], 100)
            with open(p, "a") as fh:
                fh.write(json.dumps(claude_row("m2", usage={"input_tokens": 50, "output_tokens": 7})) + "\n")
            self.assertEqual(t.read({"agent": "claude", "cwd": "/home/x", "seconds": 2})["rows"][0]["input"], 150)
            with open(p, "a") as fh:
                fh.write(json.dumps(claude_row("m3", usage={"input_tokens": 9, "output_tokens": 1})))  # no newline yet
            cut = t.read({"agent": "claude", "cwd": "/home/x", "seconds": 2})
            self.assertEqual(cut["rows"][0]["input"], 150)
            self.assertFalse(cut["complete"])
            with open(p, "a") as fh:
                fh.write("\n")
            self.assertEqual(t.read({"agent": "claude", "cwd": "/home/x", "seconds": 2})["rows"][0]["input"], 159)

    def test_a_file_with_no_numbers_says_why(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-home-x", "s.jsonl")
            lines(p, [{"timestamp": "2026-12-25T10:00:00Z", "message": {"id": "m1", "model": "m"}}])
            t = load(home)
            r = t.read({"agent": "claude", "cwd": "/home/x", "seconds": 2})
            self.assertEqual(r["rows"], [])
            self.assertIn("no token counts", r["why"])

    def test_a_marker_in_the_message_text_never_comes_out(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-home-x", "s.jsonl")
            row = claude_row("m1")
            row["message"]["content"] = "MARKER-XYZ a secret-looking value"
            lines(p, [row])
            t = load(home)
            r = t.read({"agent": "claude", "cwd": "/home/x", "seconds": 2})
            self.assertNotIn("MARKER-XYZ", json.dumps(r))

    def test_a_200_mb_file_stays_under_the_time_limit(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-home-x", "s.jsonl")
            row = json.dumps(claude_row("m1"))
            os.makedirs(os.path.dirname(p), exist_ok=True)
            with open(p, "w") as fh:
                chunk = (row + "\n") * 2000
                for _ in range(5000):  # about 200 MB
                    fh.write(chunk)
            t = load(home)
            start = time.monotonic()
            r = t.read({"agent": "claude", "cwd": "/home/x", "seconds": 2})
            took = time.monotonic() - start
            self.assertFalse(r["complete"])
            self.assertLess(took, 10.0)
            self.assertGreater(r["rows"][0]["input"], 0)


if __name__ == "__main__":
    unittest.main()
