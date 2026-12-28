"""2.2.33: a command that ran in Codex's own "!" shell mode, as app/src/main/assets/transcript.py reads it from the log.
The app looks for a user message "! <command>" to know that a command card's command ran. Codex logs such a command as a
user message in <user_shell_command> tags. Synthetic records only.
Run: python3 -I tools/transcript-tests/test_codex_own_command.py"""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_kiro_reader import load  # noqa: E402

RAN = ("<user_shell_command>\n<command>\nmake test\n</command>\n<result>\nExit code: 0\nDuration: 0.0503 seconds\n"
       "Output:\nall tests pass\n</result>\n</user_shell_command>")


class OwnCommand(unittest.TestCase):
    def test_a_command_run_in_codex_reads_as_the_user_typed_it(self):
        with tempfile.TemporaryDirectory() as home:
            day = os.path.join(home, ".codex", "sessions", "2026", "01", "02")
            os.makedirs(day)
            records = [
                {"type": "session_meta", "payload": {"cwd": "/fixture"}},
                {"timestamp": "2026-01-02T03:04:05Z", "type": "response_item",
                 "payload": {"type": "message", "role": "user", "content": [{"type": "input_text", "text": RAN}]}},
            ]
            with open(os.path.join(day, "rollout-1.jsonl"), "w") as fh:
                fh.write("".join(json.dumps(r) + "\n" for r in records))
            items = load(home).codex("/fixture", {})["items"]
        self.assertEqual(["! make test"], [i["text"] for i in items if i["t"] == "user"])


if __name__ == "__main__":
    unittest.main()
