"""2.2.15 background task viewer: the computer's side, from sanitized fixtures (no live sessions read).

Commands and end states from a Claude session log, the task output paths the viewer may read (and only those),
paging back through output, secret masking, and a subagent's own log read as a transcript (truncated last line).
"""
import contextlib
import fcntl
import json
import os
import re
import shutil
import signal
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_kiro_reader import load  # noqa: E402


def time_limit():
    """Six seconds of processor time (the longest test needs 2.4), more on a slower processor: this work takes about 0.22 s on
    the reference one. Text handling that is not linear takes minutes here."""
    start = time.process_time()
    for _ in range(12):
        re.sub(r"\b(\w+)=(\w+)", lambda m: m[1], "token abc=def " * 20000)
    return 6.0 * max(1.0, (time.process_time() - start) / 0.25)


FIX = Path(__file__).resolve().parents[2] / "app" / "src" / "test" / "resources" / "bg-tasks-2215"
SID = "5f0c1e2a-0000-4000-8000-00000000beef"
CWD = "/home/dev/proj"
SLUG = "-home-dev-proj"


class Env:
    """A temporary home with the fixture session log and a fake /tmp/claude-<uid> task folder."""

    def __init__(self):
        self.td = tempfile.TemporaryDirectory()
        root = Path(self.td.name)
        self.home = root / "home"
        self.tmp = root / "tmp-claude"
        self.reader = load(str(self.home))
        self.reader.claude_tmp = lambda: str(self.tmp)
        proj = self.home / ".claude" / "projects" / SLUG
        (proj / SID / "subagents").mkdir(parents=True)
        self.log = proj / (SID + ".jsonl")
        shutil.copy(FIX / "session.jsonl", self.log)
        self.sub = proj / SID / "subagents" / "agent-a0f1e2d3c4b5a6978.jsonl"
        shutil.copy(FIX / "subagent.jsonl", self.sub)
        self.tasks = self.tmp / SLUG / SID / "tasks"
        self.tasks.mkdir(parents=True)
        (self.tasks / "b1abc2def.output").write_text("BUILD SUCCESSFUL\n")
        (self.tasks / "b2secret9.output").write_text("curl: (7) Failed to connect\n")
        (self.tasks / "b3running1.output").write_text("Thu Dec  4 10:02:05\n")
        # A subagent's task output is a link to its log: listed with the subagents, never as a task.
        os.symlink(self.sub, self.tasks / "a0f1e2d3c4b5a6978.output")

    def close(self):
        self.td.cleanup()


class BgTaskViewer(unittest.TestCase):
    def setUp(self):
        self.env = Env()
        self.r = self.env.reader

    def tearDown(self):
        self.env.close()

    def tasks(self, running=()):
        opened = {os.path.realpath(self.env.tasks / (t + ".output")) for t in running}
        return {t["id"]: t for t in self.r.claude_tasks(CWD, str(self.env.log), opened)}

    def test_commands_come_from_the_session_log_whole_and_masked(self):
        t = self.tasks(running=("b3running1",))
        self.assertEqual({"b1abc2def", "b2secret9", "b3running1"}, set(t))
        self.assertEqual("./gradlew --no-daemon testDebugUnitTest --tests 'com.example.FooTest' 2>&1 | tail -50", t["b1abc2def"]["command"])
        self.assertEqual("Run Foo tests", t["b1abc2def"]["title"])
        # Found by the result's backgroundTaskId alone (its text names no ID); secrets masked.
        cmd = t["b2secret9"]["command"]
        self.assertIn("--token •••", cmd)
        self.assertIn("Bearer •••", cmd)
        self.assertNotIn("s3cr3tvalue", cmd)
        self.assertNotIn("abcdefghijkl1234", cmd)
        self.assertEqual("while true; do date; sleep 5; done", t["b3running1"]["command"])

    def test_end_state_and_exit_code_from_task_notifications(self):
        t = self.tasks(running=("b3running1",))
        self.assertEqual(("completed", 0), (t["b1abc2def"]["status"], t["b1abc2def"]["exit"]))
        self.assertEqual(("failed", 7), (t["b2secret9"]["status"], t["b2secret9"]["exit"]))
        self.assertTrue(t["b3running1"]["running"])
        self.assertNotIn("status", t["b3running1"])
        self.assertNotIn("exit", t["b3running1"])

    def test_without_titles_nothing_is_read_from_the_log(self):
        t = {x["id"]: x for x in self.r.claude_tasks(CWD, str(self.env.log), set(), titles=False)}
        self.assertEqual({"b1abc2def", "b2secret9", "b3running1"}, set(t))
        self.assertTrue(all("command" not in x and "status" not in x for x in t.values()))

    def test_task_notes_parse(self):
        notes = {}
        self.r.task_notes("<task-notification>\n<task-id>bx1</task-id>\n<status>completed</status>\n"
                          "<summary>Background command \"check exit code 5 path\" completed (exit code 0)</summary>\n"
                          "</task-notification><task-notification><task-id>bx2</task-id><status>killed</status>"
                          "<summary>stopped</summary></task-notification>", notes)
        self.assertEqual({"bx1": ("completed", 0), "bx2": ("killed", None)}, notes)

    def test_only_task_output_files_are_tailed(self):
        ok = self.r.tail_file(str(self.env.tasks / "b1abc2def.output"), -1)
        self.assertTrue(ok["ok"])
        self.assertEqual("BUILD SUCCESSFUL\n", ok["text"])
        self.assertEqual(0, ok["start"])
        for bad in (str(self.env.tasks / "a0f1e2d3c4b5a6978.output"),  # a link to a subagent log
                    str(self.env.log),
                    str(self.env.tasks / ".." / "tasks" / "b1abc2def.output"),
                    str(self.env.tmp / SLUG / "x.output"),
                    "/etc/passwd"):
            self.assertFalse(self.r.tail_file(bad, -1)["ok"], bad)

    def test_tail_pages_back_and_follows_forward(self):
        f = self.env.tasks / "b3running1.output"
        line = b"x" * 99 + b"\n"  # 100-byte lines: every read starts and ends on a line
        f.write_bytes(line * 1400)
        first = self.r.tail_file(str(f), -1)
        self.assertTrue(first["cut"])
        self.assertEqual(140000, first["next"])
        self.assertEqual(0, first["start"] % 100)
        self.assertGreaterEqual(first["start"], 140000 - 65536)
        self.assertTrue(first["text"].startswith("x") and first["text"].endswith("\n"))
        page = self.r.tail_file(str(f), 0, first["start"])
        self.assertEqual(first["start"], page["next"])
        self.assertEqual(0, page["start"] % 100)
        self.assertEqual(page["next"] - page["start"], len(page["text"]))
        with open(f, "ab") as h:
            h.write(b"done\n")
        more = self.r.tail_file(str(f), first["next"])
        self.assertEqual("done\n", more["text"])
        self.assertEqual(first["next"], more["start"])

    def test_output_text_is_masked(self):
        f = self.env.tasks / "b2secret9.output"
        f.write_text("export OPENAI_API_KEY=" + "sk-" + "proj-abcd1234\nAuthorization: Bearer " + "tok.abc-12345\n"
                     "git sha 0123456789abcdef0123456789abcdef01234567\ninput_tokens=1234\n" + "AKIA" + "ABCDEFGHIJKLMNOP\n")
        text = self.r.tail_file(str(f), -1)["text"]
        self.assertNotIn("abcd1234", text)
        self.assertNotIn("tok.abc-12345", text)
        self.assertNotIn("ABCDEFGHIJKLMNOP", text)
        self.assertIn("0123456789abcdef0123456789abcdef01234567", text)
        self.assertIn("input_tokens=1234", text)

    def test_a_secret_split_between_writes_is_never_shown_in_part(self):
        f = self.env.tasks / "b3running1.output"
        f.write_text("start\npassword=hun")
        first = self.r.tail_file(str(f), -1)
        self.assertEqual("start\n", first["text"])  # the line still being written waits
        with open(f, "a") as h:
            h.write("ter2\n")
        more = self.r.tail_file(str(f), first["next"])
        self.assertEqual("password=•••\n", more["text"])
        # A quiet file's unfinished last line is shown (a task that ended without a newline).
        f.write_text("last line")
        os.utime(f, (1, 1))
        self.assertEqual("last line", self.r.tail_file(str(f), -1)["text"])

    def test_full_reads_end_on_a_line_and_progress_lines_show(self):
        f = self.env.tasks / "b3running1.output"
        body = b"y" * 99 + b"\n"
        f.write_bytes(b"start\n")
        first = self.r.tail_file(str(f), -1)
        with open(f, "ab") as h:
            h.write(body * 2700 + b"password=hunter2\n" + body * 10)
        big = self.r.tail_file(str(f), first["next"])
        self.assertTrue(big["text"].endswith("\n"))
        rest = self.r.tail_file(str(f), big["next"])
        self.assertNotIn("hunter2", big["text"] + rest["text"])
        # A progress bar that only redraws with \r still shows.
        f.write_bytes(b"10%\r20%\r30%")
        self.assertEqual("10%\r20%\r", self.r.tail_file(str(f), -1)["text"])
        # A long line with no line end is shown once it passes 16 KB.
        f.write_bytes(b"z" * 20000)
        self.assertEqual(20000, len(self.r.tail_file(str(f), -1)["text"]))
        self.assertNotIn("leak2", self.r.redact_text("SPRING_DATASOURCE_HIKARI_POOL_CONFIG_SETTINGS_PASSWORD=leak2"))

    def test_masking_is_fast_on_long_tokens(self):
        import random, time
        rnd = random.Random(1)
        blob = "".join(rnd.choice("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.") for _ in range(262144))
        t0 = time.process_time()
        self.r.redact_text(blob)
        self.r.redact_text("a.b-" * 65536)
        self.assertLess(time.process_time() - t0, time_limit())

    def test_quoted_json_keys_are_masked(self):
        out = self.r.redact_text('{"password": "hunter2", "api_key":"abc123x"}')
        self.assertNotIn("hunter2", out)
        self.assertNotIn("abc123x", out)

    def test_a_quoted_value_with_no_closing_quote_is_masked(self):
        # Review r4 NOTE 1: a quoted value cut at the line end (no closing quote) used to pass through.
        for line, secret in (('password="hunter2abc', "hunter2abc"), ('password="hunter2abc\n', "hunter2abc"),
                             ("password='hun\r", "hun"), ('{"api_key": "' + "sk-" + "projabcd1234\n", "abcd1234"),
                             ('"client_secret": "zq9x', "zq9x")):
            self.assertNotIn(secret, self.r.redact_text(line), line)
        self.assertEqual('{"password": •••, "x": 1}\n', self.r.redact_text('{"password": "hunter2", "x": 1}\n'))
        import time
        t0 = time.process_time()
        self.r.redact_text(('password="' + "a" * 1000) * 256)
        self.r.redact_text('token="' * 40000)
        self.r.redact_text("'" * 262144)
        self.assertLess(time.process_time() - t0, time_limit())

    def no_part(self, secret, *texts):
        """No three characters of [secret] in a row show in any of [texts]."""
        for i in range(len(secret) - 2):
            for t in texts:
                self.assertNotIn(secret[i:i + 3], t, (secret, texts))

    def test_a_line_cut_mid_value_never_shows_its_tail_in_the_next_read(self):
        # Review r4 NOTE 2: a line sent before its line end (5 s quiet rule, or 16 KB or more) used to have the
        # rest of a split secret shown in clear by the next read, which starts mid-line.
        f = self.env.tasks / "b3running1.output"
        cases = (("password=", "hunter2xyz"), ("Authorization: Bearer ", "tok.abc-12345678"),
                 ('{"api_key": "', "abcd1234efgh9\"}"), ("export TOKEN=", "zzq8wv7u6t"), ("key ", "sk-" + "ant-abcdef123456"))
        for key, value in cases:
            for k in range(0, len(value)):
                # No line end at all in the read, and quiet: the unfinished line is sent as it is.
                f.write_bytes((key + value[:k]).encode())
                os.utime(f, (1, 1))
                first = self.r.tail_file(str(f), -1)
                with open(f, "ab") as h:
                    h.write((value[k:] + " done\n").encode())
                more = self.r.tail_file(str(f), first["next"])
                self.assertEqual(f.stat().st_size, more["next"])
                self.no_part(value.rstrip('"}').replace("sk-", ""), first["text"], more["text"])
                self.assertIn("done", more["text"])
        # Ordinary words on such a line still show, a prompt included.
        f.write_bytes(b"Password:")
        os.utime(f, (1, 1))
        first = self.r.tail_file(str(f), -1)
        self.assertEqual("Password:", first["text"])
        f.write_bytes(b"Downloading layer 3 of 7")
        os.utime(f, (1, 1))
        first = self.r.tail_file(str(f), -1)
        self.assertEqual("Downloading layer 3 of 7", first["text"])
        with open(f, "ab") as h:
            h.write(b" ok\n")
        self.assertEqual(" ok\n", self.r.tail_file(str(f), first["next"])["text"])
        # A long line still being written waits at its last space, so the word in progress is read whole.
        f.write_bytes(b"w " * 8200 + b"sk-" + b"ant-ab")
        first = self.r.tail_file(str(f), -1)
        self.assertTrue(first["text"].endswith("w "))
        self.assertNotIn("ant-ab", first["text"])
        with open(f, "ab") as h:
            h.write(b"cdefgh12345\n")
        more = self.r.tail_file(str(f), first["next"])
        self.assertEqual("sk-•••\n", more["text"])
        # A long word with no space to wait at is sent; the next read's first word is masked (its start was cut off).
        f.write_bytes(b"y" * 20000)
        first = self.r.tail_file(str(f), -1)
        self.assertEqual(20000, first["next"])
        with open(f, "ab") as h:
            h.write(b"tail after\n")
        self.assertEqual("••• after\n", self.r.tail_file(str(f), first["next"])["text"])
        # A page back that ends mid-word masks that word; reading on from there masks the rest of it.
        f.write_bytes(b"x\npassword=hunter2xyz and more\n")
        for k in range(len("x\npassword="), len("x\npassword=hunter2xyz")):
            page = self.r.tail_file(str(f), 0, k)
            on = self.r.tail_file(str(f), k)
            self.no_part("hunter2xyz", page["text"], on["text"])
        # Reads that start and end on a line are unchanged (no extra masking of ordinary words).
        f.write_bytes(b"first line\nsecond line\n")
        self.assertEqual("second line\n", self.r.tail_file(str(f), len(b"first line\n"))["text"])

    def test_non_ascii_pages_join_by_byte_offsets(self):
        # Review NOTE (r2 to r4): offsets are bytes, so pages of non-ASCII output past the phone's 256 KB cap
        # join with nothing repeated and nothing missing.
        f = self.env.tasks / "b3running1.output"
        body = "".join("é漢😀 line %d ünïcödé\n" % i for i in range(16000))
        raw = body.encode()
        self.assertGreater(len(raw), 262144 + 65536)
        f.write_bytes(raw)
        first = self.r.tail_file(str(f), -1)
        self.assertEqual(len(raw), first["next"])
        self.assertEqual(raw[first["start"]:].decode(), first["text"])
        text, start = first["text"], first["start"]
        while start > 0:
            page = self.r.tail_file(str(f), 0, start)
            self.assertEqual(start, page["next"])
            self.assertEqual(raw[page["start"]:page["next"]].decode(), page["text"])
            text, start = page["text"] + text, page["start"]
        self.assertEqual(body, text)
        # One long line with no line end: pages and partial sends still begin and end on whole characters.
        f.write_bytes(("漢" * 30000).encode())  # 90000 bytes, no line end, no space
        first = self.r.tail_file(str(f), -1)
        self.assertNotIn("�", first["text"])
        page = self.r.tail_file(str(f), 0, first["start"])
        self.assertNotIn("�", page["text"])
        self.assertEqual(first["start"], page["next"])
        f.write_bytes(("😀" * 4097).encode() + "漢".encode()[:2])  # a fresh line over 16 KB, last character cut
        sent = self.r.tail_file(str(f), 0)
        self.assertEqual(4097 * 4, sent["next"])
        self.assertNotIn("�", sent["text"])

    def test_shell_output_is_its_stdout_file_in_this_sessions_tasks_folder(self):
        target = str(self.env.tasks / "b3running1.output")
        procs = [{"pid": 11, "shell": "while true; do date; sleep 5; done"}, {"pid": 12, "shell": "x"}, {"pid": 13}]
        links = {"/proc/11/fd/1": target, "/proc/12/fd/1": "/tmp/elsewhere/b.output", "/proc/13/fd/1": target}
        real = os.path.realpath
        with patch.object(self.r.os.path, "realpath", side_effect=lambda p: links.get(p) or real(p)):
            self.r.shell_outputs(procs, str(self.env.tasks))
        self.assertEqual(os.path.realpath(target), procs[0].get("output"))
        self.assertNotIn("output", procs[1])
        self.assertNotIn("output", procs[2])  # not a shell Claude started

    def test_subagent_log_reads_as_a_transcript_with_a_truncated_last_line(self):
        self.r.PIN["pin"] = str(self.env.sub)
        try:
            out = self.r.claude(CWD, {})
        finally:
            self.r.PIN.clear()
        kinds = [i["t"] for i in out["items"]]
        self.assertIn("user", kinds)
        self.assertIn("text", kinds)
        self.assertIn("tool", kinds)
        texts = " ".join(i.get("text", "") for i in out["items"])
        self.assertIn("Survey the parser files", texts)
        self.assertIn("Two files: lexer.kt and parser.kt.", texts)
        self.assertNotIn("half wri", texts)
        # Masked on the computer: the secret-looking tokens in the tool output and the reply never leave it.
        flat = json.dumps(out["items"])
        self.assertNotIn("abcd1234", flat)
        self.assertNotIn("abcdefghijklmnopq", flat)
        # The phone's rendering test reads exactly these items.
        golden = json.loads((FIX / "subagent-items.json").read_text())
        self.assertEqual(golden, out["items"])
        # The cursor stops at the last whole line, so the cut-off record is read once it is complete.
        whole = self.env.sub.read_bytes()
        self.assertEqual(whole.rfind(b"\n") + 1, out["cur"]["off"])

    # Follow-ups (review r2, codex final review P1 2-4). Every value below is a made-up placeholder.
    PEM_BEGIN = "-----BEGIN " + "RSA PRIVATE KEY-----"
    PEM_END = "-----END " + "RSA PRIVATE KEY-----"
    PEM_BODY = ["FAKEKEYLINEONEaaaaaaaaaaaaaaaaaaaa", "FAKEKEYLINETWObbbbbbbbbbbbbbbbbbbb", "FAKEKEYLINETHREEcccccc=="]

    def test_password_style_keys_digit_values_and_punctuation_in_values_are_masked(self):
        cases = {
            "pass=fakepw1": "pass=•••", "DB_PASS=fakepw2": "DB_PASS=•••", "pwd=fakepw3": "pwd=•••",
            "MYSQL_PWD=fakepw4": "MYSQL_PWD=•••", "passwd: fakepw5": "passwd: •••", "dbPass=fakepw6": "dbPass=•••",
            "DB_PASSWORD=123456": "DB_PASSWORD=•••", "secret=424242": "secret=•••", "token: 98765": "token: •••",
            '{"password": 1234, "x": 1}': '{"password": •••, "x": 1}', "password='777'": "password=•••",
            "password=fake,pw;x&y": "password=•••", "api_key=ab&cd": "api_key=•••", "client_secret=1,2;3": "client_secret=•••",
            "https://h.test/cb?token=fakeq&user=dev": "https://h.test/cb?token=•••&user=dev",
        }
        for line, want in cases.items():
            self.assertEqual(want, self.r.redact_text(line), line)

    def test_ordinary_output_and_prose_are_not_masked(self):
        for line in ("input_tokens=1234", "max_tokens: 4096", "Total tokens: 51,234", "token_count=5", "maxTokens=200",
                     "PASS: 12", "# PASS:  3", "pass: 3", "bypass=1", "compass: north", "Tests passed: 12",
                     "PWD=/srv/app/proj", "OLDPWD=/tmp", "passing tests: 4", "the password is required",
                     "Password:", "git sha 0123456789abcdef", "a, b; c & d"):
            self.assertEqual(line, self.r.redact_text(line), line)

    def test_other_auth_schemes_cookie_headers_and_pass_suffix_keys_are_masked(self):
        # agy final review 2.
        cases = {
            "Authorization: Basic ZmFrZTpmYWtl": "Authorization: Basic •••",
            "Authorization: Token fake9a8b7c6d5e": "Authorization: Token •••",
            "-H 'Authorization: FAKEFAKEFAKEFAKE1234'": "-H 'Authorization: •••'",
            "Cookie: _ga=1; SID=fakesid1; HSID=fakesid2": "Cookie: •••",
            "Set-Cookie: sid=fakesid3; Path=/; HttpOnly\nnext": "Set-Cookie: •••\nnext",
            'curl -H "Cookie: a=fakec1; b=fakec2" x': 'curl -H "Cookie: •••',
            'Cookie: a="fakeq"; b=1': "Cookie: •••",
            "PGPASS=fakepg1": "PGPASS=•••", "DBPASS=fakepg2": "DBPASS=•••", "OLDPWD=fakepw": "OLDPWD=•••",
        }
        for line, want in cases.items():
            self.assertEqual(want, self.r.redact_text(line), line)
        for line in ("Authorization: required for this step", "OLDPWD=/srv/old", "trespass=0", "Bearer of good news"):
            self.assertEqual(line, self.r.redact_text(line), line)

    def test_only_the_working_folder_keys_may_show_a_path_and_a_passcode_is_masked(self):
        cases = {"MYSQL_PWD=/fakepw1": "MYSQL_PWD=•••", "dbPwd=~fakepw2": "dbPwd=•••", "pwd=/srv/app": "pwd=/srv/app",
                 "passcode: 123456": "passcode: •••", "PASSCODE=fakepc1": "PASSCODE=•••", "pass_code=4321": "pass_code=•••",
                 "passkey=fakepk1": "passkey=•••", "OLD_PWD=/srv/old": "OLD_PWD=/srv/old", "passport=none": "passport=none"}
        for line, want in cases.items():
            self.assertEqual(want, self.r.redact_text(line), line)

    def test_a_value_that_is_not_a_secret_is_still_searched_for_one(self):
        # Opus review B1: an exempt match used to hide a secret later in its value from the scan.
        for line, secret in (("https://h.test/cb?bypass=1&token=fakeTOK123", "fakeTOK123"),
                             ("compass=n&api_key=fakeKEY1", "fakeKEY1"), ("PWD=/srv/app;PASSWORD=fakePW1", "fakePW1"),
                             ("bypass=x;password=fakePW2", "fakePW2"), ("trespass=0,DB_PASS=fakePW3", "fakePW3"),
                             ("PASS: x,secret=fakeSEC1", "fakeSEC1"), ("max_tokens=1,token=fakeTOK2", "fakeTOK2")):
            self.assertNotIn(secret, self.r.redact_text(line), line)
            # The read-edge logic sees the same spans.
            self.assertTrue(any(line[s:e].find(secret) >= 0 for _, s, e in self.r.secret_spans(line)), line)
        self.assertEqual("bypass=1&token=•••", self.r.redact_text("bypass=1&token=fakeTOK4"))
        # A lower-case single word with a colon and a word value is a password; a test summary is not.
        self.assertEqual("pass: •••", self.r.redact_text("pass: fakepw10"))
        self.assertEqual("pwd: •••", self.r.redact_text("pwd: fakepw11"))
        self.assertEqual("PASS: TestFoo", self.r.redact_text("PASS: TestFoo"))

    def test_password_tools_and_ampersands_inside_a_secret(self):
        # Coordinator follow-up: sshpass and MySQL -p forms, a postgres URL, and a secret holding "&name=".
        cases = {
            "sshpass -p fakeSP1 ssh host": "sshpass -p ••• ssh host",
            "sshpass -pfakeSP2 ssh host": "sshpass -p••• ssh host",
            "sshpass -v -p 'fake SP3' ssh host": "sshpass -v -p ••• ssh host",
            "mysql -u root -pfakeMY1 db": "mysql -u root -p••• db",
            "mysqladmin -h db.test -u root -p'fakeMY2' status": "mysqladmin -h db.test -u root -p••• status",
            "mysqldump --password=fakeMY3 db": "mysqldump --password=••• db",
            'psql "postgresql://app:fakePG1@db.test/app"': 'psql "postgresql://•••@db.test/app"',
            "PASSWORD=p@ss&w=rd ./run": "PASSWORD=••• ./run",
            "export DB_PASS='a&b=c'": "export DB_PASS=•••",
            "token=x,a=b": "token=•••",
        }
        for line, want in cases.items():
            self.assertEqual(want, self.r.redact_text(line), line)
            self.assertEqual(want, self.r.redact_text(want), "idempotent: " + want)
        # Left alone: mysql's bare -p (it prompts), its port flags, and a query string's next parameter.
        for line in ("mysql -u root -p mydb", "mysql --port=3306 -P 3306 db", "ls -p", "sshpass -f pwfile ssh h"):
            self.assertEqual(line, self.r.redact_text(line), line)
        # Pinned (documented): in a URL query, &name= starts the next parameter, so a raw & in a value ends it there.
        self.assertEqual("https://h.test/cb?password=•••&w=rd", self.r.redact_text("https://h.test/cb?password=p@ss&w=rd"))
        # A running shell's command gets the same.
        self.assertNotIn("fakeSP4", self.r.mask_shell("sshpass -p fakeSP4 scp f host:"))
        self.assertNotIn("fakeMY4", self.r.mask_shell("mysql -u root -pfakeMY4 -e 'select 1'"))
        import time
        t0 = time.process_time()
        self.r.redact_text("mysql " * 43690)
        self.r.redact_text("sshpass -a" * 26214)
        self.r.redact_text("sshpass" + " -a" * 87000 + " -p fakeSP9")
        self.r.redact_text("password=a&" * 23831)
        self.r.secret_spans("mysql " * 43690)
        self.assertLess(time.process_time() - t0, time_limit())

    def test_review3_quoted_passwords_and_tool_names(self):
        # mask_shell: a quoted -p or KEY= value is never split when another word is masked (review 3 B2, B3).
        for cmd, secret in (("mysql -h db -u root -p'Zq7 Kx9' -e \"UPDATE t SET password='x1' WHERE id=1\"", "Kx9"),
                            ("sshpass -p'Zq7 Kx9' ssh h 'echo token=abc'", "Kx9"),
                            ("mysql -u root -p'Zq7\"Kx9' --password-file x", "Kx9"),
                            ("PASSWORD='Zq7 Kx9' ./run --token fakeT", "Kx9"),
                            ("PASSWORD='Zq7 Kx9' ./run", "Kx9")):
            out = self.r.mask_shell(cmd)
            self.assertNotIn(secret, out, cmd)
            self.assertNotIn("Zq7", out, cmd)
        self.assertEqual("ls -la  /tmp", self.r.mask_shell("ls -la  /tmp"))
        self.assertEqual("echo 'hello  world'", self.r.mask_shell("echo 'hello  world'"))
        cases = {
            "mysql -e 'select 1;' -pfakeMY5": "mysql -e 'select 1;' -p•••",
            "sshpass -P assword -p fakeSP5 ssh h": "sshpass -P assword -p ••• ssh h",
            "SSHPASS -p fakeSP6 x": "SSHPASS -p ••• x",
        }
        for line, want in cases.items():
            self.assertEqual(want, self.r.redact_text(line), line)
        for line in ("gcc -I/usr/include/mysql -pthread x.c", "mysql_config --libs -pfoo", "mysqlclient -px",
                     "mysqld --pid-file=/run/m.pid"):
            self.assertEqual(line, self.r.redact_text(line), line)
        import time
        t0 = time.process_time()
        self.r.redact_text("mariadb-" * 32768)
        self.r.secret_spans("mariadb-" * 32768)
        self.r.redact_text("mysql '" * 37449)
        self.assertLess(time.process_time() - t0, time_limit())

    def test_cookie_masking_is_linear(self):
        import time
        t0 = time.process_time()
        # Long chains of pairs that are not secrets: no recursion, and the secret at the end is still found.
        out = self.r.redact_text("bypass=" + "a&bypass=" * 30000 + "a&token=fakeTOK5")
        self.assertNotIn("fakeTOK5", out)
        self.r.secret_spans("PWD=/" + ";PWD=/" * 40000)
        self.r.redact_text("cookie: x " * 26214)
        self.r.redact_text("Cookie: abc " * 21845)
        self.r.secret_spans("cookie: x " * 26214)
        self.assertLess(time.process_time() - t0, time_limit())

    def test_a_shells_process_row_masks_its_wrapper_command_too(self):
        cmd = "mysql -u root --password fakepw12 && PGPASSWORD=fakepw13 psql"
        wrapper = ["/bin/bash", "-c", "source /h/.claude/shell-snapshots/snap.sh && eval '" + cmd
                   + "' < /dev/null && pwd -P >| /tmp/claude-1a2b-cwd"]
        shell = self.r.claude_shell_command(wrapper)
        self.assertNotIn("fakepw12", shell)
        self.assertNotIn("fakepw13", shell)
        self.assertIn("psql", shell)  # the rest of the command still shows
        self.assertIn("--password •••", shell)
        # A quoted value is one word: no part of it shows.
        out = self.r.mask_shell("tool --password 'fake horse battery'")
        self.assertNotIn("horse", out)
        self.assertNotIn("fake", self.r.mask_shell("gpg --passphrase fakepw14 -d f.gpg"))
        # A nested command in quotes is masked word by word too (review 2).
        for cmd, secret in (('bash -c "mysql -u root --password fakepw15"', "fakepw15"),
                            ("ssh host 'tool --token fakeTOK9 run'", "fakeTOK9"),
                            ("sh -c 'gpg --passphrase fakePP1 -d f'", "fakePP1")):
            self.assertNotIn(secret, self.r.mask_shell(cmd), cmd)
        # The process row built from the same wrapper.
        real_open = open

        def fake_open(path, *a, **k):
            if path == "/proc/4242/cmdline":
                import io
                return io.BytesIO(("\0".join(wrapper) + "\0").encode())
            return real_open(path, *a, **k)
        with patch("builtins.open", side_effect=fake_open):
            rows = self.r.pane_procs("p1", table={4242: (1, 0, 0, 0, 0, 4242)}, pids=[4242])[0]
        self.assertEqual(1, len(rows))
        self.assertIn("shell", rows[0])
        flat = json.dumps(rows)
        self.assertNotIn("fakepw12", flat)
        self.assertNotIn("fakepw13", flat)

    def test_a_read_that_starts_inside_the_pem_end_line_shows_what_follows(self):
        f = self.env.tasks / "b3running1.output"
        f.write_text(self.PEM_BEGIN + "\n" + self.PEM_BODY[0] + "\n" + self.PEM_END + "\nafter text\n")
        raw = f.read_bytes()
        at = raw.index(b"-----END") + 6
        out = self.r.tail_file(str(f), at)
        self.assertIn("after text", out["text"])
        self.assertNotIn("FAKEKEY", out["text"])

    def test_a_running_shells_command_is_masked_word_by_word(self):
        def shell(cmd):
            return self.r.claude_shell_command(["/bin/bash", "-c", "source /h/.claude/shell-snapshots/snap.sh && eval '"
                                                + cmd + "' < /dev/null && pwd -P >| /tmp/claude-1a2b-cwd"])
        out = shell("curl -s --token fakeflag1 https://example.test/api")
        self.assertNotIn("fakeflag1", out)
        self.assertIn("--token •••", out)
        out = shell("env PASSWORD=fakeenv2 ./deploy.sh")
        self.assertNotIn("fakeenv2", out)
        # Nothing to mask: the command keeps its own spacing, so the phone still matches it.
        self.assertEqual("while true;  do date; done", shell("while true;  do date; done"))

    def test_a_pem_private_key_body_is_masked_whole(self):
        block = "\n".join([self.PEM_BEGIN] + self.PEM_BODY + [self.PEM_END])
        out = self.r.redact_text("before\n" + block + "\nafter\n")
        self.assertEqual("before\n" + self.PEM_BEGIN + "\n•••\n" + self.PEM_END + "\nafter\n", out)
        # No END yet (cut, or still being written): masked to the end of the text.
        out = self.r.redact_text("x\n" + self.PEM_BEGIN + "\n" + self.PEM_BODY[0] + "\n")
        self.assertNotIn("FAKEKEY", out)
        self.assertIn(self.PEM_BEGIN, out)
        # A public key or certificate is not a secret.
        pub = "-----BEGIN " + "PUBLIC KEY-----\nFAKEPUBLICaaaa\n-----END " + "PUBLIC KEY-----"
        self.assertEqual(pub, self.r.redact_text(pub))

    def test_a_pem_key_split_between_reads_never_shows_its_body(self):
        f = self.env.tasks / "b3running1.output"
        f.write_text("start\n" + self.PEM_BEGIN + "\n" + self.PEM_BODY[0] + "\n")
        first = self.r.tail_file(str(f), -1)
        with open(f, "a") as h:
            h.write(self.PEM_BODY[1] + "\n" + self.PEM_BODY[2] + "\n" + self.PEM_END + "\nafter\n")
        more = self.r.tail_file(str(f), first["next"])
        both = first["text"] + more["text"]
        self.assertNotIn("FAKEKEY", both)
        self.assertIn(self.PEM_END + "\nafter\n", more["text"])
        # A read that starts after the END shows as it is.
        with open(f, "a") as h:
            h.write("ordinary line\n")
        self.assertEqual("ordinary line\n", self.r.tail_file(str(f), more["next"])["text"])
        # A page back that starts inside the body, and one that ends inside it.
        raw = f.read_bytes()
        mid = raw.index(self.PEM_BODY[1].encode())
        page = self.r.tail_file(str(f), mid)
        self.assertNotIn("FAKEKEY", page["text"])
        self.assertIn("after", page["text"])
        back = self.r.tail_file(str(f), 0, mid + len(self.PEM_BODY[1]) + 1)
        self.assertNotIn("FAKEKEY", back["text"])
        self.assertIn("start", back["text"])

    def test_subagent_patches_and_diffs_are_masked_on_the_computer(self):
        sec = "fakepatchpw9"
        recs = [
            {"type": "assistant", "isSidechain": True, "message": {"role": "assistant", "content": [
                {"type": "tool_use", "id": "toolu_P1", "name": "apply_patch", "input": {"input":
                    "*** Begin Patch\n*** Update File: cfg.env\n-DB_PASS=old" + sec + "\n+DB_PASS=" + sec + "\n*** End Patch"}},
                {"type": "tool_use", "id": "toolu_P2", "name": "Edit", "input": {"file_path": "/w/a.yml",
                    "old_string": "password: " + sec, "new_string": "api_key: " + sec}},
                {"type": "tool_use", "id": "toolu_P3", "name": "Write", "input": {"file_path": "/w/id_rsa",
                    "content": self.PEM_BEGIN + "\n" + self.PEM_BODY[0] + "\n" + self.PEM_END + "\n"}},
            ]}},
        ]
        with open(self.env.sub, "a") as h:
            h.write("\n")
            for r in recs:
                h.write(json.dumps(r) + "\n")
        self.r.PIN["pin"] = str(self.env.sub)
        try:
            out = self.r.claude(CWD, {})
        finally:
            self.r.PIN.clear()
        tools = [i for i in out["items"] if i.get("t") == "tool" and i.get("id", "").startswith("toolu_P")]
        self.assertEqual(3, len(tools))
        self.assertIn("patch", tools[0])
        self.assertIn("diff", tools[1])
        self.assertIn("diff", tools[2])
        flat = json.dumps(out)
        self.assertNotIn(sec, flat)
        self.assertNotIn("FAKEKEY", flat)
        self.assertIn("DB_PASS=•••", tools[0]["patch"])

    def test_task_and_subagent_titles_are_masked_before_they_are_shortened(self):
        tok = "ghp_" + "FAKEFAKEFAKEFAKEFAKE1234"
        with open(self.env.log, "a") as h:
            h.write(json.dumps({"type": "assistant", "message": {"role": "assistant", "content": [
                {"type": "tool_use", "id": "toolu_T1", "name": "Bash", "input": {
                    "command": "deploy --password=fakepw7 " + "x" * 200, "run_in_background": True}},
                {"type": "tool_use", "id": "toolu_T2", "name": "Bash", "input": {
                    "command": "true", "description": "Use " + tok + " to poll", "run_in_background": True}}]}}) + "\n")
            for tid, use in (("b4title01", "toolu_T1"), ("b5title02", "toolu_T2")):
                h.write(json.dumps({"type": "user", "message": {"role": "user", "content": [
                    {"type": "tool_result", "tool_use_id": use, "content": "Command running in background."}]},
                    "toolUseResult": {"backgroundTaskId": tid}}) + "\n")
        (self.env.tasks / "b4title01.output").write_text("x\n")
        (self.env.tasks / "b5title02.output").write_text("x\n")
        t = self.tasks()
        self.assertNotIn("fakepw7", t["b4title01"]["title"])
        self.assertIn("--password=•••", t["b4title01"]["title"])
        self.assertNotIn("FAKEFAKE", t["b5title02"]["title"])
        # A subagent whose first prompt or tool description carries a token.
        sub2 = self.env.sub.parent / "agent-b0f1e2d3c4b5a6979.jsonl"
        sub2.write_text(json.dumps({"type": "user", "isSidechain": True, "message": {"role": "user",
                                    "content": "Check the API with token=fakesubtok1 please"}}) + "\n")
        sub3 = self.env.sub.parent / "agent-c0f1e2d3c4b5a6970.jsonl"
        sub3.write_text(json.dumps({"type": "assistant", "isSidechain": True, "message": {"role": "assistant", "content": [
            {"type": "tool_use", "id": "toolu_S3", "name": "Bash", "input": {"command": "true", "description": "Try " + tok}}]}}) + "\n")
        subs = {s["id"]: s for s in self.r.claude_subagents(str(self.env.log), 0)}
        flat = json.dumps(subs)
        self.assertNotIn("fakesubtok1", flat)
        self.assertNotIn("FAKEFAKE", flat)
        self.assertIn("token=•••", subs["b0f1e2d3c4b5a6979"]["title"])

    def test_final_r2_a_command_title_is_masked_like_its_command_field(self):
        # agy final review round 2, finding 1: with no description the title is the command, and was masked more weakly
        # than the row's command field (--token VALUE and --password VALUE stayed in the title).
        cmds = {"b6title03": "curl -s --token fakeTitleTok1 https://example.test/api",
                "b7title04": "python3 app.py --password fakeTitlePw2 --host db.internal"}
        with open(self.env.log, "a") as h:
            for n, (tid, cmd) in enumerate(cmds.items()):
                h.write(json.dumps({"type": "assistant", "message": {"role": "assistant", "content": [
                    {"type": "tool_use", "id": "toolu_R%d" % n, "name": "Bash", "input": {
                        "command": cmd, "run_in_background": True}}]}}) + "\n")
                h.write(json.dumps({"type": "user", "message": {"role": "user", "content": [
                    {"type": "tool_result", "tool_use_id": "toolu_R%d" % n, "content": "Command running in background."}]},
                    "toolUseResult": {"backgroundTaskId": tid}}) + "\n")
                (self.env.tasks / (tid + ".output")).write_text("x\n")
        t = self.tasks()
        for tid, secret in (("b6title03", "fakeTitleTok1"), ("b7title04", "fakeTitlePw2")):
            self.assertNotIn(secret, t[tid]["title"], t[tid])
            self.assertNotIn(secret, t[tid]["command"], t[tid])
            self.assertIn("•••", t[tid]["title"])
        self.assertEqual("curl -s --token ••• https://example.test/api", t["b6title03"]["title"])
        self.assertEqual("python3 app.py --password ••• --host db.internal", t["b7title04"]["title"])

    def test_final_r2_escaped_quotes_and_quote_joined_tails_never_show_a_suffix(self):
        # codex final review round 2, P1 2: an escaped quote ended a quoted value, and the shell display preferred the
        # partly masked text when the mask counts tied. Also the two tails left open by the masking round.
        r = self.r
        for text in ('password="fakeEsc\\"Tail1" next', '{"password": "fakeEsc\\"Tail1"}', "token='fakeEsc\\'Tail1' x",
                     'sshpass -p "fakeEsc\\"Tail1" ssh h', 'mysql -u u -p"fakeEsc\\"Tail1" db'):
            out = r.redact_text(text)
            self.assertNotIn("Tail1", out, text)
            self.assertNotIn("fakeEsc", out, text)
        for cmd, prefix in (("mysql -u root -p'fakeHun'Tail2 -e x", "-p•••"), ("TOKEN='fake b'Tail3 ./run", "TOKEN=•••"),
                            ('PASSWORD="fakeEsc\\"Tail4" ./run', "PASSWORD=•••"), ('export TOKEN="fake"Tail5; echo hi', "TOKEN=•••"),
                            ("deploy --token='fake x'Tail6 now", "--token=•••"),
                            ('sshpass -p "fake\'sTail7" ssh host', "-p •••"), ('sshpass -p "fakeEsc\\"Tail8" ssh host', "-p •••"),
                            ("sshpass -p fake'Tail9' ssh host", "-p •••")):
            out = r.mask_shell(cmd)
            self.assertNotIn("Tail", out, (cmd, out))
            self.assertNotIn("fake", out, (cmd, out))
            self.assertIn(prefix, out, (cmd, out))
        # A command with nothing to mask keeps its own spacing (the phone matches it to the screen).
        self.assertEqual("echo 'a  b'  done", r.mask_shell("echo 'a  b'  done"))
        # Long runs of escaped quotes stay linear.
        import time
        start = time.time()
        r.redact_text('password="' + '\\"' * 100000 + '" tail')
        r.mask_shell('PASSWORD="' + '\\"' * 20000 + '" ./run')
        self.assertLess(time.time() - start, 5)

    def test_final_r3_sshpass_password_with_space_and_single_quote_never_shows_a_suffix(self):
        # agy final review round 3, BLOCK: a password holding both a space and a single quote was wrapped in single
        # quotes, the text patterns stopped at the inner quote and the tie-break picked that partly masked form.
        r = self.r
        for cmd in ('sshpass -p "my \'secret\'" ssh host', 'sshpass -p "foo \'bar baz" ssh host',
                    'sshpass -p "my \'super secret\' pw" ssh host'):
            out = r.mask_shell(cmd, 4000)
            for leak in ("secret", "bar", "baz", "super", "pw'", "foo", "my"):
                self.assertNotIn(leak, out.replace("sshpass", ""), (cmd, out))
            self.assertEqual("sshpass -p ••• ssh host", out, cmd)
        # Existing shapes keep masking.
        for cmd, prefix in (("mysql -u root -p'fakeHun'Tail2 -e x", "-p•••"), ("TOKEN='fake b'Tail3 ./run", "TOKEN=•••"),
                            ('PASSWORD="fakeEsc\\"Tail4" ./run', "PASSWORD=•••")):
            out = r.mask_shell(cmd)
            self.assertNotIn("Tail", out, (cmd, out))
            self.assertIn(prefix, out, (cmd, out))

    def test_final_r4_a_length_tie_never_shows_a_split_quoted_secret_tail(self):
        # agy final review round 4, BLOCK: the length tie-break picked the command's own text (a leaked tail) when later
        # escaped-quote words made the word-by-word form longer. A tie always takes the word-by-word form.
        r = self.r
        tail = " echo a\\\"b c\\\"d e\\\"f g\\\"h i\\\"j k\\\"l m\\\"n"
        for cmd, leak in (("TOKEN='a'secret" + tail, "secret"), ("sshpass -p 'a'secret" + tail, "secret"),
                          ("mysql -u root -p'a'z echo a\\\"b c\\\"d e\\\"f", "z echo")):
            out = r.mask_shell(cmd, 4000)
            self.assertNotIn(leak, out.replace("sshpass", ""), (cmd, out))
            self.assertIn("•••", out)
        self.assertTrue(r.mask_shell("TOKEN='a'secret" + tail, 4000).startswith("TOKEN=••• echo"))
        # Every earlier case still masks: the round-3 sshpass cases, -p'hun'ter2, TOKEN='a b'c, escaped quotes.
        for cmd in ('sshpass -p "my \'secret\'" ssh host', 'sshpass -p "foo \'bar baz" ssh host',
                    'sshpass -p "my \'super secret\' pw" ssh host'):
            self.assertEqual("sshpass -p ••• ssh host", r.mask_shell(cmd, 4000), cmd)
        self.assertNotIn("ter2", r.mask_shell("mysql -u root -p'hun'ter2 -e x"))
        self.assertNotIn("ter2", r.mask_shell("sshpass -p'hun'ter2 ssh h"))
        self.assertEqual("TOKEN=•••", r.mask_shell("TOKEN='a b'c").split()[0] + "")
        self.assertNotIn("c", r.mask_shell("TOKEN='a b'c").replace("TOKEN", ""))
        out = r.mask_shell('PASSWORD="ab\\"cd" ./run')
        self.assertNotIn("cd", out)

    def test_main_log_still_skips_sidechain_records(self):
        self.assertTrue(self.r.is_subagent_log(str(self.env.sub)))
        self.assertFalse(self.r.is_subagent_log(str(self.env.log)))
        with open(self.env.log, "a") as h:
            h.write(json.dumps({"type": "user", "isSidechain": True, "message": {"role": "user", "content": "SIDECHAIN ONLY"}}) + "\n")
        self.r.PIN["pin"] = str(self.env.log)
        try:
            out = self.r.claude(CWD, {})
        finally:
            self.r.PIN.clear()
        self.assertNotIn("SIDECHAIN ONLY", json.dumps(out["items"]))


class FollowEndsWithItsChannel(unittest.TestCase):
    def test_nothing_is_left_after_20_quick_visits_to_a_quiet_chat(self):
        # sshd frees a session's place only when its program exits, and a quiet chat gives nothing to write.
        with tempfile.TemporaryDirectory() as home:
            folder = Path(home, ".claude", "projects", SLUG)
            folder.mkdir(parents=True)
            (folder / "demo.jsonl").write_text(json.dumps({"type": "user", "message": {"role": "user", "content": "hello"}}) + "\n")
            script = Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "assets" / "transcript.py"
            visits = []
            for i in range(20):
                p = subprocess.Popen([sys.executable, str(script), "__follow__", "claude", CWD, "{}", "60"],
                                     stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, env={**os.environ, "HOME": home})
                if i % 2:
                    self.assertTrue(json.loads(p.stdout.readline())["ok"])
                p.stdout.close()
                visits.append(p)
            end = time.monotonic() + 4
            while time.monotonic() < end and any(p.poll() is None for p in visits):
                time.sleep(0.05)
            left = [p for p in visits if p.poll() is None]
            for p in left:
                p.kill()
            for p in visits:
                p.wait()
            self.assertEqual(0, len(left))

    SCRIPT = Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "assets" / "transcript.py"

    def agy_home(self, home):
        """An agy home with one conversation large enough that a visit can end in the middle of its copy."""
        cid = "11111111-2222-3333-4444-555555555555"
        folder = Path(home, ".gemini", "antigravity-cli", "conversations")
        folder.mkdir(parents=True)
        with contextlib.closing(sqlite3.connect(folder / (cid + ".db"))) as c:
            c.execute("CREATE TABLE steps (idx INTEGER, step_type INTEGER, status INTEGER, metadata BLOB, step_payload BLOB)")
            c.execute("INSERT INTO steps VALUES (0, 99, 3, zeroblob(0), zeroblob(48000000))")
            c.commit()
        return json.dumps({"pin_sid": cid})

    def test_no_copy_of_an_agy_chat_is_left_after_visits_that_end_mid_read(self):
        with tempfile.TemporaryDirectory() as home, tempfile.TemporaryDirectory() as tmp:
            cur = self.agy_home(home)
            ended_mid_read = 0
            for visit in range(60):  # A slow computer misses the short moment now and then, so go on until seven were caught.
                if visit >= 12 and ended_mid_read > 6:
                    break
                before = os.listdir(tmp)
                p = subprocess.Popen([sys.executable, str(self.SCRIPT), "__follow__", "agy", CWD, cur, "60"],
                                     stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                     env={**os.environ, "HOME": home, "TMPDIR": tmp})
                end = time.monotonic() + 10
                while time.monotonic() < end and not (copies := set(os.listdir(tmp)) - set(before)):
                    time.sleep(0.001)
                ended_mid_read += any(n.startswith("hd-agy-") for n in copies)
                p.stdout.close()
                try:
                    p.wait(6)
                finally:
                    p.kill()
                    p.wait()
            self.assertGreater(ended_mid_read, 6)
            self.assertEqual([], os.listdir(tmp))

    def test_no_copy_is_left_when_the_visit_ends_as_its_folder_is_made_or_removed(self):
        # The visits above hit these moments only now and then, so here the interrupt comes exactly there.
        make = tempfile.mkdtemp
        real_rmtree = tempfile.TemporaryDirectory._rmtree.__func__

        def interrupt():
            signal.pthread_kill(threading.main_thread().ident, signal.SIGINT)

        def made(*args, **kwargs):
            folder = make(*args, **kwargs)
            interrupt()
            return folder

        @classmethod
        def removed(cls, name, *args, **kwargs):
            interrupt()
            return real_rmtree(cls, name, *args, **kwargs)

        self.addCleanup(signal.signal, signal.SIGINT, signal.signal(signal.SIGINT, lambda *_: sys.exit(0)))
        for name, change in (("made", patch.object(tempfile, "mkdtemp", made)), ("removed", patch.object(tempfile.TemporaryDirectory, "_rmtree", removed))):
            with self.subTest(name), tempfile.TemporaryDirectory() as home, tempfile.TemporaryDirectory() as tmp:
                cid = json.loads(self.agy_home(home))["pin_sid"]
                with patch.dict(os.environ), patch.object(tempfile, "tempdir", tmp):
                    reader = load(home)
                    with change, self.assertRaises(SystemExit):
                        with reader.AgyDb("conversations/%s.db" % cid) as c:
                            self.assertIsNotNone(c)
                    self.assertEqual([], os.listdir(tmp))

    def test_copies_a_killed_read_left_are_removed_later_but_never_one_in_use(self):
        # A read stopped at its time limit (SIGKILL) cannot clean up after itself.
        with tempfile.TemporaryDirectory() as home, tempfile.TemporaryDirectory() as tmp:
            cur = self.agy_home(home)
            old = time.time() - 2 * 3600
            for name, at in (("hd-agy-left", old), ("hd-agy-new", None), ("hd-agy-used", old), ("other-left", old)):
                Path(tmp, name).mkdir()
                Path(tmp, name, "c.db").write_text("x")
                if at:
                    os.utime(Path(tmp, name), (at, at))
            os.symlink(Path(tmp, "other-left"), Path(tmp, "hd-agy-link"))
            held = os.open(Path(tmp, "hd-agy-used"), os.O_RDONLY)
            self.addCleanup(os.close, held)
            fcntl.flock(held, fcntl.LOCK_EX)
            out = subprocess.run([sys.executable, str(self.SCRIPT), "agy", CWD, cur], stdin=subprocess.DEVNULL, capture_output=True,
                                 env={**os.environ, "HOME": home, "TMPDIR": tmp}, timeout=60).stdout
            self.assertTrue(json.loads(out)["ok"])
            self.assertEqual(["hd-agy-link", "hd-agy-new", "hd-agy-used", "other-left"], sorted(os.listdir(tmp)))
            self.assertTrue(Path(tmp, "other-left", "c.db").exists())


if __name__ == "__main__":
    unittest.main()
