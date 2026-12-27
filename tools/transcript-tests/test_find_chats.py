""""Search chats" (2.3.1): the search over the agents' current chat logs in app/src/main/assets/transcript.py.
Synthetic records only. Run: python3 -I tools/transcript-tests/test_find_chats.py"""
import base64
import json
import os
import subprocess
import sys
import tempfile
import types
import unittest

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


def pane(pid="w1:p1", agent="claude", cwd="/w/a"):
    return {"id": pid, "agent": agent, "cwd": cwd}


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


if __name__ == "__main__":
    unittest.main()
