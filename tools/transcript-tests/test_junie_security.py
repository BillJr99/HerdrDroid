"""Security tests for the Junie reader in app/src/main/assets/transcript.py.

L1: a sessionId with a path separator or ".." must not escape the sessions folder.
L2: folded Junie subagent items must be redacted like Claude's.

Synthetic fixtures only. Run: python3 -I -m pytest tools/transcript-tests/test_junie_security.py -q
"""
import json
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_kiro_reader import load as load_reader  # noqa: E402

PROJECT = "/home/user/project"
ESCAPED_SECRET = "ESCAPED_SECRET_9d1f"
SUBAGENT_SECRET = "sk-ant-" + "x" * 20


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as fh:
        fh.write(text)


class JunieSecurity(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.home, True)
        os.environ["HOME"] = self.home
        os.environ["JUNIE_HOME"] = os.path.join(self.home, ".junie")

    def _index(self, rows):
        write(os.path.join(self.home, ".junie", "sessions", "index.jsonl"),
              "".join(json.dumps(r) + "\n" for r in rows))

    def _valid_session(self, sid="session-ok", updated=1000):
        write(os.path.join(self.home, ".junie", "sessions", sid, "transcript.md"),
              "# Session transcript\n\n## User\n\nvalid prompt\n")
        write(os.path.join(self.home, ".junie", "sessions", sid, "subagents", "agent-1-transcript.md"),
              "# Subagent transcript: researcher\n\n## Task result\n\nsubagent reply with %s\n" % SUBAGENT_SECRET)

    def test_unsafe_session_id_does_not_escape_the_sessions_folder(self):
        self._valid_session()
        # A transcript outside the sessions folder, reachable through a malicious sessionId.
        write(os.path.join(self.home, "escape", "transcript.md"),
              "# Session transcript\n\n## User\n\n%s\n" % ESCAPED_SECRET)
        absolute = os.path.join(self.home, "escape")
        self._index([
            {"sessionId": "session-ok", "projectDir": PROJECT, "updatedAt": 1000, "taskName": "valid"},
            {"sessionId": "../../escape", "projectDir": PROJECT, "updatedAt": 9000, "taskName": "evil-relative"},
            {"sessionId": absolute, "projectDir": PROJECT, "updatedAt": 9001, "taskName": "evil-absolute"},
        ])
        r = load_reader(self.home).junie(PROJECT, {})
        blob = json.dumps(r)
        self.assertNotIn(ESCAPED_SECRET, blob)
        self.assertIn("valid prompt", blob)

    def test_folded_subagent_items_are_redacted(self):
        self._valid_session()
        self._index([
            {"sessionId": "session-ok", "projectDir": PROJECT, "updatedAt": 1000, "taskName": "valid"},
        ])
        r = load_reader(self.home).junie(PROJECT, {})
        items = json.dumps(r)
        self.assertNotIn(SUBAGENT_SECRET, items)
        text = " ".join(i.get("text", "") for i in r["items"])
        self.assertIn("sk-•••", text)

    def test_session_id_with_embedded_nul_is_rejected(self):
        home = self._home()
        self._valid_session()
        self._index([
            {"sessionId": "session-ok", "projectDir": PROJECT, "updatedAt": 1000, "taskName": "valid"},
            {"sessionId": "bad\x00id", "projectDir": PROJECT, "updatedAt": 9000, "taskName": "evil"},
        ])
        r = load_reader(self.home).junie(PROJECT, {})
        self.assertIn("valid prompt", json.dumps(r))


if __name__ == "__main__":
    unittest.main()
