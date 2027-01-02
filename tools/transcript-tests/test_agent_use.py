"""The agent token reader in app/src/main/assets/agent_use.py, on made-up session logs.
Run: python3 -I tools/transcript-tests/test_agent_use.py"""
import datetime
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


def state_file(home, agent, cwd):
    import hashlib
    slug = "".join(c if c.isalnum() or c in "._-" else "_" for c in agent)
    h = hashlib.sha1(cwd.encode("utf-8")).hexdigest()[:16]
    return os.path.join(home, ".herdrdroid", "usage-state", slug + "-" + h + ".json")


# The reader keeps eight days, so a fixed date would fall out of them.
DAY = (datetime.date.today() - datetime.timedelta(days=1)).isoformat()
OLD_DAY = (datetime.date.today() - datetime.timedelta(days=55)).isoformat()

CLAUDE_USAGE = {"input_tokens": 100, "cache_read_input_tokens": 10, "cache_creation_input_tokens": 5, "output_tokens": 20}


def claude_row(mid, day=DAY, usage=None):
    return {"timestamp": day + "T10:00:00Z", "message": {"id": mid, "model": "claude-sonnet-4-5", "usage": usage or CLAUDE_USAGE}}


def codex_event(day, total, model="gpt-6.3-astra"):
    return {"timestamp": day + "T10:00:00Z", "type": "event_msg",
            "payload": {"type": "token_count", "model": model,
                        "info": {"last_token_usage": total, "total_token_usage": total}}}


def codex_log(path, cwd, rows):
    lines(path, [{"timestamp": DAY + "T10:00:00Z", "type": "session_meta", "payload": {"cwd": cwd, "model": "gpt-6.3-astra"}}] + rows)


def pi_row(eid, day, usage, model="llmproxy/longcat"):
    return {"id": eid, "timestamp": day + "T10:00:00Z",
            "message": {"role": "assistant", "model": model, "usage": usage}}


class AgentUseTest(unittest.TestCase):
    def test_claude_counts_a_repeated_message_once(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "s.jsonl")
            lines(p, [claude_row("m1"), claude_row("m1"), claude_row("m2", usage={"input_tokens": 50, "output_tokens": 7})])
            t = load(home)
            r = t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})
            self.assertEqual(len(r["rows"]), 1)
            row = r["rows"][0]
            self.assertEqual((row["input"], row["cached"], row["write"], row["output"], row["replies"]), (150, 10, 5, 27, 2))

    def test_h1_folders_do_not_add_together(self):
        with tempfile.TemporaryDirectory() as home:
            a = os.path.join(home, ".claude", "projects", "-w-a", "s.jsonl")
            b = os.path.join(home, ".claude", "projects", "-w-b", "s.jsonl")
            lines(a, [claude_row("a1")])
            lines(b, [claude_row("b1", usage={"input_tokens": 1000, "output_tokens": 1})])
            t = load(home)
            self.assertEqual(t.read({"agent": "claude", "cwd": "/w/a", "seconds": 2})["rows"][0]["input"], 100)
            self.assertEqual(t.read({"agent": "claude", "cwd": "/w/b", "seconds": 2})["rows"][0]["input"], 1000)
            self.assertEqual(t.read({"agent": "claude", "cwd": "/w/a", "seconds": 2})["rows"][0]["input"], 100)

    def test_h2_claude_subagents_are_read(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "session-1", "subagents", "sub.jsonl")
            lines(p, [claude_row("s1")])
            t = load(home)
            row = t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})["rows"][0]
            self.assertEqual(row["input"], 100)

    def test_h3_reasoning_is_not_counted_twice(self):
        with tempfile.TemporaryDirectory() as home:
            c = os.path.join(home, ".codex", "sessions", "2026", "12", "25", "r.jsonl")
            codex_log(c, "/w/x", [codex_event(DAY, {"input_tokens": 100, "cached_input_tokens": 10, "cache_write_input_tokens": 2, "output_tokens": 7, "reasoning_output_tokens": 2})])
            t = load(home)
            row = t.read({"agent": "codex", "cwd": "/w/x", "seconds": 2})["rows"][0]
            # codex's output_tokens already holds its reasoning.
            self.assertEqual((row["input"], row["cached"], row["write"], row["output"]), (90, 10, 2, 7))
            p = os.path.join(home, ".pi", "agent", "sessions", "--w-x--", "p.jsonl")
            lines(p, [pi_row("e1", DAY, {"input": 100, "output": 20, "reasoning": 3, "cacheRead": 10, "cacheWrite": 2, "totalTokens": 132})])
            row = t.read({"agent": "pi", "cwd": "/w/x", "seconds": 2})["rows"][0]
            # pi's output already holds its reasoning too.
            self.assertEqual((row["input"], row["cached"], row["write"], row["output"]), (100, 10, 2, 20))

    def test_h4_codex_takes_the_difference_of_the_running_total(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".codex", "sessions", "2026", "12", "25", "r.jsonl")
            codex_log(p, "/w/x", [
                codex_event(DAY, {"input_tokens": 100, "cached_input_tokens": 10, "cache_write_input_tokens": 2, "output_tokens": 5}),
                codex_event(DAY, {"input_tokens": 100, "cached_input_tokens": 10, "cache_write_input_tokens": 2, "output_tokens": 5}),
                codex_event(DAY, {"input_tokens": 200, "cached_input_tokens": 20, "cache_write_input_tokens": 3, "output_tokens": 7}),
            ])
            t = load(home)
            row = t.read({"agent": "codex", "cwd": "/w/x", "seconds": 2})["rows"][0]
            self.assertEqual((row["input"], row["cached"], row["write"], row["output"]), (180, 20, 3, 7))
            # A resumed session starts again from its first total, which is counted as the new count.
            q = os.path.join(home, ".codex", "sessions", "2026", "12", "25", "resumed.jsonl")
            codex_log(q, "/w/y", [
                codex_event(DAY, {"input_tokens": 500, "cached_input_tokens": 0, "cache_write_input_tokens": 0, "output_tokens": 50}),
                codex_event(DAY, {"input_tokens": 200, "cached_input_tokens": 0, "cache_write_input_tokens": 0, "output_tokens": 20}),
            ])
            row = t.read({"agent": "codex", "cwd": "/w/y", "seconds": 2})["rows"][0]
            self.assertEqual((row["input"], row["output"]), (700, 70))

    def test_h6_codex_keeps_the_folder_of_each_log(self):
        with tempfile.TemporaryDirectory() as home:
            a = os.path.join(home, ".codex", "sessions", "2026", "12", "25", "a.jsonl")
            b = os.path.join(home, ".codex", "sessions", "2026", "12", "25", "b.jsonl")
            codex_log(a, "/w/a", [codex_event(DAY, {"input_tokens": 100, "cached_input_tokens": 0, "cache_write_input_tokens": 0, "output_tokens": 1})])
            codex_log(b, "/w/b", [codex_event(DAY, {"input_tokens": 1000, "cached_input_tokens": 0, "cache_write_input_tokens": 0, "output_tokens": 1})])
            t = load(home)
            self.assertEqual(t.read({"agent": "codex", "cwd": "/w/a", "seconds": 2})["rows"][0]["input"], 100)
            with open(state_file(home, "codex", "/w/a")) as fh:
                cached = json.load(fh)["cwd"]
            self.assertEqual(cached[a], "/w/a")
            self.assertEqual(cached[b], "/w/b")
            self.assertEqual(t.read({"agent": "codex", "cwd": "/w/b", "seconds": 2})["rows"][0]["input"], 1000)

    def test_m1_a_copied_entry_is_counted_once(self):
        with tempfile.TemporaryDirectory() as home:
            a = os.path.join(home, ".claude", "projects", "-w-x", "a.jsonl")
            b = os.path.join(home, ".claude", "projects", "-w-x", "b.jsonl")
            lines(a, [claude_row("m1")])
            lines(b, [claude_row("m1")])
            t = load(home)
            row = t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})["rows"][0]
            self.assertEqual(row["input"], 100)

    def test_f1_a_log_rewritten_shorter_keeps_its_counts(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "s.jsonl")
            lines(p, [claude_row("m1")])
            t = load(home)
            self.assertEqual(t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})["rows"][0]["input"], 100)
            # A shake rewrites the log shorter with the same entry id.
            lines(p, [{"timestamp": DAY + "T10:00:00Z", "message": {"id": "m1", "model": "m", "usage": {"input_tokens": 50}}}])
            self.assertEqual(t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})["rows"][0]["input"], 50)
            # A copy of the same entry in another file still counts once.
            q = os.path.join(home, ".claude", "projects", "-w-x", "copy.jsonl")
            lines(q, [claude_row("m1")])
            self.assertEqual(t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})["rows"][0]["input"], 50)

    def test_f5_unknown_days_are_not_kept_as_ids(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "s.jsonl")
            lines(p, [{"message": {"id": "u1", "model": "m", "usage": {"input_tokens": 100}}}])
            t = load(home)
            t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})
            with open(state_file(home, "claude", "/w/x")) as fh:
                self.assertEqual(json.load(fh)["ids"], {})

    def test_m2_gone_files_and_old_days_are_dropped(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "s.jsonl")
            old = OLD_DAY
            lines(p, [claude_row("m1", day=old), claude_row("m2")])
            t = load(home)
            r = t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})
            self.assertEqual([row["day"] for row in r["rows"]], [DAY])
            os.remove(p)
            t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})
            with open(state_file(home, "claude", "/w/x")) as fh:
                st = json.load(fh)
            self.assertNotIn(p, st["files"])

    def test_a_growing_file_and_a_cut_last_line(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "s.jsonl")
            lines(p, [claude_row("m1")])
            t = load(home)
            self.assertEqual(t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})["rows"][0]["input"], 100)
            with open(p, "a") as fh:
                fh.write(json.dumps(claude_row("m2", usage={"input_tokens": 50, "output_tokens": 7})) + "\n")
            self.assertEqual(t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})["rows"][0]["input"], 150)
            with open(p, "a") as fh:
                fh.write(json.dumps(claude_row("m3", usage={"input_tokens": 9, "output_tokens": 1})))  # no newline yet
            cut = t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})
            self.assertEqual(cut["rows"][0]["input"], 150)
            self.assertFalse(cut["complete"])
            with open(p, "a") as fh:
                fh.write("\n")
            self.assertEqual(t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})["rows"][0]["input"], 159)

    def test_a_file_with_no_numbers_says_why(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "s.jsonl")
            lines(p, [{"timestamp": DAY + "T10:00:00Z", "message": {"id": "m1", "model": "m"}}])
            t = load(home)
            r = t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})
            self.assertEqual(r["rows"], [])
            self.assertIn("no token counts", r["why"])

    def test_a_marker_in_the_message_text_never_comes_out(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "s.jsonl")
            row = claude_row("m1")
            row["message"]["content"] = "MARKER-XYZ a secret-looking value"
            lines(p, [row])
            t = load(home)
            r = t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})
            self.assertNotIn("MARKER-XYZ", json.dumps(r))

    def test_a_long_line_is_skipped_and_the_read_goes_on(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "s.jsonl")
            os.makedirs(os.path.dirname(p), exist_ok=True)
            with open(p, "wb") as fh:
                fh.write(b'{"message":{"id":"big","model":"m"},"x":"' + b"z" * (9 * 1024 * 1024) + b'"}\n')
                fh.write(json.dumps(claude_row("m2")).encode() + b"\n")
            t = load(home)
            row = t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})["rows"][0]
            self.assertEqual(row["input"], 100)

    def test_a_200_mb_file_stays_under_the_time_limit(self):
        with tempfile.TemporaryDirectory() as home:
            p = os.path.join(home, ".claude", "projects", "-w-x", "s.jsonl")
            row = json.dumps(claude_row("m1"))
            os.makedirs(os.path.dirname(p), exist_ok=True)
            with open(p, "w") as fh:
                chunk = (row + "\n") * 2000
                for _ in range(400):  # about 185 MB
                    fh.write(chunk)
            t = load(home)
            start = time.monotonic()
            r = t.read({"agent": "claude", "cwd": "/w/x", "seconds": 2})
            took = time.monotonic() - start
            self.assertFalse(r["complete"])
            self.assertLess(took, 10.0)
            self.assertGreater(r["rows"][0]["input"], 0)


if __name__ == "__main__":
    unittest.main()
