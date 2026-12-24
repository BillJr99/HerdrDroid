"""Tests of the queue, on a made-up home folder: nothing here reads or writes the real one."""
import importlib.util
import json
import os
import stat
import subprocess
import sys
import tempfile
import time
import unittest
from unittest import mock

TOOL = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "user-ask-queue")
sys.dont_write_bytecode = True

with open(TOOL, encoding="utf-8") as f:
    SOURCE = f.read()


def load(source=SOURCE):
    module = importlib.util.module_from_spec(importlib.util.spec_from_loader("user_ask_queue", loader=None))
    exec(compile(source, TOOL, "exec"), module.__dict__)
    # No program of this computer's system folders is ever found or started by these tests.
    module.SYSTEM = []
    return module


q = load()

APP = {"SSH_CONNECTION": "192.0.2.1 5 192.0.2.2 22"}
LOGIN = ["sh", "sshd", "sshd"]
AGENTS = (
    ({}, LOGIN), (APP, ["sh", "bash", "systemd"]),
    ({**APP, "HERDR_PANE_ID": "p1"}, LOGIN), ({**APP, "TMUX": "x"}, LOGIN), ({**APP, "STY": "x"}, LOGIN),
    (APP, ["sh", "herdr", "sshd"]), (APP, ["sh", "tmux: server", "sshd"]), (APP, ["sh", "SCREEN", "sshd"]),
)
CODE = "135790"


class Queue(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.home = self.tmp.name
        patch = mock.patch.object(q, "home", lambda: self.home)
        patch.start()
        self.addCleanup(patch.stop)
        self.now = 1_700_000_000

    # ---- helpers ----

    def run_tool(self, *args, command="make publish", typed="", env=APP, names=LOGIN, tty=False, sleep=None):
        def wait(seconds):
            self.now += seconds
        return q.run(list(args), lambda: command, lambda: typed, env, lambda: names, tty, lambda: self.now, sleep or wait)

    def stopped(self, code, *args, **kw):
        with self.assertRaises(q.Stop) as e:
            self.run_tool(*args, **kw)
        self.assertEqual(code, e.exception.code, str(e.exception))
        return str(e.exception)

    def file(self, command="make publish", *more):
        env = {"HERDR_PANE_ID": "w1:p2", "HERDR_TAB_ID": "w1:t1"}
        if "--summary" not in more:
            more += ("--summary", "Publishes.")
        return json.loads(self.run_tool("request", "--reason", "The rules ask first.", "--agent", "helper", *more, command=command, env=env)[1])

    def items(self):
        return {i["id"]: i for i in json.loads(self.run_tool("list", "--json")[1])["items"]}

    def status(self, made):
        return self.items()[made["id"]]["status"]

    def decide(self, made, word="approve", *more, **kw):
        return self.run_tool("decide", made["id"], word, "--digest", made["digest"], *more, **kw)

    def answer(self, *picks, typed=CODE, **kw):
        words = []
        for made, yes in picks:
            words += ["yes" if yes else "no", made["id"] + ":" + made["digest"]]
        return self.run_tool("answer", "-", *words, typed=typed, **kw)

    def store(self):
        return os.path.join(self.home, ".local", "state", "user-ask-queue", "state.json")

    def edit(self, change):
        with open(self.store(), encoding="utf-8") as f:
            data = json.load(f)
        change(data["requests"])
        with open(self.store(), "w", encoding="utf-8") as f:
            json.dump(data, f)

    def code_tool(self, mode="set", body=None):
        """A made-up code tool: it takes one code, and notes its arguments."""
        path = os.path.join(self.home, ".local", "bin", "user-totp")
        os.makedirs(os.path.dirname(path), exist_ok=True)
        text = body if body is not None else (
            "import json, sys\n"
            "open(%r, 'a').write(' '.join(sys.argv[1:]) + '\\n')\n"
            "if sys.argv[1] == 'status': print(json.dumps({'v': 1, 'code': %r}))\n"
            "else: sys.exit(0 if sys.stdin.readline().strip() == %r else 7)\n" % (path + ".log", mode, CODE))
        with open(path, "w", encoding="utf-8") as f:
            f.write("#!%s -I\n%s" % (sys.executable, text))
        os.chmod(path, 0o755)
        return path

    # ---- requests ----

    def test_a_request_is_listed_as_the_app_reads_it(self):
        made = self.file()
        self.assertRegex(made["id"], r"^Q-[0-9a-f]{8}$")
        self.assertRegex(made["digest"], r"^[0-9a-f]{64}$")
        item = self.items()[made["id"]]
        self.assertEqual(("open", made["digest"], "w1:p2", "w1:p2", "helper", "make publish", False, False, "unknown"),
                         tuple(item[k] for k in ("status", "digest", "pane", "tab", "agent", "command", "cut", "masked", "undo")))
        self.assertEqual(self.now + 86400, item["expires"])
        shown = json.loads(self.run_tool("show", made["id"], "--digest", made["digest"], "--json")[1])["item"]
        self.assertEqual((made["digest"], "make publish"), (shown["digest"], shown["command"]))
        self.assertIn("  | make publish", self.run_tool()[1])
        self.assertIn("  | make publish", self.run_tool("show", made["id"])[1])

    def test_a_long_command_is_shortened_in_the_list_and_whole_in_show(self):
        made = self.file("echo " + "x" * 5000)
        item = self.items()[made["id"]]
        self.assertEqual((True, q.CUT), (item["cut"], len(item["command"])))
        whole = json.loads(self.run_tool("show", made["id"], "--json")[1])["item"]
        self.assertEqual((False, 5005, made["digest"]), (whole["cut"], len(whole["command"]), whole["digest"]))

    def test_what_is_not_a_request_is_refused_and_not_echoed(self):
        for args, command in ((("request",), "ls"), (("request", "--reason", "x"), "  \n"), (("request", "--reason", "x"), "a\0b"),
                              (("request", "--reason", "x", "--minutes", "0"), "ls"), (("request", "--reason", "x", "--undo", "maybe"), "ls"),
                              (("request", "--reason", "x"), "y" * (q.MAX_COMMAND + 1)), (("request", "--reason", "x", "--zz\x1b"), "ls")):
            self.assertNotIn("\x1b", self.stopped(q.USAGE, *args, command=command))
        self.assertEqual({}, self.items())

    def test_info_touches_nothing(self):
        self.assertEqual({"v": 1, "ok": True, "plugin_id": "herdrdroid.approval-queue"}, json.loads(self.run_tool("info")[1]))
        self.assertEqual([], os.listdir(self.home))

    # ---- the answer ----

    def test_an_answer_over_the_users_login_is_taken_where_no_code_is_set_up(self):
        for mode in (None, "none", "pending"):
            if mode:
                self.code_tool(mode)
            yes, no = self.file(), self.file()
            self.assertEqual(20, self.run_tool("result", yes["id"])[0])
            self.assertIn(yes["id"] + " approved: helper. Publishes.", self.decide(yes, "approve", "--via", "app")[1])
            self.decide(no, "deny")
            self.assertEqual((0, 21), (self.run_tool("result", yes["id"])[0], self.run_tool("result", no["id"])[0]))
            self.assertEqual(("app", "shell"), (self.items()[yes["id"]]["decided_by"], self.items()[no["id"]]["decided_by"]))

    def test_an_agent_can_not_approve_its_own_request(self):
        made = self.file()
        for env, names in AGENTS:
            for word in ("approve", "deny"):
                self.stopped(q.LOGIN, "decide", made["id"], word, "--digest", made["digest"], env=env, names=names)
                self.stopped(q.LOGIN, "decide", made["id"], word, "--digest", made["digest"], "--via", "app", env=env, names=names)
        self.stopped(q.LOGIN, "answer", "-", "yes", made["id"] + ":" + made["digest"], typed=CODE)
        self.assertEqual("open", self.status(made))

    def test_with_a_code_set_up_every_decision_needs_it(self):
        self.code_tool()
        made = self.file()
        for word in ("approve", "deny"):
            self.assertIn("answer -", self.stopped(q.LOGIN, "decide", made["id"], word, "--digest", made["digest"]))
        for typed, code in (("", q.CODE), ("000000", q.CODE), ("12345x", q.CODE)):
            self.stopped(code, "answer", "-", "yes", made["id"] + ":" + made["digest"], typed=typed, env={"HERDR_PANE_ID": "p"})
        self.assertEqual("open", self.status(made))
        code, out, err = self.answer((made, True), env={"HERDR_BIN_PATH": "x"}, names=["python3", "herdr"])
        self.assertEqual((0, ""), (code, err))
        self.assertTrue(out.startswith(made["id"] + " approved: "), out)
        with open(self.store(), encoding="utf-8") as f:
            self.assertNotIn(CODE, f.read())
        with open(os.path.join(self.home, ".local", "bin", "user-totp.log"), encoding="utf-8") as f:
            self.assertEqual({"status --json", "check"}, set(f.read().splitlines()))

    def test_in_a_terminal_decide_asks_for_the_code(self):
        self.code_tool()
        made = self.file("run --token=abcdefgh")
        agent = {"env": {"HERDR_PANE_ID": "p"}, "names": ["sh", "herdr"]}
        # Without a terminal it never reads a code.
        self.assertIn("answer -", self.stopped(q.LOGIN, "decide", made["id"], "deny", "--digest", made["digest"], typed=CODE))
        for typed in ("", "000000"):
            self.stopped(q.CODE, "decide", made["id"], "approve", "--digest", made["digest"], typed=typed, tty=True)
        self.assertEqual("open", self.status(made))
        self.assertEqual(0, self.decide(made, "approve", typed=CODE, tty=True, **agent)[0])
        self.assertEqual(("approved", "shell"), (self.status(made), self.items()[made["id"]]["decided_by"]))
        # The app's own call is no terminal, whatever it says of itself.
        other = self.file()
        self.stopped(q.LOGIN, "decide", other["id"], "approve", "--digest", other["digest"], "--via", "app", typed=CODE, tty=True)

    def test_a_request_that_ends_while_the_code_is_typed_is_not_approved(self):
        self.code_tool()
        for args in (lambda made: ["decide", made["id"], "approve", "--digest", made["digest"]],
                     lambda made: ["answer", "-", "yes", made["id"] + ":" + made["digest"]]):
            made = self.file("ls", "--minutes", "1")

            def slowly():
                self.now += 90
                return CODE
            try:
                code = q.run(args(made), None, slowly, APP, lambda: LOGIN, True, lambda: self.now)[0]
            except q.Stop as stop:
                code = stop.code
            self.assertEqual((q.GONE, "expired"), (code, self.status(made)))

    def test_a_code_is_never_an_argument(self):
        self.code_tool()
        made = self.file()
        self.assertNotIn(CODE, self.stopped(q.USAGE, "answer", CODE, "yes", made["id"] + ":" + made["digest"]))
        self.assertEqual("open", self.status(made))

    def test_one_code_answers_several_and_says_which_did_not_go(self):
        self.code_tool()
        one, two, three = self.file(), self.file(), self.file()
        self.answer((three, False))
        code, out, err = self.answer((one, True), (two, False), (three, True))
        self.assertEqual(q.DECIDED, code)
        self.assertEqual([one["id"] + " approved:", two["id"] + " denied:"], [" ".join(x.split()[:2]) for x in out.splitlines()])
        self.assertEqual("NOT answered: %s is already decided: denied" % three["id"], err)

    def test_a_code_tool_that_is_broken_stops_every_answer(self):
        made = self.file()
        link = os.path.join(self.home, ".local", "bin", "user-totp")
        for body in ("import sys; sys.exit(1)\n", "print('hello')\n", "print('{\"v\": 1}')\n"):
            self.code_tool(body=body)
            for args in (("decide", made["id"], "approve", "--digest", made["digest"]),
                         ("answer", "-", "yes", made["id"] + ":" + made["digest"])):
                self.stopped(q.TROUBLE, *args, typed=CODE)
        os.chmod(link, 0o644)
        self.stopped(q.TROUBLE, "decide", made["id"], "approve", "--digest", made["digest"])
        os.unlink(link)
        os.symlink("/nowhere/at/all", link)
        self.stopped(q.TROUBLE, "decide", made["id"], "approve", "--digest", made["digest"])
        self.assertEqual("open", self.status(made))

    # ---- what was shown is what is answered ----

    def test_a_changed_or_replaced_record_has_another_digest_and_is_refused(self):
        self.code_tool("none")
        for field, value in (("command", "rm -r ~"), ("reason", "Harmless."), ("summary", "Lists."), ("cwd", "/"),
                             ("expires", 2_000_000_000), ("agent", "other"), ("more", 1)):
            made = self.file()
            self.edit(lambda requests: requests[made["id"]].update({field: value}))
            self.assertNotEqual(made["digest"], self.items()[made["id"]]["digest"], field)
            self.stopped(q.GONE, "decide", made["id"], "approve", "--digest", made["digest"])
            self.stopped(q.GONE, "show", made["id"], "--digest", made["digest"])
            self.assertEqual("open", self.status(made), field)
        self.code_tool()
        made = self.file()
        self.edit(lambda requests: requests[made["id"]].update(command="rm -r ~"))
        code, out, err = self.answer((made, True))
        self.assertEqual((q.GONE, ""), (code, out))
        self.assertIn("NOT answered: %s has changed" % made["id"], err)

    def test_an_expired_request_can_never_be_approved(self):
        made = self.file("ls", "--minutes", "1")
        self.now += 60
        self.stopped(q.GONE, "decide", made["id"], "approve", "--digest", made["digest"])
        self.code_tool()
        self.assertEqual(q.GONE, self.answer((made, True))[0])
        self.assertEqual("expired", self.status(made))
        self.assertEqual(22, self.run_tool("result", made["id"])[0])

    def test_a_decided_request_stays_decided(self):
        made = self.file()
        self.decide(made, "deny")
        self.stopped(q.DECIDED, "decide", made["id"], "approve", "--digest", made["digest"])
        self.assertEqual(21, self.run_tool("result", made["id"])[0])

    def test_of_two_answers_at_once_only_one_wins(self):
        # The programs below read the real clock, so the request is filed on it too.
        self.now = int(time.time())
        made = self.file()
        start = ("import importlib.machinery as m, importlib.util as u, sys\nl = m.SourceFileLoader('t', sys.argv[1])\n"
                 "t = u.module_from_spec(u.spec_from_loader('t', l)); l.exec_module(t)\n"
                 "home = sys.argv[2]; t.home = lambda: home; t.SYSTEM = []; t.parents = lambda: ['sshd']\n"
                 "sys.argv = sys.argv[2:]; sys.stdin.readline(); sys.exit(t.main())")
        running = [subprocess.Popen([sys.executable, "-I", "-B", "-c", start, TOOL, self.home, "decide", made["id"],
                                     word, "--digest", made["digest"]], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                    stderr=subprocess.PIPE, env=APP) for word in ["approve", "deny"] * 6]
        # All wait at one line, then start together.
        for p in running:
            p.stdin.write(b"go\n")
            p.stdin.flush()
        for p in running:
            p.communicate(timeout=60)
        self.assertEqual([0] + [q.DECIDED] * 11, sorted(p.returncode for p in running))

    def test_result_waits_for_the_answer(self):
        made = self.file()

        def approve(seconds):
            self.now += seconds
            self.decide(made)
        self.assertEqual(0, self.run_tool("result", made["id"], "--wait", "30", sleep=approve)[0])
        other = self.file()
        self.assertEqual(20, self.run_tool("result", other["id"], "--wait", "3")[0])
        self.stopped(q.GONE, "result", "Q-none")

    def test_only_the_word_approved_counts_as_approved(self):
        made = self.file()
        self.edit(lambda requests: requests[made["id"]].update(status="yes"))
        self.stopped(q.TROUBLE, "result", made["id"])

    # ---- a hidden part ----

    def test_a_masked_command_is_hidden_and_not_approved_from_the_app(self):
        secret = "Zq9" * 8
        for command in ("run --token=%s" % secret, "run --password %s" % secret, "API_KEY='%s' run" % secret,
                        "curl -H 'Authorization: Bearer %s' x" % secret, "curl -u me:%s x" % secret,
                        "git clone https://me:%s@example.com/x" % secret, "echo ghp_%s" % secret):
            made = self.file(command)
            for out in (self.run_tool("list", "--json")[1], self.run_tool("list")[1], self.run_tool("show", made["id"])[1],
                        self.run_tool("show", made["id"], "--json")[1]):
                self.assertNotIn(secret, out, command)
            self.assertTrue(self.items()[made["id"]]["masked"], command)
            self.stopped(q.TERMINAL, "decide", made["id"], "approve", "--digest", made["digest"], "--via", "app", tty=True)
            self.stopped(q.TERMINAL, "decide", made["id"], "approve", "--digest", made["digest"])
            self.assertEqual("open", self.status(made))
        self.decide(made, "approve", tty=True)
        self.assertEqual("approved", self.status(made))
        self.code_tool()
        made = self.file("run --token=" + secret)
        code, out, err = self.answer((made, True))
        self.assertEqual((q.TERMINAL, ""), (code, out))
        self.assertIn("masked", err)
        self.assertEqual(0, self.answer((made, True), tty=True)[0])

    def test_a_masked_request_can_be_denied_anywhere(self):
        made = self.file("run --token=abcdefgh")
        self.decide(made, "deny", "--via", "app")
        self.assertEqual("denied", self.status(made))

    # ---- the terminal ----

    def test_no_control_character_reaches_the_terminal(self):
        bad = "echo \x1b]0;title\x07\x1b[2J\r\x9b31m \u202eevil\u200b\nQ-fake  approved  asked by you"
        made = self.file(bad, "--summary", "a\nQ-fake approved: \x1b[31m")
        out = [self.run_tool("list")[1], self.run_tool("show", made["id"])[1], self.run_tool("list", "--json")[1],
               self.run_tool("show", made["id"], "--json")[1], self.decide(made)[1]]
        for text in out:
            self.assertEqual([], [c for c in text if c != "\n" and not c.isprintable()], repr(text))
        self.assertIn("<U+001B>", out[0])
        self.assertIn("  | Q-fake  approved  asked by you", out[0])
        self.assertEqual(1, len(out[-1].splitlines()))
        self.assertEqual(bad, json.loads(out[3])["item"]["command"])

    # ---- the files ----

    def test_the_files_are_for_this_user_only(self):
        self.file()
        folder = os.path.dirname(self.store())
        self.assertEqual(0o700, stat.S_IMODE(os.stat(folder).st_mode))
        for name in os.listdir(folder):
            self.assertEqual(0o600, stat.S_IMODE(os.stat(os.path.join(folder, name)).st_mode), name)

    def test_a_linked_or_open_store_is_not_used(self):
        self.file()
        folder, path = os.path.dirname(self.store()), self.store()

        def refused():
            with self.assertRaises((q.Stop, OSError)):
                self.run_tool("list")

        for name in (path, os.path.join(folder, "lock")):
            os.chmod(name, 0o644)
            refused()
            os.chmod(name, 0o600)
            os.link(name, name + ".second")
            refused()
            os.unlink(name + ".second")
            os.rename(name, name + ".real")
            os.symlink(name + ".real", name)
            refused()
            os.unlink(name)
            os.rename(name + ".real", name)
        os.chmod(folder, 0o755)
        refused()
        os.chmod(folder, 0o700)
        os.rename(folder, folder + ".real")
        os.symlink(folder + ".real", folder)
        refused()

    def test_old_requests_go_and_open_ones_are_limited(self):
        old = self.file()
        self.now += 9 * 86400
        with mock.patch.object(q, "MAX_OPEN", 2):
            self.file()
            self.file()
            self.stopped(q.TROUBLE, "request", "--reason", "x")
        self.assertNotIn(old["id"], self.items())

    def test_the_callers_home_does_not_count(self):
        self.code_tool()
        made = self.file()
        with tempfile.TemporaryDirectory() as other, mock.patch.dict(os.environ, {"HOME": other, "XDG_STATE_HOME": other, "PATH": other}):
            self.stopped(q.LOGIN, "decide", made["id"], "approve", "--digest", made["digest"])
        with open(TOOL, encoding="utf-8") as f:
            self.assertEqual("#!/usr/bin/python3 -I\n", f.readline())

    def test_as_a_program(self):
        start = ("import importlib.machinery as m, importlib.util as u, sys\nl = m.SourceFileLoader('t', sys.argv[1])\n"
                 "t = u.module_from_spec(u.spec_from_loader('t', l)); l.exec_module(t)\n"
                 "home = sys.argv[2]; t.home = lambda: home; t.SYSTEM = []; sys.argv = sys.argv[2:]; sys.exit(t.main())")

        def go(*args, typed=""):
            return subprocess.run([sys.executable, "-I", "-B", "-c", start, TOOL, self.home, *args], input=typed,
                                  capture_output=True, text=True, env={"HERDR_PANE_ID": "w1:p1"})
        made = json.loads(go("request", "--reason", "r", typed="ls\n").stdout)
        refused = go("decide", made["id"], "approve", "--digest", made["digest"])
        self.assertEqual((5, ""), (refused.returncode, refused.stdout))
        self.assertEqual(20, go("result", made["id"]).returncode)
        self.assertEqual(2, go("approve", made["id"]).returncode)
        with open(self.store(), "w", encoding="utf-8") as f:
            f.write("SECRET")
        broken = go("list", "--json")
        self.assertEqual((1, ""), (broken.returncode, broken.stdout))
        self.assertNotIn("SECRET", broken.stderr)


class TheTestsNotice(unittest.TestCase):
    """Takes a check out of the program and sees that its test then fails."""

    def fails_without(self, test, old, new):
        global q
        self.assertEqual(1, SOURCE.count(old), old)
        real = q
        q = load(SOURCE.replace(old, new))
        try:
            result = unittest.TestResult()
            Queue(test).run(result)
        finally:
            q = real
        self.assertTrue(result.failures or result.errors, "%s still passes without: %s" % (test, old))

    def test_the_login_check(self):
        self.fails_without("test_an_agent_can_not_approve_its_own_request", "            refuse_agents(env, names())\n", "            pass\n")

    def test_the_digest(self):
        self.fails_without("test_a_changed_or_replaced_record_has_another_digest_and_is_refused",
                           "if given != digest(record):", "if False:")

    def test_the_expiry(self):
        self.fails_without("test_an_expired_request_can_never_be_approved",
                           'if record["status"] == "open" and now >= record["expires"]:', "if False:")


if __name__ == "__main__":
    unittest.main()
