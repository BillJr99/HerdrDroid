#!/usr/bin/env python3
"""Context-breakdown action for app/src/main/assets/agent_use.py and opencode_use.py.

Repo fixtures checked first (hd238 B):
- claude: app/src/test/resources/bg-tasks-2215/session.jsonl has tool_use/tool_result lines but
  NO compact_boundary and no file-read tool (Bash only); app/src/test/resources/bg-tasks-2215/subagent.jsonl
  line 2 carries "isSidechain": true. So claude compaction and file reads are exercised on synthetic
  records below, and the subagent exclusion on the real fixture shape.
- codex, pi, omp, opencode: no repo fixture. Their tests build the record shapes the readers parse;
  where a shape is not proven by a fixture (compaction marker, OpenCode compaction), the reply says so.

Run: python3 -I tools/agent-use/test_context_parts.py
"""
import json
import os
import sqlite3
import tempfile
import types
import unittest

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main")
AGENT_USE = os.path.join(ROOT, "assets", "agent_use.py")
OPENCODE_USE = os.path.join(ROOT, "assets", "opencode_use.py")

with open(AGENT_USE) as fh:
    use = types.ModuleType("agent_use")
    # The asset ends with a bare main(); tests call read() themselves.
    exec(compile(fh.read().replace("\nmain()\n", "\n"), AGENT_USE, "exec"), use.__dict__)
with open(OPENCODE_USE) as fh:
    oc = types.ModuleType("opencode_use")
    exec(compile(fh.read(), OPENCODE_USE, "exec"), oc.__dict__)


def write(path, rows):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as fh:
        for r in rows:
            fh.write(json.dumps(r) + "\n")


class PartsBase(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = tmp.name
        use.HOME = self.home

    CWD = "/home/dev/work"

    def parts(self, agent, cwd=CWD, session="sess-alpha"):
        return use.read({"action": "parts", "agent": agent, "cwd": cwd, "session": session})


class ClaudeParts(PartsBase):
    def log(self, name="sess-alpha.jsonl", slug="-home-dev-work"):
        d = os.path.join(self.home, ".claude", "projects", slug)
        p = os.path.join(d, name + ".jsonl")
        return p

    def test_last_request_total_and_file_read_group(self):
        write(self.log(), [
            {"type": "user", "message": {"role": "user", "content": "hello"}},
            {"type": "assistant", "message": {"role": "assistant", "content": [
                {"type": "tool_use", "id": "t1", "name": "Read",
                 "input": {"file_path": "/work/src/a.kt"}}],
                "usage": {"input_tokens": 10, "cache_read_input_tokens": 100, "cache_creation_input_tokens": 5, "output_tokens": 7}}},
            {"type": "user", "message": {"role": "user", "content": [
                {"type": "tool_result", "tool_use_id": "t1", "content": "fun main() {}"}]}},
            {"type": "assistant", "message": {"role": "assistant", "content": [
                {"type": "text", "text": "done"}],
                "usage": {"input_tokens": 20, "cache_read_input_tokens": 200, "cache_creation_input_tokens": 0, "output_tokens": 9}}},
        ])
        out = self.parts("claude")
        self.assertEqual(220, out["total"])  # last request: 20 + 200 + 0, never a session sum
        labels = {p["label"]: p for p in out["parts"]}
        self.assertEqual(len("fun main() {}"), labels["/work/src/a.kt"]["chars"])
        self.assertEqual(len("hello"), labels["Your messages"]["chars"])
        self.assertEqual(len("done"), labels["Agent's messages"]["chars"])

    def test_compaction_resets_and_subagent_is_not_counted(self):
        write(self.log(), [
            {"type": "user", "message": {"role": "user", "content": "before the cut"}},
            {"type": "system", "subtype": "compact_boundary", "summary": "a long summary"},
            {"type": "assistant", "message": {"role": "assistant", "content": [{"type": "text", "text": "after"}], "usage": {"input_tokens": 1, "cache_read_input_tokens": 2}}},
        ])
        # A subagent log beside the main one must never be walked (main chat only).
        write(self.log("subagents/agent-x"), [
            {"type": "assistant", "isSidechain": True, "message": {"role": "assistant", "content": [{"type": "text", "text": "side"}], "usage": {"input_tokens": 999, "cache_read_input_tokens": 999}}},
        ])
        out = self.parts("claude")
        labels = {p["label"]: p for p in out["parts"]}
        self.assertNotIn("before the cut", labels.get("Your messages", {}).get("label", ""))
        self.assertEqual(len("a long summary"), labels["Compaction summary"]["chars"])
        self.assertEqual(len("after"), labels["Agent's messages"]["chars"])

    def test_pictures_count_only_and_names_are_redacted(self):
        write(self.log(), [
            {"type": "user", "message": {"role": "user", "content": [
                {"type": "image", "source": {"type": "base64", "data": "AAAA"}}]}},
            {"type": "assistant", "message": {"role": "assistant", "content": [
                {"type": "tool_use", "id": "t2", "name": "read_file",
                 "input": {"path": "/work/token=sk-ant-abcdef123456/file.txt"}}], "usage": {"input_tokens": 1}}},
            {"type": "user", "message": {"role": "user", "content": [
                {"type": "tool_result", "tool_use_id": "t2", "content": "x" * 40}]}},
        ])
        out = self.parts("claude")
        pics = [p for p in out["parts"] if p["label"] == "Pictures"]
        self.assertEqual(1, pics[0]["count"])
        labels = {p["label"] for p in out["parts"]}
        self.assertFalse(any("sk-ant" in l for l in labels))

    def test_only_the_live_log_and_unknown_session(self):
        write(self.log("sess-old.jsonl"), [
            {"type": "assistant", "message": {"role": "assistant", "content": [{"type": "text", "text": "old"}],
                                            "usage": {"input_tokens": 7, "cache_read_input_tokens": 0, "cache_creation_input_tokens": 0}}},
        ])
        write(self.log("sess-new.jsonl"), [
            {"type": "assistant", "message": {"role": "assistant", "content": [{"type": "text", "text": "new"}],
                                            "usage": {"input_tokens": 9, "cache_read_input_tokens": 0, "cache_creation_input_tokens": 0}}},
        ])
        self.assertEqual(7, self.parts("claude", session="sess-old")["total"])
        self.assertEqual(9, self.parts("claude", session="sess-new")["total"])
        missing = self.parts("claude", session="nope")
        self.assertIsNone(missing["total"])
        self.assertIn("no log for this session", missing["why"])
        no_session = use.read({"action": "parts", "agent": "claude", "cwd": self.CWD})
        self.assertIsNone(no_session["total"])
        self.assertIn("session is unknown", no_session["why"])

    def test_a_long_log_is_walked_from_its_end(self):
        old = use.PARTS_MAX_BYTES
        use.PARTS_MAX_BYTES = 20 * 1024
        self.addCleanup(lambda: setattr(use, "PARTS_MAX_BYTES", old))
        rows = [{"type": "user", "message": {"role": "user", "content": "old news"}} for _ in range(600)]
        rows.append({"type": "system", "subtype": "compact_boundary", "summary": "cut"})
        rows.append({"type": "assistant", "message": {"role": "assistant", "content": [{"type": "text", "text": "new"}],
                                                "usage": {"input_tokens": 11, "cache_read_input_tokens": 0, "cache_creation_input_tokens": 0}}})
        write(self.log(), rows)
        out = self.parts("claude")
        self.assertTrue(out["cut"])
        self.assertEqual(11, out["total"])
        self.assertIn("oldest", out["why"])
        self.assertFalse(any(p["label"] == "Your messages" for p in out["parts"]))

    def test_a_full_path_session_matches_its_own_log(self):
        write(self.log(), [
            {"type": "assistant", "message": {"role": "assistant", "content": [{"type": "text", "text": "path"}],
                                            "usage": {"input_tokens": 13, "cache_read_input_tokens": 0, "cache_creation_input_tokens": 0}}},
        ])
        out = self.parts("claude", session=self.log())
        self.assertEqual(13, out["total"])

    def test_cut_says_so(self):
        old = use.PARTS_MAX_BYTES
        use.PARTS_MAX_BYTES = 1
        self.addCleanup(lambda: setattr(use, "PARTS_MAX_BYTES", old))
        write(self.log(), [{"type": "assistant", "message": {"role": "assistant", "content": [{"type": "text", "text": "x" * 500}], "usage": {"input_tokens": 1}}}])
        out = self.parts("claude")
        self.assertTrue(out["cut"])
        self.assertIn("oldest", out["why"])


class CodexParts(PartsBase):
    def test_last_token_usage_not_the_session_sum(self):
        d = os.path.join(self.home, ".codex", "sessions", "2026", "01", "01")
        write(os.path.join(d, "sess-beta-rollout.jsonl"), [
            {"type": "event_msg", "payload": {"cwd": "/home/dev/work", "type": "token_count", "info": {
                "total_token_usage": {"input_tokens": 9999, "cached_input_tokens": 8888, "cache_write_input_tokens": 7777, "output_tokens": 666},
                "last_token_usage": {"input_tokens": 5, "cached_input_tokens": 50, "cache_write_input_tokens": 2, "output_tokens": 9}}},
             },
            {"type": "response_item", "payload": {"type": "function_call", "call_id": "c1", "name": "shell", "arguments": "{\"command\":\"ls\"}"}},
            {"type": "response_item", "payload": {"type": "function_call_output", "call_id": "c1", "output": "a\\nb\\n"}},
        ])
        out = self.parts("codex", session="sess-beta")
        self.assertEqual(5, out["total"])  # input_tokens already holds cached tokens
        labels = {p["label"]: p for p in out["parts"]}
        self.assertEqual(len("a\\nb\\n"), labels["shell"]["chars"])


class PiParts(PartsBase):
    def test_folder_wildcards_are_literal(self):
        root = os.path.join(self.home, ".pi", "agent", "sessions")
        write(os.path.join(root, "--home-dev-work--", "other.jsonl"), [])
        self.assertEqual([], use.files_for("pi", "/home/dev/w*rk", {}))

    def test_pi_and_omp_share_the_reader(self):
        for agent, root in (("pi", ".pi"), ("omp", ".omp")):
            with self.subTest(agent=agent):
                d = os.path.join(self.home, root, "agent", "sessions", "--home-dev-work--")
                write(os.path.join(d, "sess-gamma.jsonl"), [
                    {"type": "message", "id": "m1", "message": {"role": "user", "content": "hi there"}},
                    {"type": "message", "id": "m2", "message": {"role": "assistant", "content": [
                        {"type": "toolCall", "id": "t1", "name": "Read", "arguments": {"file_path": "/work/b.kt"}}],
                        "usage": {"input": 4, "cacheRead": 40, "cacheWrite": 1, "output": 2, "cost": {"total": 0.01}}}},
                    {"type": "message", "id": "m3", "message": {"role": "toolResult", "toolCallId": "t1", "content": "class B"}},
                ])
                out = self.parts(agent, session="sess-gamma")
                self.assertEqual(45, out["total"])
                labels = {p["label"]: p for p in out["parts"]}
                self.assertEqual(len("class B"), labels["/work/b.kt"]["chars"])


class OpenCodeParts(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = tmp.name

    def db(self):
        path = os.path.join(self.home, ".local", "share", "opencode", "opencode.db")
        os.makedirs(os.path.dirname(path), exist_ok=True)
        c = sqlite3.connect(path)
        self.addCleanup(c.close)
        c.execute("create table session_v2 (id text, directory text, title text, time_updated integer)")
        c.execute("create table session_message (id text, session_id text, type text, seq integer, data text, time_created integer)")
        c.execute("create table session_part (session_id text, message_id text, data text, ordinal integer)")
        c.execute("create table blob_ref (session_id text, message_id text, hash text, seq integer)")
        c.execute("create table blob (hash text, mime text, bytes integer)")
        c.execute("insert into session_v2 values ('s1','/home/dev/work','w',1)")
        return c

    def test_part_byte_budget_and_tool_redaction(self):
        c = self.db()
        c.execute("insert into session_message values ('a','s1','assistant',1,'{}',1)")
        data = json.dumps({"type": "tool", "name": "token=sampletool", "state": {"content": "ok"}})
        c.execute("insert into session_part values ('s1','a',?,0)", (data,))
        c.commit()
        req = {"action": "parts", "cwd": "/home/dev/work", "session": "s1"}
        out = oc.read(req, self.home)
        self.assertEqual("•••", out["parts"][0]["label"])
        self.addCleanup(setattr, oc, "PARTS_MAX_BYTES", oc.PARTS_MAX_BYTES)
        oc.PARTS_MAX_BYTES = len(data) + 1
        out = oc.read(req, self.home)
        self.assertTrue(out["cut"])
        self.assertEqual([], out["parts"])

    def test_parts_from_messages_blobs_and_last_tokens(self):
        c = self.db()
        user_data = json.dumps({"text": "please read"})
        c.execute("insert into session_message values ('u1','s1','user',1,?,1)", (user_data,))
        assistant = {"modelID": "m", "providerID": "p",
                     "tokens": {"input": 6, "cache": {"read": 60, "write": 3}, "output": 4},
                     "content": [{"type": "tool", "name": "read",
                                  "state": {"status": "completed", "input": {"file_path": "/home/dev/work/c.kt"}, "content": "val c"}}]}
        c.execute("insert into session_message values ('a1','s1','assistant',2,?,2)", (json.dumps(assistant),))
        c.execute("insert into session_part values ('s1','a1', ?, 0)", (json.dumps({"type": "text", "text": "here"}),))
        c.execute("insert into blob_ref values ('s1','u1','h1',1)")
        c.execute("insert into blob values ('h1','image/png',2048)")
        c.commit()
        out = oc.read({"action": "parts", "cwd": "/home/dev/work", "session": "s1"}, self.home)
        self.assertEqual(69, out["total"])
        labels = {p["label"]: p for p in out["parts"]}
        self.assertEqual(len("val c"), labels["/home/dev/work/c.kt"]["chars"])
        self.assertEqual(1, labels["Pictures"]["count"])
        self.assertEqual(len("please read"), labels["Your messages"]["chars"])
        self.assertEqual(len("here"), labels["Agent's messages"]["chars"])
        self.assertIn("no compaction mark", out["why"])

    def test_file_names_are_redacted(self):
        c = self.db()
        a = {"modelID": "m", "providerID": "p",
             "content": [{"type": "tool", "name": "read",
                          "state": {"status": "completed",
                                       "input": {"file_path": "/work/token=sk-ant-abcdef123456.txt"},
                                       "content": "x"}}]}
        c.execute("insert into session_message values ('a1','s1','assistant',1,?,1)", (json.dumps(a),))
        c.commit()
        out = oc.read({"action": "parts", "cwd": "/home/dev/work", "session": "s1"}, self.home)
        labels = {p["label"] for p in out["parts"]}
        self.assertFalse(any("sk-ant" in l for l in labels), labels)

    def test_the_requested_session_not_the_newest(self):
        c = self.db()
        c.execute("insert into session_v2 values ('s2','/home/dev/work','old',0)")
        c.execute("insert into session_message values ('u2','s2','user',1,?,1)", (json.dumps({"text": "old"}),))
        old = {"tokens": {"input": 3, "cache": {"read": 30, "write": 0}, "output": 0}}
        c.execute("insert into session_message values ('a2','s2','assistant',2,?,2)", (json.dumps(old),))
        c.commit()
        out = oc.read({"action": "parts", "cwd": "/home/dev/work", "session": "s2"}, self.home)
        self.assertEqual(33, out["total"])
        missing = oc.read({"action": "parts", "cwd": "/home/dev/work", "session": "nope"}, self.home)
        self.assertIsNone(missing["total"])
        self.assertIn("no log for this session", missing["why"])
        empty = oc.read({"action": "parts", "cwd": "/home/dev/work"}, self.home)
        self.assertIsNone(empty["total"])
        self.assertIn("session is unknown", empty["why"])

    def test_the_newest_rows_are_kept_when_the_budget_is_small(self):
        old = oc.PARTS_MAX_BYTES
        c = self.db()
        last = 0
        for i, n in ((1, 10), (2, 20), (3, 30)):
            data = json.dumps({"tokens": {"input": n, "cache": {"read": 0, "write": 0}, "output": 0}})
            c.execute("insert into session_message values (?,?,?,?,?,?)", ("a%d" % i, "s1", "assistant", i, data, i))
            last = len(data)
        c.commit()
        oc.PARTS_MAX_BYTES = last + 1
        self.addCleanup(lambda: setattr(oc, "PARTS_MAX_BYTES", old))
        out = oc.read({"action": "parts", "cwd": "/home/dev/work", "session": "s1"}, self.home)
        self.assertEqual(30, out["total"])
        self.assertTrue(out["cut"])
        self.assertIn("oldest", out["why"])


if __name__ == "__main__":
    unittest.main()
