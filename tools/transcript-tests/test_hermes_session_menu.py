"""The title-bar Hermes picker uses recent, resumable SQLite metadata."""
from contextlib import closing
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from test_kiro_reader import load


class HermesSessionMenu(unittest.TestCase):
    def test_each_read_uses_visible_sessions_in_the_pane_workspace(self):
        with tempfile.TemporaryDirectory() as home, patch.dict("os.environ"):
            reader = load(home)
            db = Path(home, ".hermes/state.db")
            db.parent.mkdir()
            with closing(sqlite3.connect(db)) as writer:
                writer.execute(
                    "create table sessions (id text, title text, source text, cwd text, "
                    "last_activity_at integer, started_at integer, message_count integer, "
                    "hidden integer, archived integer)"
                )
                rows = [
                    ("first", "First", "cli", "/work", 5, 1, 2, 0, 0),
                    ("hidden", "Hidden", "cli", "/work", 6, 1, 2, 1, 0),
                    ("archive", "Archived", "cli", "/work", 7, 1, 2, 0, 1),
                    ("chat", "Gateway chat", "telegram", "/work", 8, 1, 2, 0, 0),
                    ("other", "Other workspace", "cli", "/elsewhere", 9, 1, 2, 0, 0),
                ]
                writer.executemany("insert into sessions values (?, ?, ?, ?, ?, ?, ?, ?, ?)", rows)
                writer.commit()
                self.assertEqual(["first"], [item["ref"] for item in reader.list_sessions("hermes", "/work")])
                writer.execute("delete from sessions where id = 'first'")
                writer.execute(
                    "insert into sessions values ('next', 'Next', 'tui', '/work', 10, 1, 2, 0, 0)"
                )
                writer.commit()
                self.assertEqual(["next"], [item["ref"] for item in reader.list_sessions("hermes", "/work")])

    def test_terminal_list_skips_sessions_with_no_folder(self):
        with tempfile.TemporaryDirectory() as home, patch.dict("os.environ"):
            reader = load(home)
            db = Path(home, ".hermes/state.db")
            db.parent.mkdir()
            with closing(sqlite3.connect(db)) as writer:
                writer.execute(
                    "create table sessions (id text, title text, source text, cwd text, "
                    "last_activity_at integer, started_at integer, message_count integer, "
                    "hidden integer, archived integer)"
                )
                writer.execute(
                    "create table messages (id integer, session_id text, role text, content text, "
                    "tool_calls text, tool_call_id text, reasoning text, display_kind text, "
                    "timestamp real, active integer)"
                )
                writer.executemany(
                    "insert into sessions values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    [
                        ("folder", "In the folder", "cli", "/work", 5, 1, 1, 0, 0),
                        ("loose", "No folder", "cli", None, 9, 1, 1, 0, 0),
                    ],
                )
                writer.execute(
                    "insert into messages values (1, 'loose', 'user', 'hello', null, null, null, null, 1, 1)"
                )
                writer.commit()
            listed = [item["ref"] for item in reader.list_sessions("hermes", "/work")]
            self.assertEqual(["folder"], listed)
            # The open chat may still fall back to a folder-less session when the folder has none.
            only_loose = reader.hermes("/empty", {})
            self.assertEqual("loose", only_loose["cur"]["sid"])

    def test_missing_archived_column_still_lists_sessions(self):
        with tempfile.TemporaryDirectory() as home, patch.dict("os.environ"):
            reader = load(home)
            db = Path(home, ".hermes/state.db")
            db.parent.mkdir()
            with closing(sqlite3.connect(db)) as writer:
                writer.execute(
                    "create table sessions (id text, title text, source text, cwd text, "
                    "last_activity_at integer, started_at integer, message_count integer, hidden integer)"
                )
                writer.execute(
                    "create table messages (id integer, session_id text, role text, content text, "
                    "tool_calls text, tool_call_id text, reasoning text, display_kind text, "
                    "timestamp real, active integer)"
                )
                writer.execute(
                    "insert into sessions values ('kept', 'Kept', 'cli', '/work', 5, 1, 1, 0)"
                )
                writer.execute(
                    "insert into messages values (1, 'kept', 'user', 'hello', null, null, null, null, 1, 1)"
                )
                writer.commit()
            self.assertEqual(["kept"], [item["ref"] for item in reader.list_sessions("hermes", "/work")])
            opened = reader.hermes("/work", {})
            self.assertEqual("kept", opened["cur"]["sid"])
            self.assertEqual("Kept", opened["title"])


if __name__ == "__main__":
    unittest.main()
