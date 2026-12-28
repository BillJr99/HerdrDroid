"""The program behind "Run as me" (app/src/main/assets/run_as_me.py), with a code tool made up for each test."""
import contextlib
import json
import os
import subprocess
import sys
import tempfile
import time
import unittest

PROGRAM = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main", "assets", "run_as_me.py")
GOOD = "482915"

# Takes GOOD once, on standard input only. Every call is noted, with its arguments.
TOOL = """#!/bin/sh
echo "$*" >> "%(dir)s/calls"
IFS= read -r code
[ "$*" = check ] || exit 2
[ -e "%(dir)s/used" ] && exit 7
[ "$code" = """ + GOOD + """ ] || exit 7
: > "%(dir)s/used"
echo '{"v":1,"ok":true}'
"""


class RunAsMe(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = os.path.realpath(tmp.name)
        self.tool = self.script("tool", TOOL % {"dir": self.dir})

    def script(self, name, text):
        path = os.path.join(self.dir, name)
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
        os.chmod(path, 0o755)
        return path

    def path(self, name):
        return os.path.join(self.dir, name)

    def start(self, *lines, code=GOOD, **change):
        p = subprocess.Popen([sys.executable, "-I", PROGRAM], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.addCleanup(self.end, p)
        ask = {"v": 1, "code": code, "tool": self.tool, "folder": self.dir, "steps": [s if isinstance(s, dict) else {"line": s} for s in lines]}
        ask.update(change)
        p.stdin.write(json.dumps(ask).encode() + b"\n")
        p.stdin.flush()
        return p

    def end(self, p):
        p.kill()
        p.wait()
        for f in (p.stdin, p.stdout, p.stderr):
            with contextlib.suppress(OSError):
                f.close()

    def say(self, p, word):
        p.stdin.write(word.encode() + b"\n")
        p.stdin.flush()

    def until(self, p, name):
        """The events up to the first one that has [name], or to the end."""
        seen = []
        for line in filter(bytes.strip, p.stdout):
            seen.append(json.loads(line))
            if name in seen[-1]:
                break
        return seen

    def run_all(self, *lines, **change):
        """Runs [lines] as the app does: it asks for each one after the first."""
        p = self.start(*lines, **change)
        seen = []
        while True:
            got = self.until(p, "exit")
            seen += got
            if not got or "exit" not in got[-1]:
                self.assertEqual(b"", p.stderr.read())
                return seen
            try:
                self.say(p, "go")
            except BrokenPipeError:
                pass

    def out(self, events):
        return "".join(e.get("out", "") for e in events)

    # ---- The code ----

    def test_a_right_code_runs_the_command_and_the_same_code_never_again(self):
        events = self.run_all("echo hello; exit 3")
        self.assertEqual({"ok": True}, events[0])
        self.assertEqual("hello\n", self.out(events))
        self.assertEqual({"exit": 3}, events[-1])
        self.assertEqual([{"no": "code", "exit": 7}], self.run_all("touch again"))
        self.assertFalse(os.path.exists(self.path("again")))

    def test_without_a_right_code_nothing_runs(self):
        for code in ("000000", "", "48291", "4829150", "48291a", "٤٨٢٩١٥", None, 482915, ["482915"], GOOD + "\n"):
            with self.subTest(code=code):
                self.assertEqual("code", self.run_all("touch ran", code=code)[0]["no"])
        self.assertFalse(os.path.exists(self.path("ran")))
        # What is not six digits does not even reach the tool.
        with open(self.path("calls"), encoding="utf-8") as f:
            self.assertEqual("check\n", f.read())

    def test_a_tool_that_does_not_plainly_say_yes_counts_as_no(self):
        for name, text in {
            "silent": "exit 0", "old": "echo 'usage: x' >&2; exit 2", "words": "echo PASS", "false": """echo '{"v":1,"ok":false}'""",
            "one": """echo '{"v":1,"ok":1}'""", "version": """echo '{"v":2,"ok":true}'""", "fails": """echo '{"v":1,"ok":true}'; exit 9""",
            "list": "echo '[]'",
        }.items():
            with self.subTest(tool=name):
                tool = self.script(name, "#!/bin/sh\n" + text + "\n")
                self.assertEqual("code", self.run_all("touch ran", tool=tool)[0]["no"])
        for tool in (self.path("missing"), "tool", "", None, self.dir):
            with self.subTest(tool=tool):
                self.assertEqual([{"no": "tool"}], self.run_all("touch ran", tool=tool))
        self.assertFalse(os.path.exists(self.path("ran")))

    def plain(self, answer, exit):
        """A made-up tool that is older than the plugin's. It notes its arguments and prints [answer]."""
        return self.script("plain", "#!/bin/sh\necho \"$*\" >> '%s/plain-calls'\nprintf '%%s' '%s'\nexit %d\n" % (self.dir, answer, exit))

    def plain_calls(self):
        with open(self.path("plain-calls"), encoding="utf-8") as f:
            calls = f.read().splitlines()
        os.remove(self.path("plain-calls"))
        return calls

    def test_a_plain_tool_gets_the_code_as_its_argument_once(self):
        for answer in ("PASS\n", "PASS"):
            events = self.run_all("echo hello", tool=self.plain(answer, 0), plain=True)
            self.assertEqual("hello\n", self.out(events))
            self.assertEqual(["check " + GOOD], self.plain_calls())

    def test_a_plain_tools_no_is_said_and_never_tried_again(self):
        for answer, exit, means in (("FAIL\n", 1, 7), ("FAIL (no key)\n", 1, 3), ("FAIL (locked out for up to 10 minutes)\n", 1, 9),
                                    ("PASS\n", 1, 2), ("FAIL\n", 0, 2), ("PASS\nmore\n", 0, 2), ("pass\n", 0, 2), ("", 0, 2), ("usage: x\n", 2, 2),
                                    ('{"v":1,"ok":true}\n', 0, 2), (" PASS\n", 0, 2)):
            with self.subTest(answer=answer, exit=exit):
                self.assertEqual([{"no": "code", "exit": means}], self.run_all("touch ran", tool=self.plain(answer, exit), plain=True))
                self.assertEqual(["check " + GOOD], self.plain_calls())
        self.assertFalse(os.path.exists(self.path("ran")))

    def test_only_the_app_makes_a_tool_a_plain_one(self):
        for plain in (False, None, 1, "true"):
            with self.subTest(plain=plain):
                self.assertEqual("code", self.run_all("touch ran", tool=self.plain("PASS\n", 0), plain=plain)[0]["no"])
                self.assertEqual(["check"], self.plain_calls())

    def test_the_code_is_in_no_argument_environment_or_output(self):
        spy = self.script("spy", "#!/bin/sh\ntr '\\0' '\\n' < /proc/$PPID/cmdline > '%s/seen'; env >> '%s/seen'\n%s" %
                          (self.dir, self.dir, (TOOL % {"dir": self.dir}).split("\n", 1)[1]))
        events = self.run_all("env; cat /proc/$PPID/cmdline /proc/$$/cmdline; ls -l /proc/$$/fd", tool=spy)
        with open(self.path("seen"), encoding="utf-8") as f:
            self.assertNotIn(GOOD, f.read())
        self.assertNotIn(GOOD, json.dumps(events))

    def test_a_bad_request_costs_no_code(self):
        self.assertEqual([{"no": "folder"}], self.run_all("touch ran", folder=self.path("gone")))
        self.assertEqual([{"no": "folder"}], self.run_all("touch ran", folder="relative"))
        for steps in ([], "touch ran", [{"line": 1}], [{}], [{"line": "echo a\x00b"}], [{"line": "touch ran"}, "x"]):
            with self.subTest(steps=steps):
                self.assertEqual([{"no": "request"}], self.run_all(steps=steps))
        self.assertFalse(os.path.exists(self.path("calls")))

    def test_a_request_that_did_not_come_whole_does_nothing(self):
        for part in (b"", b"{", b'{"v":1,"code":"482915"', b"[]\n", b"no json\n"):
            with self.subTest(part=part):
                r = subprocess.run([sys.executable, "-I", PROGRAM], input=part, capture_output=True, timeout=20)
                self.assertEqual([{"no": "request"}], [json.loads(x) for x in r.stdout.strip().splitlines()])
        whole = json.dumps({"v": 1, "code": GOOD, "tool": self.tool, "folder": self.dir, "steps": [{"line": "touch ran"}]}).encode()
        subprocess.run([sys.executable, "-I", PROGRAM], input=whole, capture_output=True, timeout=20)
        self.assertFalse(os.path.exists(self.path("ran")), "the line's end was missing")
        self.assertFalse(os.path.exists(self.path("calls")))

    # ---- What runs ----

    def test_every_byte_arrives(self):
        text = "it's \"two\"\n\ttab $(date) `id` \\ back ${HOME} é 日本 🙂 !! * ; & | < >  end  "
        for name, line in {
            "quotes": "printf %s 'it'\\''s \"$HOME\" $(x) `y`'",
            "heredoc": "cat <<'END'\n" + text + "\nEND\n",
            "200 lines": "\n".join("echo 'line %d $x'" % n for n in range(200)),
            "substitution": "echo \"$(printf 'a\\nb')\"",
        }.items():
            with self.subTest(name):
                os.path.exists(self.path("used")) and os.remove(self.path("used"))
                want = subprocess.run(["bash", "-lc", line], cwd=self.dir, capture_output=True, check=True).stdout.decode()
                self.assertEqual(want, self.out(self.run_all(line)))
        self.assertIn(text, subprocess.run(["bash", "-c", "cat <<'END'\n" + text + "\nEND"], capture_output=True).stdout.decode())

    def test_the_shell_is_a_login_shell_of_the_user_in_the_folder(self):
        self.assertEqual(self.dir + "\n", self.out(self.run_all("pwd")))

    def test_a_script_runs_as_it_was_shown_whatever_the_file_holds_now(self):
        self.script("s.sh", "touch other\n")
        shown = "echo \"$0 $1\"\necho 'shown'\n"
        events = self.run_all({"line": "exec bash -c \"$1\" ./s.sh one", "script": shown})
        self.assertEqual("./s.sh one\nshown\n", self.out(events))
        self.assertFalse(os.path.exists(self.path("other")))

    def test_several_run_in_order_and_stop_at_the_first_that_fails(self):
        events = self.run_all("echo 1", "echo 2; exit 4", "touch third")
        self.assertEqual("1\n2\n", self.out(events))
        self.assertEqual([{"exit": 0}, {"exit": 4}], [e for e in events if "exit" in e])
        self.assertFalse(os.path.exists(self.path("third")))
        with open(self.path("calls"), encoding="utf-8") as f:
            self.assertEqual("check\n", f.read(), "one code for all")

    def test_the_next_one_starts_only_when_the_app_asks_for_it(self):
        p = self.start("echo 1", "touch second")
        self.until(p, "exit")
        time.sleep(1)
        self.assertFalse(os.path.exists(self.path("second")))
        p.stdin.close()
        self.assertEqual(0, p.wait(10))
        self.assertFalse(os.path.exists(self.path("second")), "the link broke between the two")

    def test_a_signal_is_told_as_a_shell_does(self):
        self.assertEqual({"exit": 137}, self.run_all("kill -9 $$")[-1])

    # ---- While it runs ----

    def test_stop_ends_the_command_and_what_it_started(self):
        p = self.start("trap '' TERM; echo up; (trap '' TERM; sleep 3; touch late) & sleep 30", "touch second")
        self.until(p, "out")
        began = time.monotonic()
        self.say(p, "stop")
        last = self.until(p, "exit")[-1]
        self.assertTrue(last["stopped"])
        self.assertLess(time.monotonic() - began, 8)
        p.wait(10)
        self.assertFalse(os.path.exists(self.path("second")))

    def test_stop_ends_a_child_that_outlives_its_shell(self):
        p = self.start("(trap '' TERM; sleep 4; touch late) & echo up; sleep 30")
        self.until(p, "out")
        self.say(p, "stop")
        self.assertTrue(self.until(p, "exit")[-1]["stopped"])
        p.wait(10)
        time.sleep(4)
        self.assertFalse(os.path.exists(self.path("late")))

    def test_a_lost_link_lets_the_running_command_finish_and_starts_no_other(self):
        p = self.start("echo up; sleep 1; for i in 1 2 3; do echo more; done; touch first", "touch second")
        self.until(p, "out")
        p.stdin.close()
        p.stdout.close()
        p.wait(10)
        self.assertTrue(os.path.exists(self.path("first")))
        self.assertFalse(os.path.exists(self.path("second")))

    def test_a_question_gets_no_answer_and_is_reported(self):
        p = self.start("read -r a; touch answered")
        events = self.until(p, "waits")
        self.assertTrue(events[-1]["waits"])
        self.assertFalse(os.path.exists(self.path("answered")), "an empty answer would have gone on")
        self.say(p, "stop")
        self.assertTrue(self.until(p, "exit")[-1]["stopped"])
        self.assertFalse(os.path.exists(self.path("answered")))

    def test_there_is_no_terminal_to_ask_at(self):
        self.assertNotEqual(0, self.run_all("read -r a < /dev/tty")[-1]["exit"])

    def test_a_program_left_in_the_background_does_not_hold_the_card(self):
        began = time.monotonic()
        events = self.run_all("sleep 20 & echo done")
        self.assertEqual("done\n", self.out(events))
        self.assertLess(time.monotonic() - began, 10)

    def test_too_much_output_is_cut_in_the_middle(self):
        events = self.run_all("head -c 5000000 /dev/zero | tr '\\0' x; echo; echo the end")
        text = self.out(events)
        self.assertLess(len(text), 1_300_000)
        self.assertTrue(text.endswith("the end\n"))
        self.assertTrue(any(e.get("cut") for e in events))

    def test_letters_are_not_torn_between_two_pieces(self):
        self.assertEqual("é" * 3 + "\n", self.out(self.run_all("printf '\\303'; sleep 0.3; printf '\\251éé\\n'")))

    def test_waits_skips_processes_of_other_users(self):
        import re
        with open(PROGRAM) as fh:
            src = fh.read()
        m = re.search(r"(?ms)^def waits\(pipe\):.*?(?=^def |\Z)", src)
        self.assertIsNotNone(m, "waits() moved; update this test")
        import unittest.mock as mock
        ns = {"os": os, "READ": "0"}
        exec(compile(m.group(0), PROGRAM, "exec"), ns)
        waits = ns["waits"]
        real_stat = os.stat
        real_listdir = os.listdir
        real_open = open

        class FakeStat:
            def __init__(self, dev, ino, uid):
                self.st_dev = dev
                self.st_ino = ino
                self.st_uid = uid

        me = os.geteuid()
        pipe_dev, pipe_ino = 99, 100
        others = {"1": me + 1 if me + 1 < 60000 else me - 1, "2": me}

        def fake_listdir(path):
            if path == "/proc":
                return list(others)
            return real_listdir(path)

        def fake_stat(path):
            if path == "/proc/1":
                return FakeStat(0, 0, others["1"])
            if path == "/proc/2":
                return FakeStat(0, 0, others["2"])
            if path == "/proc/1/fd/0":
                return FakeStat(pipe_dev, pipe_ino, others["1"])
            if path == "/proc/2/fd/0":
                return FakeStat(7, 8, others["2"])
            return real_stat(path)

        def fail_syscall(path, *args, **kwargs):
            if "syscall" in str(path):
                raise AssertionError("syscall file of another user must not be read")
            return real_open(path, *args, **kwargs)

        class Pipe:
            st_dev = pipe_dev
            st_ino = pipe_ino

        with mock.patch("os.listdir", side_effect=fake_listdir), \
                mock.patch("os.stat", side_effect=fake_stat), \
                mock.patch("builtins.open", side_effect=fail_syscall):
            self.assertFalse(waits(Pipe()))


if __name__ == "__main__":
    unittest.main()
