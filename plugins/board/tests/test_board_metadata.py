"""Dispatch-recovery metadata: extra fields survive the card commands.

The board stores ``extra`` as an open object; dispatch recovery uses three keys
there (``reason``, ``release_criteria``, ``review_due``). These tests pin that a
card carries them from create through a move, a normal edit, an explicit extra
edit and a note, and that the stored JSON keeps them. They run against a
temporary store and touch no real board.
"""

import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

BOARD = Path(__file__).resolve().parents[1] / "board.py"
EXTRA = {
    "reason": "waiting on the release branch",
    "release_criteria": "green CI and a clean migration",
    "review_due": "2026-12-30",
}


class BoardMetadataTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name) / "store"

    def call(self, command, **data):
        run = subprocess.run(
            [sys.executable, "-I", "-B", str(BOARD), "--store", str(self.root), command],
            input=json.dumps(data), text=True, capture_output=True, timeout=10,
        )
        self.assertFalse(run.stderr, run.stderr)
        answer = json.loads(run.stdout)
        self.assertIs(answer["ok"], True, answer)
        return answer

    def test_extra_metadata_survives_move_edit_and_note(self):
        created = self.call("create", by="editor", card={
            "id": "dispatch", "title": "Dispatch recovery", "status": "doing", "extra": EXTRA,
        })["card"]
        self.assertEqual(created["extra"], EXTRA)
        stored = json.loads((self.root / "cards" / "dispatch.json").read_text(encoding="utf-8"))
        self.assertEqual(stored["extra"], EXTRA)

        moved = self.call("move", by="editor", id="dispatch", status="done")["card"]
        self.assertEqual(moved["status"], "done")
        self.assertEqual(moved["extra"], EXTRA)

        edited = self.call("update", by="editor", id="dispatch", base_rev=moved["rev"],
                           set={"goal": "Ship the recovery"})["card"]
        self.assertEqual(edited["extra"], EXTRA)

        changed = dict(EXTRA, reason="release branch is green")
        replaced = self.call("update", by="editor", id="dispatch", base_rev=edited["rev"],
                             set={"extra": changed})["card"]
        self.assertEqual(replaced["extra"], changed)

        noted = self.call("note", by="editor", id="dispatch", text="Reviewed the criteria")["card"]
        self.assertEqual(noted["extra"], changed)

        fetched = self.call("get", id="dispatch")["card"]
        self.assertEqual(fetched["extra"], changed)
        listed = self.call("list")["cards"]
        self.assertEqual(next(card for card in listed if card["id"] == "dispatch")["extra"], changed)


if __name__ == "__main__":
    unittest.main()
