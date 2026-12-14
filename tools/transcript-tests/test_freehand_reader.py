"""The Freehand reader in app/src/main/assets/transcript.py, on a session store laid out the way
Freehand 0.1.5 writes it: $FREEHAND_HOME/sessions/<sid>/session.json and log/journal.jsonl, with a
running turn holding an exclusive flock on <sid>/.state/session.lock. Records are synthetic, in the
shape of a live session (field names checked 2026-12-10). Run: python3 -I tools/transcript-tests/test_freehand_reader.py"""
import errno
import fcntl
import json
import os
import shutil
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_kiro_reader import load  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURE = os.path.join(HERE, "fixtures", "freehand", "sessions", "20261210-143005-a1b2c3")
CWD = "/home/user/projects/widget"


def write_json(path, obj):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as fh:
        json.dump(obj, fh)


def write_text(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as fh:
        fh.write(text)


def session(home, sid, cwd, events, title=None):
    """A Freehand session dir under <home>/sessions/<sid>, with one journal event per line."""
    d = os.path.join(home, "sessions", sid)
    info = {"id": sid, "cwd": cwd, "project": cwd, "created": "2026-12-10T14:30:05-0500", "interactive": True}
    if title is not None:
        info["title"] = title
    write_json(os.path.join(d, "session.json"), info)
    os.makedirs(os.path.join(d, "log"), exist_ok=True)
    with open(os.path.join(d, "log", "journal.jsonl"), "w") as fh:
        for e in events:
            fh.write(json.dumps(e) + "\n")
    return d


def copy_fixture(home, sid, cwd=None, title=None):
    """The committed fixture session, copied under <home>/sessions/<sid>."""
    d = os.path.join(home, "sessions", sid)
    shutil.copytree(FIXTURE, d)
    with open(os.path.join(d, "session.json")) as fh:
        info = json.load(fh)
    if cwd is not None:
        info["cwd"] = cwd
        info["project"] = cwd
    if title is not None:
        info["title"] = title
    write_json(os.path.join(d, "session.json"), info)
    return d


def ev(ts, kind, **fields):
    return {"ts": float(ts), "turn": 1, "kind": kind, **fields}


class FreehandReader(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.TemporaryDirectory()
        self.addCleanup(self.home.cleanup)
        # The shared transcript loader sets HOME as well as the fixture's own override.
        for key in ("HOME", "FREEHAND_HOME"):
            if key in os.environ:
                self.addCleanup(os.environ.__setitem__, key, os.environ[key])
            else:
                self.addCleanup(os.environ.pop, key, None)
        os.environ["FREEHAND_HOME"] = os.path.join(self.home.name, "fh")
        os.makedirs(os.environ["FREEHAND_HOME"])

    def fh(self):
        return os.environ["FREEHAND_HOME"]

    def test_reads_prompt_reasoning_tools_results_and_finish(self):
        copy_fixture(self.fh(), "20261210-143005-a1b2c3")
        t = load(self.home.name)
        r = t.freehand(CWD, {})
        self.assertEqual([i["t"] for i in r["items"]], ["user", "think", "text", "tool", "result", "note"])
        self.assertEqual(r["items"][0]["text"], "List the files in the project")
        self.assertEqual(r["items"][1]["text"], "I will run ls.")
        self.assertEqual(r["items"][2]["text"], "Running ls.")
        self.assertEqual(r["items"][3]["title"], "$ ls -la")
        self.assertEqual(r["items"][3]["kind"], "shell")
        res = r["items"][4]
        self.assertEqual(res["ref"], r["items"][3]["id"])
        self.assertFalse(res["err"])
        self.assertIn("README.md", res["out"])
        self.assertNotIn("$ ls -la", res["out"])
        self.assertEqual(r["items"][5]["text"], "Listed the two files.")
        self.assertEqual(r["title"], "Widget plan")
        self.assertEqual(r["items"][0]["ts"], 1800000001000)
        # The next read from the cursor has nothing new.
        self.assertEqual(t.freehand(CWD, r["cur"])["items"], [])

    def test_output_stays_in_the_session_output_directory(self):
        d = session(self.fh(), "example", CWD, [])
        journal = os.path.join(d, "log", "journal.jsonl")
        t = load(self.home.name)
        inside = os.path.join(d, "log", "outputs", "one.txt")
        outside = os.path.join(d, "other.txt")
        write_text(inside, "$ command\nresult")
        write_text(outside, "unrelated fixture")
        os.symlink(outside, inside + ".link")
        for name in (inside, "log/outputs/one.txt"):
            self.assertEqual(t.freehand_output(journal, {"output": name}), "result")
        for name in (outside, "log/outputs/../../other.txt", inside + ".link"):
            with self.subTest(name=name):
                self.assertEqual(t.freehand_output(journal, {"output": name}), "")

    def test_output_closes_descriptor_when_fdopen_fails(self):
        d = session(self.fh(), "example", CWD, [])
        journal = os.path.join(d, "log", "journal.jsonl")
        inside = os.path.join(d, "log", "outputs", "one.txt")
        write_text(inside, "result")
        t = load(self.home.name)
        with mock.patch.object(os, "fdopen", side_effect=OSError("cannot wrap descriptor")) as fdopen:
            self.assertEqual(t.freehand_output(journal, {"output": inside}), "")
        fdopen.assert_called_once()
        with self.assertRaises(OSError) as error:
            os.fstat(fdopen.call_args.args[0])
        self.assertEqual(error.exception.errno, errno.EBADF)

    def test_output_read_is_bounded(self):
        d = session(self.fh(), "example", CWD, [])
        journal = os.path.join(d, "log", "journal.jsonl")
        t = load(self.home.name)
        inside = os.path.join(d, "log", "outputs", "large.txt")
        write_text(inside, "x" * (t.OUT_CHARS * 4))
        self.assertLessEqual(len(t.freehand_output(journal, {"output": inside})), t.OUT_CHARS + 512)

    def test_reset_never_pairs_a_result_with_the_previous_session(self):
        d = session(self.fh(), "old", CWD, [ev(1, "tool_call", tool="shell", args={})])
        t = load(self.home.name)
        cur = t.freehand(CWD, {})["cur"]
        self.assertTrue(cur["ftool"])
        os.utime(os.path.join(d, "log", "journal.jsonl"), (1, 1))
        session(self.fh(), "new", CWD, [ev(2, "tool_result")])
        new = t.freehand(CWD, cur)
        self.assertTrue(new["reset"])
        self.assertIsNone(new["items"][0]["ref"])

    def test_context_only_user_events_are_not_shown(self):
        session(self.fh(), "s1", CWD, [
            ev(1, "user", text="<context>project notes</context>", context_only=True),
            ev(2, "user", text="Real prompt"),
        ])
        t = load(self.home.name)
        r = t.freehand(CWD, {})
        self.assertEqual([i["t"] for i in r["items"]], ["user"])
        self.assertEqual(r["items"][0]["text"], "Real prompt")

    def test_the_newer_session_for_the_folder_wins_and_other_folders_are_ignored(self):
        old = session(self.fh(), "old", CWD, [ev(1, "user", text="older")])
        new = session(self.fh(), "new", CWD, [ev(2, "user", text="newer")])
        session(self.fh(), "elsewhere", "/home/user/projects/other", [ev(3, "user", text="other")])
        os.utime(os.path.join(old, "log", "journal.jsonl"), (1_700_000_000, 1_700_000_000))
        os.utime(os.path.join(new, "log", "journal.jsonl"), (1_800_000_000, 1_800_000_000))
        t = load(self.home.name)
        self.assertEqual(t.freehand(CWD, {})["items"][0]["text"], "newer")
        self.assertEqual(len(t.list_sessions("freehand", CWD)), 2)
        self.assertEqual(t.freehand("/home/user/projects/other", {})["items"][0]["text"], "other")

    def test_a_session_whose_lock_is_held_wins(self):
        live = session(self.fh(), "live", CWD, [ev(1, "user", text="live one")])
        idle = session(self.fh(), "idle", CWD, [ev(2, "user", text="idle one")])
        os.utime(os.path.join(live, "log", "journal.jsonl"), (1_700_000_000, 1_700_000_000))
        os.utime(os.path.join(idle, "log", "journal.jsonl"), (1_800_000_000, 1_800_000_000))
        lock = os.path.join(live, ".state", "session.lock")
        write_text(lock, "")
        with open(lock) as fh:
            fcntl.flock(fh, fcntl.LOCK_EX)
            t = load(self.home.name)
            self.assertEqual(t.freehand(CWD, {})["items"][0]["text"], "live one")

    def test_lock_probe_never_creates_a_missing_lock(self):
        d = session(self.fh(), "idle", CWD, [])
        journal = os.path.join(d, "log", "journal.jsonl")
        lock = os.path.join(d, ".state", "session.lock")
        os.makedirs(os.path.dirname(lock))
        t = load(self.home.name)
        # The file disappeared between the directory check and the read.
        with mock.patch.object(t.os.path, "exists", return_value=True):
            self.assertFalse(t.freehand_live(journal))
        self.assertFalse(os.path.exists(lock))

    def test_fixture_restores_both_home_overrides(self):
        before = (os.environ["HOME"], self.fh())
        nested = FreehandReader("test_freehand_home_override_is_honoured")
        result = nested.run()
        self.assertTrue(result.wasSuccessful())
        self.assertEqual(before, (os.environ["HOME"], self.fh()))

    def test_session_list_gives_ref_when_kb_and_title(self):
        copy_fixture(self.fh(), "titled")
        session(self.fh(), "untitled", CWD, [ev(5, "user", text="First thing said")])
        t = load(self.home.name)
        rows = t.list_sessions("freehand", CWD)
        self.assertEqual(len(rows), 2)
        by = {r["ref"].split(os.sep)[-3]: r for r in rows}
        self.assertEqual(by["titled"]["title"], "Widget plan")
        self.assertEqual(by["untitled"]["title"], "First thing said")
        self.assertTrue(by["titled"]["ref"].endswith(os.path.join("log", "journal.jsonl")))
        self.assertGreater(by["titled"]["when"], 0)
        self.assertGreaterEqual(by["titled"]["kb"], 0)

    def test_freehand_home_override_is_honoured(self):
        alt = os.path.join(self.home.name, "alt")
        session(alt, "s1", CWD, [ev(1, "user", text="from the override")])
        os.environ["FREEHAND_HOME"] = alt
        t = load(self.home.name)
        self.assertEqual(t.freehand(CWD, {})["items"][0]["text"], "from the override")
        # The default ~/.freehand is not read once FREEHAND_HOME is set.
        os.environ["FREEHAND_HOME"] = os.path.join(self.home.name, "empty")
        self.assertIsNone(t.freehand(CWD, {}))

    def test_a_truncated_last_line_is_skipped(self):
        d = copy_fixture(self.fh(), "s1")
        with open(os.path.join(d, "log", "journal.jsonl"), "a") as fh:
            fh.write('{"ts": 9.0, "kind": "user", "text": "half a line')
        t = load(self.home.name)
        r = t.freehand(CWD, {})
        self.assertEqual([i["t"] for i in r["items"]], ["user", "think", "text", "tool", "result", "note"])

    def test_cursor_returns_only_new_events(self):
        d = copy_fixture(self.fh(), "s1")
        t = load(self.home.name)
        r = t.freehand(CWD, {})
        with open(os.path.join(d, "log", "journal.jsonl"), "a") as fh:
            fh.write(json.dumps(ev(1800000010, "user", text="One more")) + "\n")
        r2 = t.freehand(CWD, r["cur"])
        self.assertFalse(r2["reset"])
        self.assertEqual([i["t"] for i in r2["items"]], ["user"])
        self.assertEqual(r2["items"][0]["text"], "One more")


if __name__ == "__main__":
    unittest.main()
