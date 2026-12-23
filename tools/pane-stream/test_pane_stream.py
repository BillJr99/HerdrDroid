#!/usr/bin/env python3
"""Tests for app/src/main/assets/pane_stream.py, the one command that reads every pane (2.2.20)."""
import ast
import importlib.util
import json
import os
import re
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
spec = importlib.util.spec_from_file_location("pane_stream", os.path.join(ROOT, "app/src/main/assets/pane_stream.py"))
ps = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ps)


class Fake:
    """herdr's socket and a clock that only moves when the program sleeps."""

    def __init__(self, panes):
        self.panes, self.now, self.reads, self.sent = panes, 0.0, [], []
        self.at = {}
        ps.call = self.call

    def call(self, method, params):
        if method == "pane.list":
            return {"panes": [{"pane_id": i, "terminal_id": p.get("t", i), "agent_status": p["s"],
                               "agent": p.get("g", "codex"), "agent_session": {"kind": "id", "agent": p.get("g", "codex"), "value": p.get("a", "")},
                               "scroll": {"offset_from_bottom": p.get("o", 0)}}
                              for i, p in self.panes.items()]}
        assert params["format"] == "ansi", "a plain read moves the program at the computer"
        self.reads.append((params["pane_id"], params["source"], params["lines"]))
        p = self.panes[params["pane_id"]]
        return {"read": {"text": "\n".join(p.get("v", p["r"]) if params["source"] == "visible" else p["r"])}}

    def sleep(self, s):
        self.now += s
        for t in sorted(k for k in self.at if k <= self.now):
            self.at.pop(t)()

    def run(self, seconds, known=None, slow=1.0):
        ps.stream(seconds, slow, known or {}, self.sent.append, clock=lambda: self.now, pause=lambda here, s: self.sleep(s))
        return [m for m in self.sent if "p" in m]

    def phone(self):
        """The rows the phone ends up with."""
        held = {}
        for m in self.sent:
            if "r" in m:
                held[m["p"]] = held.get(m["p"], [])[m["f"]:m["f"] + m["k"]] + m["r"]
        return held


class PaneStreamTest(unittest.TestCase):
    def test_panes_that_wait_come_first_and_ready_follows_the_first_round(self):
        f = Fake({"i": {"s": "idle", "r": ["a"]}, "w": {"s": "working", "r": ["b"]}, "q": {"s": "blocked", "r": ["c"]}})
        f.run(0.4)
        self.assertEqual(["q", "w", "i"], [m["p"] for m in f.sent[:3]])
        self.assertEqual({"ready": 3}, f.sent[3])

    def test_an_unchanged_pane_is_sent_once(self):
        f = Fake({"i": {"s": "idle", "r": ["a", "b"]}})
        self.assertEqual(1, len(f.run(60)))

    def test_only_new_rows_travel_and_the_phone_rebuilds_the_screen(self):
        rows = ["row %d x" % i for i in range(200)]
        f = Fake({"w": {"s": "working", "r": rows, "a": "s1"}})
        later = rows[5:] + ["new %s" % c for c in "abcde"]
        f.at[3.0] = lambda: f.panes["w"].update(r=later)
        sent = f.run(10)
        self.assertEqual(2, len(sent))
        self.assertEqual((5, 195, 5), (sent[1]["f"], sent[1]["k"], len(sent[1]["r"])))
        self.assertEqual(later, f.phone()["w"])

    def test_a_spinner_or_a_clock_is_not_a_change_for_fifteen_seconds(self):
        f = Fake({"w": {"s": "working", "r": ["out", "\u280b Working 1s"]}})
        for t in range(1, 14):
            f.at[float(t)] = lambda t=t: f.panes["w"].update(r=["out", "\u2819 Working %ds" % t])
        self.assertEqual(1, len(f.run(14)))
        f.run(6)
        self.assertEqual(["out", "\u2819 Working 13s"], f.phone()["w"])

    def test_a_clock_counts_when_the_agent_stops(self):
        f = Fake({"w": {"s": "working", "r": ["5 files"]}})
        f.at[3.0] = lambda: f.panes["w"].update(r=["6 files"], s="done")
        self.assertEqual(["5 files", "6 files"], [m["r"][0] for m in f.run(5)])

    def test_an_agent_that_starts_to_wait_is_read_deep_once_and_at_once(self):
        f = Fake({"q": {"s": "idle", "r": ["a"]}})
        f.at[1.0] = lambda: f.panes["q"].update(s="blocked", r=["q %s" % i for i in range(700)], v=["q 699"])
        f.run(8)
        self.assertEqual(1, f.reads.count(("q", "recent", 1000)))
        self.assertEqual("blocked", f.sent[2]["s"])

    def test_a_modal_missing_from_recent_output_comes_as_the_viewport(self):
        f = Fake({"q": {"s": "blocked", "r": ["chat"], "v": ["Allow?", "1. Yes"]}})
        self.assertEqual(["Allow?", "1. Yes"], f.run(0.4)[0]["v"])

    def test_the_visible_rows_are_counted_and_a_pane_scrolled_back_has_none(self):
        f = Fake({"i": {"s": "idle", "r": ["a", "b", "c"], "v": ["b", "c"]}, "o": {"s": "idle", "r": ["a"], "o": 9}})
        i, o = f.run(0.4)
        self.assertEqual((2, False), (i["h"], "v" in i))
        self.assertFalse("h" in o or "v" in o)

    def test_rows_the_phone_holds_are_not_sent_again_unless_the_session_changed(self):
        f = Fake({"i": {"s": "idle", "r": ["a"], "a": "s1"}})
        known = {"i": f.run(0.4)[0]["d"]}
        f = Fake({"i": {"s": "idle", "r": ["a"], "a": "s1"}})
        self.assertTrue(f.run(0.4, known)[0]["same"])
        f = Fake({"i": {"s": "idle", "r": ["a"], "a": "s2"}})
        self.assertEqual(["a"], f.run(0.4, known)[0]["r"])

    def test_a_new_session_never_builds_on_the_old_rows(self):
        f = Fake({"i": {"s": "idle", "r": ["a", "b"], "a": "s1"}})
        f.at[1.0] = lambda: f.panes["i"].update(a="s2")
        m = f.run(8)[1]
        self.assertEqual((0, 0, ["a", "b"]), (m["f"], m["k"], m["r"]))

    def test_closed_panes_are_named_and_idle_panes_are_looked_at_rarely(self):
        f = Fake({"i": {"s": "idle", "r": ["a"]}, "x": {"s": "idle", "r": ["b"]}})
        f.at[1.0] = lambda: f.panes.pop("x")
        f.run(60)
        self.assertIn({"gone": ["x"]}, f.sent)
        self.assertLessEqual(len(f.reads), 28)  # two reads a look
        self.assertGreaterEqual(len([m for m in f.sent if list(m) == ["n"]]), 9)

    def test_battery_or_data_saver_looks_three_times_less_often(self):
        f = Fake({"w": {"s": "working", "r": ["a"]}})
        f.run(60, slow=3.0)
        self.assertLessEqual(len(f.reads), 22)

    def test_kept_connected_behind_it_uses_little_data(self):
        # SIMULATION: an hour of ten agents, four of them writing a row every five seconds, one that asks now and then.
        def hour(slow):
            f = Fake({"p%d" % i: {"s": "working" if i < 4 else "idle", "a": "session-%d" % i,
                                  "r": ["pane %d row %d %s" % (i, n, "word " * 14) for n in range(200)]} for i in range(10)})
            for t in range(5, 3600, 5):
                def more(t=t):
                    for i in range(4):
                        f.panes["p%d" % i]["r"] = f.panes["p%d" % i]["r"][1:] + ["pane %d at %d %s" % (i, t, "word " * 14)]
                f.at[float(t)] = more
            for t in range(601, 3600, 600):
                f.at[float(t)] = lambda: f.panes["p9"].update(s="blocked", r=["q", "Allow?", "1. Yes"])
                f.at[float(t + 60)] = lambda: f.panes["p9"].update(s="idle", r=["q", "done"])
            f.run(3600, slow=slow)
            first = f.sent.index(next(m for m in f.sent if "ready" in m))

            def size(messages):
                return sum(len(json.dumps(m, separators=(",", ":"))) + 1 for m in messages)
            return size(f.sent[:first + 1]), size(f.sent[first + 1:]), len(f.reads)
        opening, behind, reads = hour(30.0)
        front = hour(1.0)[1]
        print("\nkept connected behind: %d KB at the start, then %d KB an hour, %d reads on the computer; in front %d KB an hour"
              % (opening // 1024, behind // 1024, reads, front // 1024))
        self.assertLess(behind, 1024 * 1024)
        self.assertLess(behind, front)

    def test_behind_nothing_new_is_a_few_lines_an_hour(self):
        f = Fake({"i": {"s": "idle", "r": ["a"]}, "w": {"s": "working", "r": ["b"]}})
        f.run(3600, slow=30.0)
        self.assertLessEqual(len(f.sent), 30)

    def test_it_only_prints_the_rows_and_never_writes_them_anywhere(self):
        with open(spec.origin, encoding="utf-8") as f:
            tree = ast.parse(f.read())
        imports = {a.name for n in ast.walk(tree) if isinstance(n, ast.Import) for a in n.names}
        self.assertEqual({"hashlib", "json", "os", "re", "select", "signal", "socket", "sys", "threading", "time"}, imports)
        self.assertFalse([n for n in ast.walk(tree) if isinstance(n, ast.ImportFrom)])
        calls = [ast.unparse(n) for n in ast.walk(tree) if isinstance(n, ast.Call)]
        opens = [c for c in calls if re.match(r"(os\.)?(open|fdopen|system|popen|exec\w*|spawn\w*)\(", c)]
        self.assertEqual(["os.open(os.devnull, os.O_WRONLY)"], opens)
        self.assertEqual({"pane.list", "pane.read"}, {c.split("'")[1] for c in calls if c.startswith("call(")})

    def test_each_screen_says_when_its_read_began(self):
        f = Fake({"i": {"s": "idle", "r": ["a"]}})
        f.at[7.0] = lambda: f.panes["i"].update(r=["b"])
        self.assertEqual([0, 10000], [m["n"] for m in f.run(12)])

    def test_new_output_that_differs_only_in_its_numbers_is_not_a_clock(self):
        f = Fake({"w": {"s": "working", "r": ["test %d passed" % i for i in range(20)]}})
        f.at[3.0] = lambda: f.panes["w"].update(r=["test %d passed" % i for i in range(5, 25)])
        self.assertEqual(2, len(f.run(6)))

    def test_another_agent_in_the_same_terminal_is_sent_whole(self):
        f = Fake({"i": {"s": "idle", "r": ["a", "b"]}})
        f.at[1.0] = lambda: f.panes["i"].update(g="grok")
        m = f.run(8)[1]
        self.assertEqual(("grok", 0, ["a", "b"]), (m["g"], m["k"], m["r"]))

    def serve(self, folder, quiet=False):
        """A herdr socket with one pane whose long rows change on every look, or never."""
        path = os.path.join(folder, "herdr.sock")
        s = socket.socket(socket.AF_UNIX)
        s.bind(path)
        s.listen(50)
        n = [0]

        def answer():
            while True:
                try:
                    c, _ = s.accept()
                except OSError:
                    return
                with c, c.makefile() as stream:
                    # A quiet reader can exit between connecting and sending its first request.
                    line = stream.readline()
                    if not line:
                        continue
                    m = json.loads(line)["method"]
                    n[0] += not quiet
                    try:
                        c.sendall((json.dumps({"result": {"panes": [{"pane_id": "p", "agent_status": "blocked"}]} if m == "pane.list" else
                                               {"read": {"text": "\n".join("\u00e9%d %d %s" % (n[0], i, "x" * 900) for i in range(200))}}}) + "\n").encode())
                    except OSError:
                        pass  # that reader ended before its answer
        threading.Thread(target=answer, daemon=True).start()
        self.addCleanup(s.close)
        return path

    def turns(self, folder, events):
        """SIMULATION of a herdr that tells of a turned status, or an older one that can't. Returns its socket and the switch."""
        path = os.path.join(folder, "herdr.sock")
        s = socket.socket(socket.AF_UNIX)
        s.bind(path)
        s.listen(50)
        state, told = {"status": "working"}, []

        def answer(c):
            with c, c.makefile() as stream:
                line = stream.readline()
                if not line:
                    return
                m = json.loads(line)
                if m["method"] != "events.subscribe":
                    r = {"result": {"panes": [{"pane_id": "p", "agent": "codex", "agent_status": state["status"]}]}
                         if m["method"] == "pane.list" else {"read": {"text": "Allow?"}}}
                elif events:
                    told.append(c.dup())
                    r = {"result": {"type": "subscription_started"}}
                else:
                    r = {"error": {"code": "unknown_method"}}
                c.sendall((json.dumps(r) + "\n").encode())

        def serve():
            while True:
                try:
                    c, _ = s.accept()
                except OSError:
                    return
                threading.Thread(target=answer, args=(c,), daemon=True).start()
        threading.Thread(target=serve, daemon=True).start()
        self.addCleanup(s.close)
        self.addCleanup(lambda: [c.close() for c in told])

        def ask():
            state["status"] = "blocked"
            for c in told:
                c.sendall(b'{"event":"pane.agent_status_changed","data":{"pane_id":"p","agent_status":"blocked"}}\n')
        return path, ask

    def line(self, p):
        got = p.stdout.readline()
        self.assertTrue(got, "it ended")
        return got

    def until_blocked(self, events, pace):
        with tempfile.TemporaryDirectory() as d:
            path, ask = self.turns(d, events)
            p = self.start(path, 60, "t%d-%s" % (os.getpid(), events), pace)
            while b"ready" not in self.line(p):
                pass
            time.sleep(0.3)
            asked = time.monotonic()
            ask()
            while b'"s":"blocked"' not in self.line(p):
                pass
            return time.monotonic() - asked

    def test_a_turned_status_is_read_at_once_whatever_the_pace(self):
        self.assertLess(self.until_blocked(True, 30), 2)

    def test_an_older_herdr_without_events_is_read_at_the_next_tick(self):
        self.assertLess(self.until_blocked(False, 1), 2)

    def test_an_event_stream_that_ended_is_asked_for_again_but_not_in_a_tight_loop(self):
        class Ended(ps.Turns):
            asked = 0

            def subscribe(self, panes):  # SIMULATION: herdr closes the stream at once, every time
                self.close()
                self.panes, Ended.asked = panes, Ended.asked + 1
                self.events, far = socket.socketpair()
                far.close()
        t = Ended()
        began = time.monotonic()
        for _ in range(8):
            t.rest({"p"}, 0.1)
        t.close()
        self.assertGreaterEqual(Ended.asked, 4)
        self.assertGreater(time.monotonic() - began, 0.35)

    def start(self, path, seconds, phone, slow=1, **env):
        p = subprocess.Popen([sys.executable, "-I", spec.origin, "__panes__", str(seconds), str(slow), "{}", phone],
                             stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, env={**os.environ, "HERDR_SOCKET_PATH": path, **env})
        self.addCleanup(p.stdout.close)
        self.addCleanup(p.wait)
        self.addCleanup(p.kill)
        return p

    def test_it_ends_in_time_even_when_nobody_takes_its_output(self):
        with tempfile.TemporaryDirectory() as d:
            p = self.start(self.serve(d), 1, "a%d" % os.getpid())
            self.assertNotEqual(0, p.wait(timeout=20))  # ended by the alarm, with the pipe still full

    def test_a_new_reader_of_the_same_phone_ends_the_old_one_and_no_other(self):
        with tempfile.TemporaryDirectory() as d:
            path, me = self.serve(d), "b%d" % os.getpid()
            old, other = self.start(path, 60, me), self.start(path, 60, me + "x")
            self.assertTrue(old.stdout.readline() and other.stdout.readline())
            self.assertTrue(self.start(path, 60, me).stdout.readline())
            self.assertEqual(0, old.wait(timeout=10))
            self.assertIsNone(other.poll())

    def test_a_reader_can_disconnect_before_its_first_request(self):
        with tempfile.TemporaryDirectory() as d:
            path = self.serve(d, quiet=True)
            with socket.socket(socket.AF_UNIX) as early:
                early.connect(path)
            with socket.socket(socket.AF_UNIX) as reader:
                reader.settimeout(2)
                reader.connect(path)
                reader.sendall(b'{"method":"pane.list"}\n')
                with reader.makefile() as stream:
                    self.assertEqual("p", json.loads(stream.readline())["result"]["panes"][0]["pane_id"])

    def test_nothing_is_left_after_20_quick_rounds_with_quiet_panes(self):
        # sshd frees a session's place only when its program exits, and a quiet pane gives nothing to write.
        with tempfile.TemporaryDirectory() as d:
            path, rounds = self.serve(d, quiet=True), []
            for i in range(20):
                p = self.start(path, 60, "q%d-%d" % (os.getpid(), i))
                if i % 2:
                    self.assertTrue(p.stdout.readline())
                p.stdout.close()
                rounds.append(p)
            end = time.monotonic() + 2
            while time.monotonic() < end and any(p.poll() is None for p in rounds):
                time.sleep(0.05)
            self.assertEqual(0, sum(p.poll() is None for p in rounds))

    def test_a_plain_locale_still_gets_every_letter(self):
        with tempfile.TemporaryDirectory() as d:
            p = self.start(self.serve(d), 60, "c%d" % os.getpid(), PYTHONIOENCODING="ascii", LC_ALL="C")
            self.assertIn("\u00e9", p.stdout.readline().decode())

    def test_escapes_are_dropped(self):
        self.assertEqual(["a b", "link"], ps.rows_of("\x1b[1;31ma\x1b[0m b  \r\n\x1b]8;;http://x\x07link\x1b]8;;\x1b\\\n\n"))


if __name__ == "__main__":
    unittest.main()
