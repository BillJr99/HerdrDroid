"""app/src/main/assets/opencode_use.py on databases made up here. No real OpenCode log is ever opened.

The limit texts are made up too: how a provider words its spend limit is not known yet.
Run: python3 -I tools/opencode-use/test_opencode_use.py"""
import json
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import types
import unittest

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main")
PROGRAM = os.path.join(ROOT, "assets", "opencode_use.py")
KOTLIN = os.path.join(ROOT, "java", "com", "billmongan", "herdrdroid", "herdr", "OpenCodeUse.kt")
NOW = 1_800_000_000_000
HOUR = 3_600_000

with open(PROGRAM) as fh:
    SOURCE = fh.read()
use = types.ModuleType("opencode_use")
exec(compile(SOURCE, PROGRAM, "exec"), use.__dict__)

with open(KOTLIN) as fh:
    kotlin = fh.read()
# The app's own list, so the two sides are tested with the same patterns.
LIMIT = re.findall(r'"""(.*?)"""', kotlin.split("SPEND_LIMIT_PATTERNS = listOf(")[1].split("\n)")[0])
NOT = re.search(r'SPEND_LIMIT_NOT = """(.*?)"""', kotlin).group(1)


def tokens(i=0, o=0, r=0, read=0, write=0):
    return {"input": i, "output": o, "reasoning": r, "cache": {"read": read, "write": write}}


class OpenCodeUse(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = tmp.name

    def db(self, name="", new=True, old=False, sessions=True):
        base = [".local", name, "data"] if name else [".local", "share"]
        path = os.path.join(self.home, *base, "opencode", "opencode.db")
        os.makedirs(os.path.dirname(path))
        c = sqlite3.connect(path)
        self.addCleanup(c.close)
        if new:
            c.execute("create table session_message (id text, session_id text, type text, seq integer, data text, time_created integer)")
        if old:
            c.execute("create table message (id text, session_id text, time_created integer, time_updated integer, data text)")
        if sessions:
            c.execute("create table %s (id text, directory text, title text)" % ("session_v2" if new else "session"))
        c.commit()
        return c

    def reply(self, c, mid, ago, sid="s1", provider="acme", model="m-1", kind="assistant", **data):
        data = dict({"modelID": model, "providerID": provider, "cost": 0}, **data)
        c.execute("insert into session_message values (?,?,?,0,?,?)", (mid, sid, kind, json.dumps(data), NOW - ago))
        c.commit()

    def old_reply(self, c, mid, ago, sid="s1", role="assistant", **data):
        data = dict({"role": role, "modelID": "m-1", "providerID": "acme", "cost": 0}, **data)
        c.execute("insert into message values (?,?,?,0,?)", (mid, sid, NOW - ago, json.dumps(data)))
        c.commit()

    def request(self, **more):
        return dict({"now": NOW, "windows": [{"id": "24h", "from": NOW - 24 * HOUR}], "tiers": [],
                     "series": {"from": NOW - 7 * 24 * HOUR, "step": HOUR}, "panes": [], "limit": LIMIT, "not": NOT}, **more)

    def read(self, now=NOW, **more):
        return use.read(self.request(**more), self.home, now)

    def test_no_log(self):
        out = self.read()
        self.assertEqual((0, [], []), (out["stores"], out["unread"], out["windows"]["24h"]))

    def test_sums_by_model_over_the_exact_window(self):
        c = self.db()
        self.reply(c, "a", 1 * HOUR, tokens=tokens(100, 10, 5, 1000, 50))
        self.reply(c, "b", 24 * HOUR, tokens=tokens(1, 1))
        self.reply(c, "c", 24 * HOUR + 1, tokens=tokens(7, 7))
        self.reply(c, "d", 2 * HOUR, model="m-2", cost=0.5, tokens=tokens(3, 4))
        out = self.read()
        self.assertEqual(sorted([["", "acme", "m-1", 0, 2, 101, 11, 5, 1000, 50, 0, 2], ["", "acme", "m-2", 0, 1, 3, 4, 0, 0, 0, 0.5, 0]]),
                         sorted(out["windows"]["24h"]))
        self.assertEqual(4, sum(r[6] for r in out["series"]))

    def test_the_nested_model_names(self):
        c = self.db()
        c.execute("insert into session_message values ('a','s1','assistant',0,?,?)",
                  (json.dumps({"model": {"id": "m-9", "providerID": "acme"}, "tokens": tokens(1, 1)}), NOW))
        c.commit()
        self.assertEqual(["", "acme", "m-9"], self.read()["windows"]["24h"][0][:3])

    def test_the_older_layout_and_a_reply_in_both(self):
        c = self.db(old=True)
        self.reply(c, "a", HOUR, tokens=tokens(10, 1))
        self.old_reply(c, "a", HOUR, tokens=tokens(10, 1))
        self.old_reply(c, "b", HOUR, tokens=tokens(5, 1))
        self.old_reply(c, "u", HOUR, role="user", tokens=tokens(999, 9))
        self.assertEqual(15, self.read()["windows"]["24h"][0][5])

    def test_only_the_older_layout(self):
        c = self.db(new=False, old=True)
        self.old_reply(c, "b", HOUR, tokens=tokens(5, 1))
        c.execute("insert into session values ('s1', '/work/a', 'secret title')")
        c.commit()
        out = self.read(panes=[{"id": "p1", "dir": "/work/a", "sid": None}])
        self.assertEqual(5, out["windows"]["24h"][0][5])
        self.assertEqual({"p1": ["", "acme", "m-1"]}, out["panes"])

    def test_a_missing_or_unknown_table_says_so(self):
        c = self.db(new=False)
        self.assertEqual([["", "layout"]], self.read()["unread"])
        c.execute("create table session_message (id text, body text)")
        c.commit()
        self.assertEqual([["", "layout"]], self.read()["unread"])

    def test_no_session_table_still_counts(self):
        c = self.db(sessions=False)
        self.reply(c, "a", 0, tokens=tokens(5, 1))
        self.assertEqual(5, self.read()["windows"]["24h"][0][5])

    def test_a_file_that_is_no_database_and_a_row_that_is_no_json(self):
        c = self.db()
        c.execute("insert into session_message values ('x','s1','assistant',0,'not json',?)", (NOW,))
        self.reply(c, "a", 0, tokens=tokens(5, 1))
        path = os.path.join(self.home, ".local", "work", "data", "opencode")
        os.makedirs(path)
        with open(os.path.join(path, "opencode.db"), "w") as fh:
            fh.write("plain text, long enough to be no database header at all " * 40)
        out = self.read()
        self.assertEqual((2, [["work", "read"]]), (out["stores"], out["unread"]))
        self.assertEqual(5, out["windows"]["24h"][0][5])

    def test_two_logs_stay_apart_and_filters_apply(self):
        a, b = self.db(), self.db("work")
        a.execute("insert into session_v2 values ('s1', '/work/a', '')")
        a.execute("insert into session_v2 values ('s2', '/work/b', '')")
        self.reply(a, "a", 0, tokens=tokens(1, 1))
        self.reply(a, "b", 0, sid="s2", provider="other", model="m-3", tokens=tokens(20, 1))
        self.reply(b, "c", 0, tokens=tokens(300, 1))
        windows = [{"id": "all", "from": 0}, {"id": "store", "from": 0, "store": "work"}, {"id": "provider", "from": 0, "store": "", "provider": "other"},
                   {"id": "model", "from": 0, "model": "m-1"}, {"id": "dir", "from": 0, "dir": "/work/b"}, {"id": "none", "from": 0, "provider": "nobody"}]
        out = self.read(windows=windows)
        self.assertEqual({"all": 321, "store": 300, "provider": 20, "model": 301, "dir": 20, "none": 0},
                         {k: sum(r[5] for r in v) for k, v in out["windows"].items()})
        self.assertEqual(20, sum(r[7] for r in out["series"] if r[1] == "/work/b"))
        self.assertEqual(321, sum(r[7] for r in out["series"] if r[1] is None))

    def test_prompts_over_a_price_step(self):
        c = self.db()
        self.reply(c, "a", 0, tokens=tokens(100, 1, 0, 100, 0))
        self.reply(c, "b", 0, tokens=tokens(100, 1, 0, 100, 1))
        self.reply(c, "c", 0, tokens=tokens(900, 1))
        rows = self.read(tiers=[500, 200])["windows"]["24h"]
        self.assertEqual({0: 1, 200: 1, 500: 1}, {r[3]: r[4] for r in rows})

    def test_a_clock_that_differs(self):
        c = self.db()
        self.reply(c, "a", 0, tokens=tokens(5, 1))
        ahead = 10 * HOUR
        c.execute("update session_message set time_created = ?", (NOW + ahead - 23 * HOUR,))
        c.commit()
        self.assertEqual(5, self.read(now=NOW + ahead)["windows"]["24h"][0][5])

    def test_the_limit_error_and_a_later_reply(self):
        c = self.db()
        self.reply(c, "a", 3 * HOUR, tokens=tokens(5, 1))
        self.reply(c, "e", 2 * HOUR, tokens=tokens(), error={"name": "APIError", "data": {"message": "Your spend limit has been reached.", "statusCode": 429}})
        self.assertEqual([["", "acme", NOW - 3 * HOUR, NOW - 2 * HOUR]], self.read()["providers"])
        self.reply(c, "b", HOUR, tokens=tokens(5, 1))
        self.assertEqual([["", "acme", NOW - HOUR, NOW - 2 * HOUR]], self.read()["providers"])

    def test_what_follows_the_limit_does_not_hide_it(self):
        for n, text in enumerate(["Spend limit reached. It will reset in 3 hours", "Spend limit reached, try again after 5 PM",
                                  "You have hit your spend limit until tomorrow"]):
            with self.subTest(text):
                c = self.db("late%d" % n)
                self.reply(c, "e", HOUR, tokens=tokens(), error={"name": "APIError", "data": {"message": text}})
                self.assertEqual([NOW - HOUR], [p[3] for p in self.read()["providers"] if p[0] == "late%d" % n])

    def test_other_errors_are_no_limit(self):
        c = self.db()
        for n, text in enumerate(["Rate limit reached", "Overloaded", "Your context limit was exceeded",
                                  "Requests stop when the spend limit is reached", "The spend limit was not reached"]):
            self.reply(c, "e%d" % n, n, error={"data": {"message": text}})
        self.assertEqual([["", "acme", 0, 0]], self.read()["providers"])

    def test_no_text_leaves(self):
        c = self.db()
        c.execute("insert into session_v2 values ('s1', '/work/a', 'PRIVATE title')")
        c.execute("create table credential (secret text)")
        c.execute("insert into credential values ('PRIVATE key')")
        self.reply(c, "u", 0, kind="user", text="PRIVATE question: the spend limit has been reached")
        self.reply(c, "a", 0, tokens=tokens(5, 1), content=[{"type": "text", "text": "PRIVATE answer"}])
        self.reply(c, "e", 0, error={"message": "PRIVATE spend limit reached"})
        run = subprocess.run([sys.executable, "-I", "-", json.dumps(self.request(now=NOW))], input=SOURCE, text=True,
                             capture_output=True, env={"HOME": self.home}, timeout=60)
        self.assertEqual((0, ""), (run.returncode, run.stderr))
        self.assertEqual(1, json.loads(run.stdout)["v"])
        self.assertNotIn("PRIVATE", run.stdout + json.dumps(self.read(panes=[{"id": "p", "dir": "/work/a", "sid": "s1"}])))

    def test_it_reads_only_the_tables_it_names(self):
        c = self.db()
        c.execute("create table account (secret text)")
        self.reply(c, "a", 0, tokens=tokens(5, 1))
        seen = set()
        real = sqlite3.connect

        def watched(*a, **k):
            conn = real(*a, **k)

            def allow(action, table, column, *_):
                if action == sqlite3.SQLITE_READ:
                    seen.add(table)
                return sqlite3.SQLITE_OK if action in (sqlite3.SQLITE_READ, sqlite3.SQLITE_SELECT, sqlite3.SQLITE_PRAGMA, sqlite3.SQLITE_FUNCTION) else sqlite3.SQLITE_DENY
            conn.set_authorizer(allow)
            return conn
        use.sqlite3 = types.SimpleNamespace(connect=watched, Error=sqlite3.Error)
        self.addCleanup(setattr, use, "sqlite3", sqlite3)
        self.assertEqual([], self.read()["unread"])
        self.assertEqual({"session_message", "session_v2"}, {t for t in seen if not t.startswith(("pragma", "sqlite"))})


if __name__ == "__main__":
    unittest.main()
