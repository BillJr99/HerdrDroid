"""Antigravity CLI chat (2.2.13): conversations/<id>.db steps (protobuf) read as chat items. Synthetic data only."""

from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from test_kiro_reader import load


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
        self.enterContext(patch.dict(os.environ))
        self.reader = load(home)
        root = Path(home, ".gemini", "antigravity-cli")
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
        self.assertEqual(str(self.db), self.reader.agy_conversation("/not/this/folder"))
        self.reader.LIVE.clear()
        self.assertIsNone(self.reader.agy_conversation("/not/this/folder"))

    def test_only_the_approved_files_are_opened(self):
        opened = []
        real = self.reader.ro

        def spy(path):
            opened.append(os.path.relpath(path, self.reader.HOME))
            return real(path)

        with patch.object(self.reader, "ro", side_effect=spy):
            self.read()
        allowed = {os.path.join(".gemini", "antigravity-cli", "conversation_summaries.db"),
                   os.path.join(".gemini", "antigravity-cli", "conversations", CID + ".db")}
        self.assertTrue(opened)
        self.assertTrue(set(opened) <= allowed, opened)

    def test_a_damaged_step_is_skipped_not_fatal(self):
        with closing(sqlite3.connect(self.db)) as c:
            c.execute("INSERT INTO steps VALUES (6, 15, 3, ?, ?)", (b"\xff", b"\x0a\xff\xff"))
            c.commit()
        self.assertEqual(7, len(self.read()["items"]))


if __name__ == "__main__":
    unittest.main()
