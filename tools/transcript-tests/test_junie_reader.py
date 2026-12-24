"""The Junie reader in app/src/main/assets/transcript.py (26.12.1), on a session store laid out the
way Junie writes it: <home>/sessions/index.jsonl naming each session folder, and the rendered
transcript.md inside it. Only the sessions folder is read. Synthetic fixtures only (no real
session, no secret file). Verified 9/9 failing against pre-fix transcript.py (b6b2e10bd~1).
Run: python3 -I -m pytest tools/transcript-tests/test_junie_reader.py -q
"""
import json
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_kiro_reader import load as load_reader  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURE = os.path.join(HERE, "fixtures", "junie")
PROJECT = "/home/user/project"
OTHER = "/home/user/other"


def load(home):
    reader = load_reader(home)
    reader._junie_proc_entries = lambda cwd, pids=None: []
    return reader


def copy_fixture(home):
    """Copy the fixture home into a temp folder so a test can append to it."""
    dst = os.path.join(home, "home")
    shutil.copytree(os.path.join(FIXTURE, "home"), dst)
    return dst


def session_home(home):
    return os.path.join(home, "home", ".junie", "sessions")


class JunieReader(unittest.TestCase):
    def test_0_model_switch_and_error_are_notes_in_order(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            r = t.junie(PROJECT, {})
            notes = [i["text"] for i in r["items"] if i["t"] == "note"]
            self.assertEqual(notes, ["Model switched to Junie Lite", "Error: Task was interrupted"])

    def test_1_user_thinking_tools_and_result_in_order(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            r = t.junie(PROJECT, {})
            kinds = [i["t"] for i in r["items"]]
            self.assertEqual(kinds[:6], ["user", "think", "tool", "tool", "text", "text"])
            self.assertEqual(r["items"][0]["text"], "first prompt")
            self.assertEqual(r["items"][1]["text"], "thinking text")
            tools = [i for i in r["items"] if i["t"] == "tool"]
            self.assertEqual(tools[0]["title"], "Read skill caveman")
            self.assertIn("caveman", tools[0]["input"])
            self.assertEqual(tools[1]["title"], "Edited ok.txt +1")
            self.assertEqual(tools[1]["diff"]["path"], "ok.txt")
            self.assertEqual(tools[1]["diff"]["new"], "ok")
            self.assertEqual(r["items"][4]["text"], "agent message")
            self.assertEqual(r["items"][5]["text"], "final reply\n\n### Changes\n\nthese belong to the result")

    def test_2_user_not_sent_is_not_shown(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            r = t.junie(PROJECT, {})
            self.assertNotIn("a prompt that never went out", [i.get("text") for i in r["items"]])

    def test_3_newest_session_for_the_project_wins(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            r = t.junie(PROJECT, {})
            self.assertEqual(r["title"], "Explicit title")
            texts = [i.get("text") for i in r["items"]]
            self.assertIn("first prompt", texts)
            self.assertNotIn("older prompt", texts)
            self.assertNotIn("other project prompt", texts)
            other = t.junie(OTHER, {})
            self.assertIn("other project prompt", [i.get("text") for i in other["items"]])

    def test_4_session_list_ref_when_kb_and_title(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            sess = t.list_sessions("junie", PROJECT)
            self.assertEqual([s["title"] for s in sess], ["Explicit title", "older task", "first user fallback"])
            self.assertEqual([s["when"] for s in sess], [3000, 2000, 1000])
            self.assertEqual(sess[0]["ref"], os.path.join(session_home(home), "session-2", "transcript.md"))
            self.assertEqual(sess[0]["kb"], os.path.getsize(sess[0]["ref"]) // 1024)
            self.assertTrue(all(s["ref"].endswith("/transcript.md") for s in sess))

    def test_5_junie_home_override_is_honoured(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            self.assertIsNotNone(t.junie(PROJECT, {}))
            empty = os.path.join(home, "empty")
            os.makedirs(empty)
            os.environ["JUNIE_HOME"] = empty
            self.assertIsNone(t.junie(PROJECT, {}))

    def test_6_truncated_last_section_and_bad_index_line(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            # The fixture's fourth index line is broken and is skipped without an exception.
            self.assertEqual(len(t.junie_sessions(PROJECT)), 3)
            tr = os.path.join(session_home(home), "session-2", "transcript.md")
            with open(tr, "a") as fh:
                fh.write("## User\nhalf written")  # a turn still being written, no trailing newline
            r = t.junie(PROJECT, {})
            self.assertIsNotNone(r)
            self.assertNotIn("half written", json.dumps(r, ensure_ascii=False))

    def test_7_cursor_returns_only_new_sections(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            first = t.junie(PROJECT, {})
            tr = os.path.join(session_home(home), "session-2", "transcript.md")
            with open(tr, "a") as fh:
                fh.write("\n## User\n\nappended prompt\n\n## Task result\n\nappended reply\n")
            second = t.junie(PROJECT, first["cur"])
            self.assertEqual([i["t"] for i in second["items"]], ["user", "text"])
            self.assertEqual(second["items"][0]["text"], "appended prompt")
            self.assertEqual(second["items"][1]["text"], "appended reply")

    def test_8_subagent_transcript_is_folded(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            r = t.junie(PROJECT, {})
            texts = [i.get("text") for i in r["items"]]
            self.assertIn("subagent prompt", texts)
            self.assertIn("subagent reply", texts)

    def test_9_launcher_cwd_matches_project_flag_sessions(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            launcher_cwd = "/home/user/agents/junie"
            # Both --project <dir> and --project=<dir>, plus relative paths, resolve cleanly.
            self.assertEqual(t.junie_project_from_argv(["junie", "--project", PROJECT], launcher_cwd), PROJECT)
            self.assertEqual(t.junie_project_from_argv(["/usr/bin/junie", f"--project={PROJECT}/"], launcher_cwd), PROJECT)
            self.assertEqual(t.junie_project_from_argv(["junie", "--project", "../../project"], launcher_cwd), PROJECT)
            self.assertIsNone(t.junie_project_from_argv(["python3", "--project", PROJECT], launcher_cwd))

            # Pane running in launcher_cwd with --project PROJECT finds PROJECT's sessions in chat and list.
            t._junie_proc_entries = lambda cwd, pids=None: [(launcher_cwd, ["junie", "--project", PROJECT])]
            sess = t.junie_sessions(launcher_cwd)
            self.assertEqual([s[2] for s in sess], ["Explicit title", "older task", "first user fallback"])
            chat = t.junie(launcher_cwd, {})
            self.assertIsNotNone(chat)
            self.assertEqual(chat["title"], "Explicit title")
            self.assertIn("first prompt", [i.get("text") for i in chat["items"]])
            listed = t.list_sessions("junie", launcher_cwd)
            self.assertEqual([s["title"] for s in listed], ["Explicit title", "older task", "first user fallback"])
            # An unrelated folder does not pick up another launcher's project.
            self.assertEqual(t.junie_sessions("/home/user/unrelated"), [])

    def test_live_project_wins_over_newer_launcher_history(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            t = load(home)
            # OTHER has a newer session, but the running pane selected PROJECT.
            t.pane_procs = lambda pane: ([], {42})
            t._junie_proc_entries = lambda cwd, pids=None: [(OTHER, ["junie", "--project", PROJECT])]
            self.assertEqual(t.live_session("junie", OTHER, "pane", "")["sid"], "session-2")
            self.assertEqual(t.junie(OTHER, {})["title"], "Explicit title")
            self.assertEqual([s["title"] for s in t.list_sessions("junie", OTHER)],
                             ["Explicit title", "older task", "first user fallback"])

    def test_idle_launcher_remembers_last_project(self):
        with tempfile.TemporaryDirectory() as home:
            copy_fixture(home)
            os.environ["JUNIE_HOME"] = os.path.join(home, "home", ".junie")
            launcher_cwd = "/home/user/agents/junie"

            # First invocation observes a live --project run in launcher_cwd.
            t = load(home)
            t._junie_proc_entries = lambda cwd, pids=None: [(launcher_cwd, ["junie", "--project", PROJECT])]
            self.assertEqual(t.junie(launcher_cwd, {})["title"], "Explicit title")

            # Next invocation starts fresh with no live junie process (idle pane).
            t2 = load(home)
            t2.pane_procs = lambda pane: ([], set())
            self.assertEqual([s[2] for s in t2.junie_sessions(launcher_cwd)],
                             ["Explicit title", "older task", "first user fallback"])
            self.assertEqual(t2.junie(launcher_cwd, {})["title"], "Explicit title")
            self.assertEqual([s["title"] for s in t2.list_sessions("junie", launcher_cwd)],
                             ["Explicit title", "older task", "first user fallback"])
            self.assertEqual(t2.live_session("junie", launcher_cwd, "pane", "")["sid"], "session-2")
            self.assertEqual(t2.junie_sessions("/home/user/unrelated"), [])

            # A live junie without --project clears any remembered --project for that cwd.
            t3 = load(home)
            t3._junie_proc_entries = lambda cwd, pids=None: [(OTHER, ["junie", "--project", PROJECT])]
            self.assertEqual(t3.junie(OTHER, {})["title"], "Explicit title")
            t3._junie_proc_entries = lambda cwd, pids=None: [(OTHER, ["junie"])]
            self.assertIn("other project prompt", [i.get("text") for i in t3.junie(OTHER, {})["items"]])
            t4 = load(home)
            self.assertIn("other project prompt", [i.get("text") for i in t4.junie(OTHER, {})["items"]])

    def test_first_user_title_stops_at_the_first_prompt(self):
        import builtins
        with tempfile.TemporaryDirectory() as home:
            t = load(home)
            path = os.path.join(home, "transcript.md")
            with open(path, "w") as fh:
                fh.write("## User\n\nHello title\n")
                fh.write("padding line\n" * 200000)
            real_open = builtins.open
            taken = [0]

            class CountingReader:
                def __init__(self, fh):
                    self._fh = fh
                def __enter__(self):
                    return self
                def __exit__(self, *args):
                    return self._fh.__exit__(*args)
                def __iter__(self):
                    return self
                def __next__(self):
                    line = next(self._fh)
                    taken[0] += len(line.encode())
                    return line
                def read(self):
                    data = self._fh.read()
                    taken[0] += len(data.encode())
                    return data

            def counting(pathname, *args, **kwargs):
                fh = real_open(pathname, *args, **kwargs)
                if os.path.realpath(pathname) == os.path.realpath(path):
                    return CountingReader(fh)
                return fh

            builtins.open = counting
            try:
                title = t.junie_first_user(path)
            finally:
                builtins.open = real_open
            self.assertEqual(title, "Hello title")
            self.assertLess(taken[0], 10000)


if __name__ == "__main__":
    unittest.main()
