"""OpenCode 2.4.3 keeps an assistant reply's text and tool calls in session_part, not in the message (2.2.13)."""

from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from test_kiro_reader import load


QUESTION = {"questions": [{
    "question": "The release check found 3 stale branches on the build server. What should I do next?",
    "header": "Next step",
    "options": [
        {"label": "Stop and report (Recommended)", "description": "Leave everything as it is and write a short report of what was found."},
        {"label": "Clean them up", "description": "Delete the 3 stale branches after making a backup tag for each one."},
    ],
}]}
ANSWER = ('User has answered your questions: "The release check found 3 stale branches on the build server. '
          'What should I do next?"="Clean them up". You can now continue with the user\'s answers in mind.')


class OpenCodeSessionParts(unittest.TestCase):
    cwd = "/fixture"
    sid = "ses_fixture"

    def setUp(self):
        home = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(patch.dict(os.environ))
        self.reader = load(home)
        db = Path(home, ".local/share/opencode/opencode.db")
        db.parent.mkdir(parents=True)
        self.c = self.enterContext(closing(sqlite3.connect(db)))
        # The 2.4.3 tables the reader reads, with the columns it uses (as OpenCode 2.4.3 has them).
        self.c.executescript("""
            CREATE TABLE session_v2 (id TEXT, title TEXT, directory TEXT, parent_id TEXT, time_archived INTEGER, time_updated INTEGER);
            CREATE TABLE session_message (id TEXT, session_id TEXT, type TEXT, seq INTEGER, data TEXT, time_created INTEGER);
            CREATE TABLE session_part (message_id TEXT, session_id TEXT, ordinal INTEGER, type TEXT, call_id TEXT,
                time_created INTEGER, time_updated INTEGER, data TEXT);
        """)
        self.c.execute("INSERT INTO session_v2 VALUES (?, 'Fixture', ?, NULL, NULL, 1)", (self.sid, self.cwd))
        rows = [
            ("m1", "user", 1, {"text": "Ask me which way to go."}),
            ("m2", "assistant", 2, {"content": [], "finish": "tool-calls"}),
            ("m3", "assistant", 3, {"content": [], "finish": "stop"}),
        ]
        for mid, typ, seq, data in rows:
            self.c.execute("INSERT INTO session_message VALUES (?, ?, ?, ?, ?, ?)", (mid, self.sid, typ, seq, json.dumps(data), seq))

    def part(self, mid, ordinal, data):
        self.c.execute("INSERT INTO session_part VALUES (?, ?, ?, ?, NULL, 0, 0, ?)",
                       (mid, self.sid, ordinal, data["type"], json.dumps(data)))
        self.c.commit()

    def items(self):
        self.reader.PIN.clear()
        self.reader.LIVE.clear()
        return self.reader.opencode(self.cwd, {})["items"]

    def test_open_question_tool_is_read_from_session_part(self):
        self.part("m2", 0, {"type": "tool", "id": "call_q", "name": "question", "state": {"status": "running", "input": QUESTION}})
        tools = [i for i in self.items() if i["t"] == "tool"]
        self.assertEqual(["question"], [t["name"] for t in tools])
        self.assertEqual(QUESTION, json.loads(tools[0]["input"]))
        self.assertEqual("run", tools[0]["state"])

    def test_answered_question_and_reply_text_keep_their_order(self):
        self.part("m2", 0, {"type": "tool", "id": "call_q", "name": "question",
                            "state": {"status": "completed", "input": QUESTION, "content": [{"type": "text", "text": ANSWER}]}})
        self.part("m3", 0, {"type": "reasoning", "text": "The user chose to clean up."})
        self.part("m3", 1, {"type": "text", "text": "You chose Clean them up."})
        items = self.items()
        self.assertEqual(["user", "tool", "think", "text"], [i["t"] for i in items])
        self.assertIn('"="Clean them up"', items[1]["out"])
        self.assertEqual("You chose Clean them up.", items[3]["text"])

    def test_older_store_without_session_part_still_reads(self):
        self.c.execute("DROP TABLE session_part")
        self.c.execute("UPDATE session_message SET data = ? WHERE id = 'm3'",
                       (json.dumps({"content": [{"type": "text", "text": "Older layout reply."}]}),))
        self.c.commit()
        self.assertEqual(["user", "text"], [i["t"] for i in self.items()])


if __name__ == "__main__":
    unittest.main()
