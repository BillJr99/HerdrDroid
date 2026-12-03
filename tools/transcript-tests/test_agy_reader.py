"""Antigravity CLI chat (2.2.13): conversations/<id>.db steps (protobuf) read as chat items. Synthetic data only."""

from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
import unittest
from unittest.mock import patch

from test_kiro_reader import load

# One audit hook for the whole run (hooks can't be removed); each test adds and removes its own listener.
HOOKS = []
sys.addaudithook(lambda event, args: [h(event, args) for h in list(HOOKS)])


def varint(n):
    out = bytearray()
    while True:
        b = n & 0x7f
        n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def field(num, value):
    """One protobuf field: an int as a varint, bytes/str as length-delimited."""
    if isinstance(value, int):
        return varint(num << 3) + varint(value)
    data = value.encode() if isinstance(value, str) else value
    return varint(num << 3 | 2) + varint(len(data)) + data


def msg(*fields):
    return b"".join(field(n, v) for n, v in fields)


CID = "11111111-2222-3333-4444-555555555555"
QUESTION = "The release check found 3 stale branches on the build server. What should I do next?"
OPTIONS = ["Stop and report (Recommended) \u2014 Leave everything as it is.", "Clean them up \u2014 Tag each one, then delete it."]
ARGS = json.dumps({"questions": [{"is_multi_select": False, "options": OPTIONS, "question": QUESTION}]})


def meta(seconds):
    return msg((1, msg((1, seconds), (2, 5))))


STEPS = [
    (0, 14, meta(1000), msg((1, 14), (19, msg((2, "Ask me which way to go."))))),
    (1, 15, meta(1001), msg((1, 15), (20, msg((3, "Thinking about the choices."), (7, msg((1, "call_1"), (2, "ask_question"), (3, ARGS))))))),
    (2, 132, meta(1010), msg((1, 132), (5, msg((4, msg((1, "call_1"), (2, "ask_question"), (3, ARGS))))),
                             (140, msg((2, msg((1, "Created At: x\nCompleted At: y\nA1: Clean them up \u2014 Tag each one, then delete it."))))))),
    (3, 15, meta(1020), msg((1, 15), (20, msg((1, "You chose Clean them up."))))),
    (4, 15, meta(1030), msg((1, 15), (20, msg((7, msg((1, "call_2"), (2, "run_command"), (3, json.dumps({"command": "git branch --list"})))))))),
    (5, 132, meta(1031), msg((1, 132), (5, msg((4, msg((1, "call_2"), (2, "run_command"))))), (140, msg((2, msg((1, "main\nfeature"))))))),
]


class AgyReader(unittest.TestCase):
    cwd = "/fixture/work"

    def setUp(self):
        home = self.enterContext(tempfile.TemporaryDirectory())
        self.home = os.path.realpath(home)
        self.enterContext(patch.dict(os.environ))
        self.reader = load(self.home)
        root = Path(self.home, ".gemini", "antigravity-cli")
        self.root = root
        (root / "conversations").mkdir(parents=True)
        with closing(sqlite3.connect(root / "conversation_summaries.db")) as c:
            c.execute("CREATE TABLE conversation_summaries (conversation_id TEXT, title TEXT, workspace_uris TEXT, last_modified_time TEXT)")
            c.execute("INSERT INTO conversation_summaries VALUES (?, 'Fixture', ?, '2026-01-01')", (CID, json.dumps(["file://" + self.cwd])))
            c.execute("INSERT INTO conversation_summaries VALUES ('other-id', 'Other', ?, '2026-01-02')", (json.dumps(["file:///elsewhere"]),))
            c.commit()
        self.db = root / "conversations" / (CID + ".db")
        with closing(sqlite3.connect(self.db)) as c:
            c.execute("CREATE TABLE steps (idx INTEGER, step_type INTEGER, status INTEGER, metadata BLOB, step_payload BLOB)")
            c.executemany("INSERT INTO steps VALUES (?, ?, 3, ?, ?)", STEPS)
            c.commit()

    def read(self, cur=None):
        self.reader.PIN.clear()
        self.reader.LIVE.clear()
        return self.reader.agy(self.cwd, cur or {})

    def test_conversation_reads_as_chat_items_in_order(self):
        items = self.read()["items"]
        self.assertEqual(["user", "think", "tool", "result", "text", "tool", "result"], [i["t"] for i in items])
        self.assertEqual("Ask me which way to go.", items[0]["text"])
        self.assertEqual("You chose Clean them up.", items[4]["text"])
        self.assertEqual(1000 * 1000, items[0]["ts"])
        self.assertEqual("call_2", items[6]["ref"])
        self.assertEqual("main\nfeature", items[6]["out"])

    def test_ask_question_becomes_an_ask_user_question_with_its_answer(self):
        items = self.read()["items"]
        call = items[2]
        self.assertEqual("AskUserQuestion", call["name"])
        q = json.loads(call["input"])["questions"][0]
        self.assertEqual(QUESTION, q["question"])
        self.assertEqual(["Stop and report (Recommended)", "Clean them up"], [o["label"] for o in q["options"]])
        self.assertEqual("Tag each one, then delete it.", q["options"][1]["description"])
        self.assertFalse(q["multiSelect"])
        self.assertEqual("call_1", items[3]["ref"])
        self.assertEqual('User has answered your questions: "%s"="Clean them up"' % QUESTION, items[3]["out"])

    def test_follow_up_read_returns_only_the_last_step_again_and_new_ones(self):
        first = self.read()
        again = self.read(first["cur"])
        self.assertFalse(again["reset"])
        # The last step is read again (agy updates a running step in place), nothing older.
        self.assertEqual(["result"], [i["t"] for i in again["items"]])
        with closing(sqlite3.connect(self.db)) as c:
            c.execute("INSERT INTO steps VALUES (6, 15, 3, ?, ?)", (meta(1040), msg((1, 15), (20, msg((1, "Done."))))))
            c.commit()
        self.assertEqual(["result", "text"], [i["t"] for i in self.read(again["cur"])["items"]])

    def test_herdr_session_id_names_the_conversation_and_a_foreign_folder_has_none(self):
        self.reader.LIVE.clear()
        self.reader.LIVE.update({"sid": CID, "how": "herdr"})
        self.assertEqual(CID, self.reader.agy_conversation("/not/this/folder"))
        self.reader.LIVE.clear()
        self.assertIsNone(self.reader.agy_conversation("/not/this/folder"))

    def opens(self, run):
        """Record source file opens, resolving dir_fd separately because Python's audit event omits it."""
        seen = []
        opened = os.open

        def track(path, flags, *args, dir_fd=None):
            if dir_fd is not None and not flags & os.O_DIRECTORY:
                parent = os.readlink("/proc/self/fd/%d" % dir_fd)
                self.assertEqual(os.O_RDONLY, flags & os.O_ACCMODE)
                self.assertFalse(flags & os.O_CREAT)
                seen.append(os.path.relpath(os.path.join(parent, path), self.home))
            return opened(path, flags, *args, dir_fd=dir_fd)

        def hook(event, args):
            if event in ("open", "sqlite3.connect", "os.open") and args and isinstance(args[0], (str, bytes, os.PathLike)):
                p = os.fsdecode(args[0])
                if p.startswith(self.home + os.sep):
                    seen.append(os.path.relpath(p, self.home))
        HOOKS.append(hook)
        try:
            with patch.object(os, "open", side_effect=track):
                result = run()
        finally:
            HOOKS.remove(hook)
        return result, seen

    def test_exactly_the_approved_files_are_opened(self):
        _, seen = self.opens(self.read)
        self.assertEqual({os.path.join(".gemini", "antigravity-cli", "conversation_summaries.db"),
                          os.path.join(".gemini", "antigravity-cli", "conversations", CID + ".db")}, set(seen))

    def test_a_path_pin_is_refused_without_opening_it(self):
        secret = Path(self.home, "elsewhere.db")
        with closing(sqlite3.connect(secret)) as c:
            c.execute("CREATE TABLE steps (idx INTEGER, step_type INTEGER, status INTEGER, metadata BLOB, step_payload BLOB)")
            c.commit()
        for pin in (str(secret), "../../elsewhere", "conversations/" + CID):
            self.reader.PIN.clear()
            self.reader.LIVE.clear()
            self.reader.PIN["pin"] = pin
            result, seen = self.opens(lambda: self.reader.agy(self.cwd, {}))
            self.assertIsNone(result, pin)
            self.assertEqual([], seen, pin)
        # A pin that is a conversation id reads that conversation.
        self.reader.PIN.clear()
        self.reader.PIN["pin_sid"] = CID
        self.assertEqual(7, len(self.reader.agy(self.cwd, {})["items"]))

    def test_a_linked_conversation_or_store_is_refused_without_opening_its_target(self):
        target = Path(self.home, "outside.db")
        os.replace(self.db, target)
        os.symlink(target, self.db)
        self.reader.LIVE.clear()
        self.reader.LIVE.update({"sid": CID, "how": "herdr"})
        result, seen = self.opens(lambda: self.reader.agy(self.cwd, {}))
        self.assertIsNone(result)
        self.assertNotIn("outside.db", seen)
        self.assertNotIn(os.path.join(".gemini", "antigravity-cli", "conversations", CID + ".db"), seen)
        os.unlink(self.db)
        os.replace(target, self.db)
        # The conversations folder itself a link to a folder outside the store.
        moved = Path(self.home, "convs")
        os.replace(self.root / "conversations", moved)
        os.symlink(moved, self.root / "conversations")
        result, seen = self.opens(lambda: self.reader.agy(self.cwd, {}))
        self.assertIsNone(result)
        self.assertFalse(any(p.startswith("convs") for p in seen), seen)
        # The whole store a link (an ancestor): nothing is opened.
        os.unlink(self.root / "conversations")
        os.replace(moved, self.root / "conversations")
        real = Path(self.home, "real-store")
        os.replace(self.root, real)
        os.symlink(real, self.root)
        result, seen = self.opens(lambda: self.reader.agy(self.cwd, {}))
        self.assertIsNone(result)
        self.assertEqual([], seen)

    def test_a_file_replaced_between_check_and_open_is_not_read(self):
        """The file passes every check, then is replaced (another inode) just before the copy opens it: not read."""
        swapped = Path(self.home, "swapped.db")
        with closing(sqlite3.connect(swapped)) as c:
            c.execute("CREATE TABLE steps (idx INTEGER, step_type INTEGER, status INTEGER, metadata BLOB, step_payload BLOB)")
            c.execute("INSERT INTO steps VALUES (0, 14, 3, ?, ?)", (meta(1), msg((1, 14), (19, msg((2, "NOT THIS"))))))
            c.commit()
        real_stat = os.stat
        done = []

        def stat_then_swap(p, *a, **k):
            st = real_stat(p, *a, **k)
            if p == self.db.name and k.get("dir_fd") is not None and not done:
                done.append(1)
                os.replace(swapped, self.db)
            return st
        self.reader.LIVE.clear()
        self.reader.LIVE.update({"sid": CID, "how": "herdr"})
        db = self.reader.AgyDb("conversations/%s.db" % CID)
        with patch.object(os, "stat", side_effect=stat_then_swap):
            with db as c:
                self.assertIsNone(c)
        self.assertTrue(done)
        # The replacement is now in place; an ordinary read takes it as the file it is, with its own text.
        self.assertEqual(["NOT THIS"], [i["text"] for i in self.read()["items"] if i["t"] == "user"])

    def test_replaced_store_ancestor_does_not_redirect_snapshot(self):
        original = self.root.with_name("original-store")
        outside = Path(self.home, "outside")
        (outside / "conversations").mkdir(parents=True)
        with closing(sqlite3.connect(outside / "conversations" / self.db.name)) as c:
            c.execute("CREATE TABLE outside_marker (x)")
        real_open = os.open
        swapped = []

        def swap_then_open(path, flags, *args, dir_fd=None):
            if path == "conversations" and not swapped:
                self.assertIsNotNone(dir_fd)
                self.root.rename(original)
                self.root.symlink_to(outside, target_is_directory=True)
                swapped.append(True)
            return real_open(path, flags, *args, dir_fd=dir_fd)

        with patch.object(os, "open", side_effect=swap_then_open):
            with self.reader.AgyDb("conversations/" + self.db.name) as c:
                self.assertEqual(len(STEPS), c.execute("SELECT count(*) FROM steps").fetchone()[0])
        self.assertTrue(swapped)

    def test_failed_snapshot_does_not_leave_transcript_files(self):
        scratch = Path(self.home, "snapshots")
        scratch.mkdir()
        for owner, name, error in ((self.reader, "agy_copy", OSError),
                                   (sqlite3, "connect", sqlite3.OperationalError)):
            with self.subTest(name=name), patch.object(tempfile, "tempdir", str(scratch)):
                with patch.object(owner, name, side_effect=error("fixture failure")):
                    with self.assertRaises(error):
                        with self.reader.AgyDb("conversations/" + self.db.name):
                            self.fail("snapshot should not open")
                self.assertEqual([], list(scratch.iterdir()))

    def test_a_write_ahead_log_beside_the_database_is_read_and_left_untouched(self):
        wal_db = self.root / "conversations" / (CID + ".db")
        os.unlink(wal_db)
        w = sqlite3.connect(wal_db)
        w.execute("PRAGMA journal_mode=WAL")
        w.execute("PRAGMA wal_autocheckpoint=0")
        w.execute("CREATE TABLE steps (idx INTEGER, step_type INTEGER, status INTEGER, metadata BLOB, step_payload BLOB)")
        w.executemany("INSERT INTO steps VALUES (?, ?, 3, ?, ?)", STEPS)
        w.commit()
        # The steps live only in the log while agy (this connection) keeps it open.
        self.assertGreater(os.path.getsize(str(wal_db) + "-wal"), 0)
        before = {n: (os.stat(self.root / "conversations" / n).st_size, os.stat(self.root / "conversations" / n).st_mtime_ns)
                  for n in os.listdir(self.root / "conversations")}
        try:
            result, seen = self.opens(self.read)
            self.assertEqual(7, len(result["items"]))
            self.assertEqual({os.path.join(".gemini", "antigravity-cli", "conversation_summaries.db"),
                              os.path.join(".gemini", "antigravity-cli", "conversations", CID + ".db"),
                              os.path.join(".gemini", "antigravity-cli", "conversations", CID + ".db-wal")}, set(seen))
            after = {n: (os.stat(self.root / "conversations" / n).st_size, os.stat(self.root / "conversations" / n).st_mtime_ns)
                     for n in os.listdir(self.root / "conversations")}
            self.assertEqual(before, after)
        finally:
            w.close()

    def test_a_damaged_step_is_skipped_not_fatal(self):
        with closing(sqlite3.connect(self.db)) as c:
            c.execute("INSERT INTO steps VALUES (6, 15, 3, ?, ?)", (b"\xff", b"\x0a\xff\xff"))
            c.commit()
        self.assertEqual(7, len(self.read()["items"]))


if __name__ == "__main__":
    unittest.main()
