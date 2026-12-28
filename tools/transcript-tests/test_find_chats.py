""""Search chats" (2.3.1): the search over the agents' current chat logs in app/src/main/assets/transcript.py.
Synthetic records only. Run: python3 -I tools/transcript-tests/test_find_chats.py"""
import base64
import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import time
import types
import unittest
from unittest import mock
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "transcript.py")


def load(home):
    with open(SCRIPT) as fh:
        src = fh.read().rstrip()
    assert src.endswith("main()")
    mod = types.ModuleType("transcript_under_test")
    mod.__file__ = SCRIPT
    old = os.environ.get("HOME")
    os.environ["HOME"] = home
    exec(compile(src[: -len("main()")], SCRIPT, "exec"), mod.__dict__)
    if old is not None:
        os.environ["HOME"] = old
    mod.HOME = home
    return mod


def said(role, text, at="2026-01-02T03:04:05Z"):
    if role == "user":
        return {"type": "user", "timestamp": at, "message": {"role": "user", "content": text}}
    return {"type": "assistant", "timestamp": at, "message": {"role": "assistant", "content": [{"type": "text", "text": text}]}}


def tool_output(text):
    return {"type": "user", "message": {"role": "user", "content": [{"type": "tool_result", "tool_use_id": "t", "content": text}]}}


def claude_log(home, cwd, records, name="s1"):
    d = os.path.join(home, ".claude", "projects", cwd.replace("/", "-"))
    os.makedirs(d, exist_ok=True)
    path = os.path.join(d, name + ".jsonl")
    with open(path, "w") as fh:
        for r in records:
            fh.write(json.dumps(r) + "\n")
    return path


def pane(pid="w1:p1", agent="claude", cwd="/w/a", sid=None):
    p = {"id": pid, "agent": agent, "cwd": cwd}
    if sid:
        p["sid"] = sid
    return p


class FindChats(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.home = self.tmp.name
        self.t = load(self.home)

    def tearDown(self):
        self.tmp.cleanup()

    def find(self, query, panes=None, **more):
        return self.t.find_chats(dict({"q": query, "panes": panes or [pane()]}, **more))

    def test_user_and_agent_text_newest_first_with_the_keys_the_chat_uses(self):
        claude_log(self.home, "/w/a", [said("user", "where is the Lighthouse?"), tool_output("lighthouse in a tool"),
                                       said("assistant", "The lighthouse is north.", "2026-01-03T00:00:00Z")])
        r = self.find("LIGHTHOUSE")
        self.assertTrue(r["ok"])
        self.assertEqual([(h["who"], h["match"]) for h in r["hits"]], [("agent", "lighthouse"), ("user", "Lighthouse")])
        keys = [i["k"] for i in self.t.claude("/w/a", {})["items"] if i["t"] in ("user", "text")]
        self.assertEqual([h["k"] for h in r["hits"]], keys[::-1])
        self.assertEqual(r["hits"][0]["pane"], "w1:p1")
        self.assertGreater(r["hits"][0]["ts"], r["hits"][1]["ts"])
        self.assertEqual(r["hits"][0]["before"], "The ")
        self.assertEqual(r["hits"][0]["after"], " is north.")
        self.assertEqual((r["more"], r["unread"]), ([], []))

    def test_queries_are_literal_text(self):
        hostile = ["it's \"here\"", "$(touch PWNED)", "a.*b", "-rf /", "two\nlines", "Ünïcode 漢字", "[x](y)?", "`id`; echo"]
        claude_log(self.home, "/w/a", [said("assistant", "before " + q + " after") for q in hostile])
        for q in hostile:
            hits = self.find(q.upper() if q.isascii() else q)["hits"]
            self.assertEqual([h["match"] for h in hits], [q.replace("\n", " ")], q)
        self.assertEqual(self.find("a..b")["hits"], [])

    def test_the_program_takes_the_query_as_data(self):
        cwd = "/w/a"
        claude_log(self.home, cwd, [said("user", "run $(touch PWNED) 'now' é")])
        ask = base64.b64encode(json.dumps({"q": "$(touch PWNED) 'now' é", "panes": [pane(cwd=cwd)]}).encode()).decode()
        r = subprocess.run([sys.executable, SCRIPT, "__find__", ask], capture_output=True, cwd=self.home,
                           env={"HOME": self.home, "PATH": os.environ["PATH"]}, timeout=60)
        out = json.loads(r.stdout.decode())
        self.assertEqual(len(out.get("hits", [])), 1, out)
        self.assertFalse(os.path.exists(os.path.join(self.home, "PWNED")))

    def test_secrets_are_masked_before_the_snippet_is_cut(self):
        secret = "sk-" + "A1b2C3d4E5f6G7h8I9j0" * 3
        claude_log(self.home, "/w/a", [said("user", "the harbour key " + secret + " end")])
        r = self.find("harbour")
        self.assertNotIn("A1b2C3", json.dumps(r))
        self.assertEqual(self.find("A1b2C3d4")["hits"], [])

    def test_older_parts_of_a_long_log_are_searched_and_the_bound_is_said(self):
        self.t.TAIL_BYTES = 2000
        filler = [said("assistant", "filler %d %s" % (i, "x" * 200)) for i in range(60)]
        claude_log(self.home, "/w/a", [said("user", "the oldest beacon")] + filler[:20])
        r = self.find("beacon")
        self.assertEqual(len(r["hits"]), 1, r)
        self.assertEqual(r["more"], [])
        claude_log(self.home, "/w/a", [said("user", "the oldest beacon")] + filler)
        r = self.find("beacon", pages=2)
        self.assertEqual((r["hits"], r["more"]), ([], ["w1:p1"]))

    def test_results_per_agent_and_in_all_are_bounded(self):
        claude_log(self.home, "/w/a", [said("user", "buoy %d" % i) for i in range(30)])
        r = self.find("buoy")
        self.assertEqual(len(r["hits"]), 10)
        self.assertEqual(r["hits"][0]["after"], " 29")
        self.assertEqual(r["more"], ["w1:p1"])
        many = [pane("w1:p%d" % i) for i in range(20)]
        r = self.find("buoy", many)
        self.assertEqual(len(r["hits"]), 100)
        self.assertTrue(r["capped"])

    def test_agents_that_could_not_be_searched_are_named(self):
        claude_log(self.home, "/w/a", [said("user", "anchor")])
        r = self.find("anchor", [pane(), pane("w1:p2", "mystery"), pane("w1:p3", cwd="/w/empty"), pane("w1:p4", cwd="")])
        self.assertEqual(sorted(u["pane"] for u in r["unread"]), ["w1:p2", "w1:p3", "w1:p4"])
        self.assertTrue(all(u["why"] for u in r["unread"]))
        r = self.find("anchor", [pane()], seconds=0)
        self.assertEqual((r["hits"], [u["pane"] for u in r["unread"]]), ([], ["w1:p1"]))

    def test_nothing_is_written_and_short_queries_are_refused(self):
        claude_log(self.home, "/w/a", [said("user", "anchor")])
        before = sorted(os.walk(self.home))
        self.find("anchor")
        self.assertEqual(sorted(os.walk(self.home)), before)
        self.assertFalse(self.find("an")["ok"])


def jsonl(path, records):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as fh:
        for r in records:
            fh.write(json.dumps(r) + "\n")


def fake_store(t, agent, cwd, phrase, sid="past-1", when=1_700_000_000):
    """One ended session in [agent]'s own store, holding [phrase]. Returns its ref."""
    home, title = t.HOME, "Old " + sid
    if agent == "claude":
        return claude_log(home, cwd, [said("user", phrase)], sid)
    if agent in ("pi", "omp"):
        root = (".pi", "agent") if agent == "pi" else (".omp", "agent")
        path = os.path.join(home, *root, "sessions", "--" + cwd.strip("/").replace("/", "-") + "--", sid + ".jsonl")
        jsonl(path, [{"type": "message", "message": {"role": "user", "content": phrase}}])
        os.utime(path, (when, when))
        return path
    if agent == "grok":
        path = os.path.join(home, ".grok", "sessions", urllib.parse.quote(cwd, safe=""), sid, "chat_history.jsonl")
        jsonl(path, [{"type": "user", "content": phrase}])
        os.utime(path, (when, when))
        return path
    if agent == "codex":
        path = os.path.join(home, ".codex", "sessions", "2026", "01", "01", "rollout-" + sid + ".jsonl")
        jsonl(path, [{"type": "session_meta", "payload": {"cwd": cwd}},
                     {"type": "response_item", "payload": {"type": "message", "role": "user",
                      "content": [{"type": "input_text", "text": phrase}]}}])
        os.utime(path, (when, when))
        return path
    if agent == "copilot":
        path = os.path.join(home, ".copilot", "session-state", sid, "events.jsonl")
        jsonl(path, [{"data": {"context": {"cwd": cwd}}},
                     {"type": "user.message", "data": {"content": phrase}}])
        os.utime(path, (when, when))
        return path
    if agent == "opencode":
        db = os.path.join(home, ".local", "share", "opencode", "opencode.db")
        os.makedirs(os.path.dirname(db), exist_ok=True)
        c = sqlite3.connect(db)
        c.executescript(
            "create table if not exists session_v2 (id text, title text, directory text, parent_id text, "
            "time_archived integer, time_updated integer);"
            "create table if not exists session_message (id text, session_id text, type text, seq integer, "
            "data text, time_created integer);")
        c.execute("insert into session_v2 values (?, ?, ?, null, null, ?)", (sid, title, cwd, when * 1000))
        c.execute("insert into session_message values (?, ?, 'user', 1, ?, ?)",
                  (sid + "-m1", sid, json.dumps({"text": phrase}), when * 1000))
        c.commit()
        c.close()
        return sid
    if agent == "hermes":
        db = os.path.join(home, ".hermes", "state.db")
        os.makedirs(os.path.dirname(db), exist_ok=True)
        c = sqlite3.connect(db)
        c.executescript(
            "create table if not exists sessions (id text, title text, source text, cwd text, "
            "last_activity_at integer, started_at integer, message_count integer, hidden integer, archived integer);"
            "create table if not exists messages (id integer, session_id text, role text, content text, "
            "tool_calls text, tool_call_id text, reasoning text, display_kind text, timestamp real, active integer);")
        c.execute("insert into sessions values (?, ?, 'cli', ?, ?, ?, 1, 0, 0)", (sid, title, cwd, when, when))
        c.execute("insert into messages values (1, ?, 'user', ?, null, null, null, null, ?, 1)", (sid, phrase, when))
        c.commit()
        c.close()
        return sid
    if agent == "vibe":
        d = os.path.join(home, ".vibe", "logs", "session", "unified", sid)
        os.makedirs(os.path.join(d, "generations", "1"), exist_ok=True)
        os.makedirs(os.path.join(d, "chunks"), exist_ok=True)
        with open(os.path.join(d, "meta.json"), "w") as fh:
            json.dump({"environment": {"working_directory": cwd}}, fh)
        with open(os.path.join(d, "CURRENT"), "w") as fh:
            json.dump({"generation": "1"}, fh)
        with open(os.path.join(d, "generations", "1", "manifest.json"), "w") as fh:
            json.dump({"projection_state": {"chunks": ["c1"]}}, fh)
        with open(os.path.join(d, "chunks", "c1.json"), "w") as fh:
            json.dump([{"id": "e1", "type": "message", "role": "user", "content": phrase}], fh)
        os.utime(os.path.join(d, "meta.json"), (when, when))
        return os.path.join(d, "meta.json")
    if agent == "kiro":
        d = os.path.join(home, ".kiro", "sessions", "cli")
        os.makedirs(d, exist_ok=True)
        with open(os.path.join(d, sid + ".json"), "w") as fh:
            json.dump({"cwd": cwd, "title": title}, fh)
        path = os.path.join(d, sid + ".jsonl")
        jsonl(path, [{"version": "v1", "kind": "Prompt", "data": {"message_id": "m1",
                      "content": [{"kind": "text", "data": phrase}], "meta": {"timestamp": when}}}])
        os.utime(path, (when, when))
        return path
    if agent == "muse":
        d = os.path.join(home, ".local", "share", "muse", "sessions", "2027", "01", "15", sid)
        path = os.path.join(d, "session.jsonl")
        jsonl(path, [{"payload_type": "runtime.session", "recorded_at": when * 1_000_000,
                      "payload": {"kind": "run", "event": {"kind": "started", "prompt": phrase}}}])
        db = os.path.join(home, ".local", "share", "muse", "session-index.db")
        os.makedirs(os.path.dirname(db), exist_ok=True)
        c = sqlite3.connect(db)
        c.execute("create table if not exists sessions (session_id text primary key, session_log_path text, "
                  "workspace_root text, title text, updated_at_us integer, msp_kind text)")
        c.execute("insert into sessions values (?, ?, ?, ?, ?, 'root')", (sid, path, cwd, title, when * 1_000_000))
        c.commit()
        c.close()
        return path
    if agent == "junie":
        d = os.path.join(home, ".junie", "sessions", sid)
        path = os.path.join(d, "transcript.md")
        os.makedirs(d, exist_ok=True)
        with open(path, "w") as fh:
            fh.write("## User\n" + phrase + "\n")
        os.utime(path, (when, when))
        idx = os.path.join(home, ".junie", "sessions", "index.jsonl")
        with open(idx, "a") as fh:
            fh.write(json.dumps({"sessionId": sid, "projectDir": cwd, "updatedAt": when * 1000}) + "\n")
        return path
    if agent == "freehand":
        d = os.path.join(home, ".freehand", "sessions", sid)
        os.makedirs(os.path.join(d, "log"), exist_ok=True)
        path = os.path.join(d, "log", "journal.jsonl")
        jsonl(path, [{"kind": "user", "text": phrase}])
        with open(os.path.join(d, "session.json"), "w") as fh:
            json.dump({"cwd": cwd, "title": title}, fh)
        os.utime(os.path.join(d, "session.json"), (when, when))
        return path
    raise AssertionError(agent)


class FindPastChats(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.home = self.tmp.name
        self.t = load(self.home)

    def tearDown(self):
        self.tmp.cleanup()

    def past(self, query, panes=None, **more):
        return self.t.find_chats(dict({"q": query, "past": True, "panes": panes or [pane()]}, **more))

    def test_every_agents_store_is_searched(self):
        for agent in ("claude", "pi", "omp", "grok", "codex", "copilot", "opencode", "vibe",
                      "hermes", "kiro", "muse", "junie", "freehand"):
            with self.subTest(agent=agent):
                with tempfile.TemporaryDirectory() as home, mock.patch.dict(
                        os.environ, {"JUNIE_HOME": os.path.join(home, ".junie")}):
                    t = load(home)
                    ref = fake_store(t, agent, "/w/a", "the lighthouse beacon", "past-1", when=1_000)
                    fake_store(t, agent, "/w/a", "nothing here", "live", when=2_000)
                    r = t.find_chats({"q": "LIGHTHOUSE", "past": True, "panes": [pane(agent=agent)]})
                    self.assertTrue(r["ok"], r)
                    self.assertEqual(1, len(r["hits"]), r)
                    h = r["hits"][0]
                    self.assertEqual("lighthouse", h["match"])
                    self.assertIn("the lighthouse beacon", h["before"] + h["match"] + h["after"])
                    self.assertEqual(ref, h["ref"])
                    self.assertEqual(agent, h["agent"])
                    self.assertEqual("/w/a", h["cwd"])
                    self.assertEqual("w1:p1", h["pane"])
                    self.assertTrue(h["title"])
                    self.assertEqual(0, r["past"]["stopped"])

    def test_live_sessions_of_every_pane_are_left_out_and_sessions_listed_once(self):
        old = fake_store(self.t, "claude", "/w/a", "old beacon", "old", when=1_000)
        live1 = fake_store(self.t, "claude", "/w/a", "live one beacon", "live1", when=2_000)
        live2 = fake_store(self.t, "claude", "/w/a", "live two beacon", "live2", when=3_000)
        # Both panes' terminal session ids name their live logs, so no pane's own log is listed as past.
        panes = [pane("w1:p1", cwd="/w/a", sid="live1"), pane("w1:p2", cwd="/w/a", sid="live2")]
        r = self.past("beacon", panes)
        self.assertEqual([old], [h["ref"] for h in r["hits"]], r)
        self.assertEqual([1, 1, 0], [r["past"]["total"], r["past"]["searched"], r["past"]["stopped"]])

    def test_only_the_requested_panes_agent_and_folder_are_searched(self):
        mine = fake_store(self.t, "claude", "/w/a", "private beacon", "mine", when=2_000)
        fake_store(self.t, "claude", "/w/a", "nothing here", "live", when=5_000)
        fake_store(self.t, "claude", "/w/b", "other folder beacon", "other-folder", when=3_000)
        fake_store(self.t, "pi", "/w/a", "other agent beacon", "other-agent", when=3_000)
        r = self.past("beacon", [pane("w1:p1", agent="claude", cwd="/w/a")])
        self.assertEqual([mine], [h["ref"] for h in r["hits"]], r)
        fake_store(self.t, "opencode", "/w/b", "other db beacon", "other-db", when=4_000)
        r = self.past("beacon", [pane("w1:p1", agent="claude", cwd="/w/a")])
        self.assertEqual([mine], [h["ref"] for h in r["hits"]], r)

    def test_opencode_uses_only_the_panes_own_folder(self):
        mine = fake_store(self.t, "opencode", "/w/a", "own folder beacon", "mine", when=2_000)
        fake_store(self.t, "opencode", "/w/a", "nothing here", "live", when=5_000)
        fake_store(self.t, "opencode", "/w/b", "elsewhere beacon", "elsewhere", when=3_000)
        r = self.past("beacon", [pane("w1:p1", agent="opencode", cwd="/w/a")])
        self.assertEqual([mine], [h["ref"] for h in r["hits"]], r)

    def test_fake_clock_budget_stops_between_parts_and_says_so(self):
        for i in range(6):
            fake_store(self.t, "claude", "/w/a", "beacon %d" % i, "s%d" % i, when=6_000 - i)
        fake_store(self.t, "claude", "/w/a", "nothing here", "live", when=9_000)
        clock = [100.0]
        original = self.t.find_page

        def ticked(st):
            # Every find_page reads once, then the loop checks the clock: advance 0.7 s per read.
            clock[0] += 0.7
            return original(st)

        with mock.patch.object(self.t.time, "time", lambda: clock[0]), \
                mock.patch.object(self.t, "find_page", ticked):
            r = self.past("beacon", seconds=2)
        self.assertEqual("time", r["past"]["cut"], r)
        self.assertGreater(r["past"]["stopped"], 0)
        self.assertLess(r["past"]["stopped"], r["past"]["total"])
        self.assertEqual(r["past"]["stopped"], r["past"]["searched"])
        self.assertEqual(r["past"]["stopped"], len({h["ref"] for h in r["hits"]}))

    def test_byte_hit_and_per_session_and_part_bounds(self):
        for i in range(4):
            fake_store(self.t, "claude", "/w/a", "beacon %d" % i, "s%d" % i, when=4_000 - i)
        live = fake_store(self.t, "claude", "/w/a", "nothing here", "live", when=9_000)
        r = self.past("beacon", most=2)
        self.assertEqual("hits", r["past"]["cut"])
        self.assertEqual(2, len(r["hits"]))
        self.assertEqual(2, r["past"]["stopped"])
        # 200 MB bound, hit by one read of a tiny log.
        r = self.past("beacon", bytes=1)
        self.assertEqual("bytes", r["past"]["cut"])
        self.assertEqual(1, r["past"]["stopped"])
        # At most FIND_PER_PANE (10) hits from one session and FIND_PAGES (8) parts.
        many = fake_store(self.t, "claude", "/w/a", "beacon 0", "many", when=9_000)
        with open(many, "w") as fh:
            for i in range(30):
                fh.write(json.dumps({"type": "user", "message": {"role": "user", "content": "beacon %d" % i}}) + "\n")
        os.utime(many, (8_000, 8_000))
        os.utime(live, (9_000, 9_000))
        self.t.TAIL_BYTES = 400
        r = self.past("beacon", bytes=10_000_000, pages=8, seconds=60)
        self.assertEqual(10, len([h for h in r["hits"] if h["ref"].endswith("many.jsonl")]))
        self.assertEqual(self.t.FIND_PAGES, 8)

    def test_broken_lines_and_vanished_sessions_are_skipped(self):
        good = fake_store(self.t, "claude", "/w/a", "good beacon", "good", when=2_000)
        fake_store(self.t, "claude", "/w/a", "nothing here", "live", when=5_000)
        broken = fake_store(self.t, "claude", "/w/a", "broken beacon", "broken", when=3_000)
        with open(broken, "a") as fh:
            fh.write("{not json\n")
        gone = fake_store(self.t, "claude", "/w/a", "gone beacon", "gone", when=4_000)
        os.unlink(gone)
        r = self.past("beacon")
        self.assertEqual([good], [h["ref"] for h in r["hits"]], r)
        self.assertTrue(r["ok"])

    def test_agy_says_earlier_sessions_cannot_be_listed_and_today_is_unchanged(self):
        r = self.past("beacon", [pane(agent="agy")])
        self.assertTrue(r["past"]["agy"])
        self.assertEqual([], r["hits"])
        fake_store(self.t, "claude", "/w/a", "today beacon", "today")
        today = self.t.find_chats({"q": "beacon", "panes": [pane()]})
        self.assertEqual(1, len(today["hits"]))
        self.assertNotIn("past", today)
        self.assertNotIn("ref", today["hits"][0])

    def test_folder_symlinks_are_skipped(self):
        good = fake_store(self.t, "claude", "/w/a", "good beacon", "good", when=2_000)
        fake_store(self.t, "claude", "/w/a", "nothing here", "live", when=5_000)
        outside = tempfile.mkdtemp()
        try:
            with open(os.path.join(outside, "s1.jsonl"), "w") as fh:
                fh.write(json.dumps(said("user", "symlink beacon")) + "\n")
            d = os.path.join(self.home, ".claude", "projects", "-w-a")
            os.symlink(outside, os.path.join(d, "link-dir"))
            os.symlink(os.path.join(outside, "s1.jsonl"), os.path.join(d, "link-file.jsonl"))
            r = self.past("beacon")
            self.assertEqual([good], [h["ref"] for h in r["hits"]], r)
        finally:
            import shutil
            shutil.rmtree(outside)

    def test_a_linked_agent_folder_is_still_listed_and_searched(self):
        fake_store(self.t, "claude", "/w/a", "good beacon", "good", when=2_000)
        fake_store(self.t, "claude", "/w/a", "nothing here", "live", when=5_000)
        os.rename(os.path.join(self.home, ".claude"), os.path.join(self.home, "dotfiles-claude"))
        os.symlink(os.path.join(self.home, "dotfiles-claude"), os.path.join(self.home, ".claude"))
        self.assertEqual(2, len(self.t.list_sessions("claude", "/w/a")))
        self.assertEqual(1, len(self.past("beacon")["hits"]))

    def test_secrets_are_masked_in_past_hits_and_nothing_is_written(self):
        secret = "sk-" + "A1b2C3d4E5f6G7h8I9j0" * 3
        fake_store(self.t, "claude", "/w/a", "the harbour key " + secret + " end", "secret", when=1_000)
        fake_store(self.t, "claude", "/w/a", "nothing here", "live", when=2_000)
        before = sorted(os.walk(self.home))
        r = self.past("harbour")
        self.assertNotIn("A1b2C3", json.dumps(r))
        self.assertEqual([], self.past("A1b2C3d4")["hits"])
        self.assertEqual(before, sorted(os.walk(self.home)))


if __name__ == "__main__":
    unittest.main()
