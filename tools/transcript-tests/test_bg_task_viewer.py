"""2.2.15 background task viewer: the computer's side, from sanitized fixtures (no live sessions read).

Commands and end states from a Claude session log, the task output paths the viewer may read (and only those),
paging back through output, secret masking, and a subagent's own log read as a transcript (truncated last line).
"""
import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_kiro_reader import load  # noqa: E402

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
        t0 = time.time()
        self.r.redact_text(blob)
        self.r.redact_text("a.b-" * 65536)
        self.assertLess(time.time() - t0, 3.0)

    def test_quoted_json_keys_are_masked(self):
        out = self.r.redact_text('{"password": "hunter2", "api_key":"abc123x"}')
        self.assertNotIn("hunter2", out)
        self.assertNotIn("abc123x", out)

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


if __name__ == "__main__":
    unittest.main()
