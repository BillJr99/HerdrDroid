"""Synthetic tests for the legacy Board history converter."""

import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


PLUGIN = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("board_import", PLUGIN / "board_import.py")
importer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(importer)


LEGACY = """---
id: sample-task
title: "Draw a boat"
status: doing
owner: editor
created: 2026-01-01 10:00
updated: 2026-01-01 11:00
depends_on: ["sample-dep"]
links: []
custom: {"order": 1}
---

## Goal

Finish the drawing.

## State

(none yet)

## Next step

Color the boat.

## Resume notes

Keep the first draft.

## Log

- 2026-01-01 10:00 editor: Started drawing.
Continues here.
- 2026-01-01 11:00 editor: First draft ready.
"""


def repo_git(path, *args):
    return subprocess.run(
        ["git", "-C", str(path), "-c", "user.name=Fixture Editor", "-c",
         "user.email=editor@example.invalid", *args],
        capture_output=True, text=True, check=True,
    ).stdout.strip()


class BoardImportTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.source = Path(tmp.name) / "source"
        self.copy = Path(tmp.name) / "copy.git"
        self.store = Path(tmp.name) / "store"
        self.source.mkdir()
        repo_git(self.source, "init", "--quiet")
        (self.source / "cards").mkdir()
        self.path = self.source / "cards" / "sample-task.md"

    def commit(self, subject):
        repo_git(self.source, "add", "-A")
        repo_git(self.source, "commit", "--quiet", "--allow-empty", "-m", subject)

    def run_cli(self, source=None):
        return subprocess.run(
            [sys.executable, "-I", "-B", str(PLUGIN / "board.py"), "--store",
             str(self.store), "import-kanban", "--from", str(source or self.copy), "--git-dir", str(self.copy),
             "--source-timezone", "UTC"],
            capture_output=True, text=True, check=False,
        )

    def query(self, name, **request):
        result = subprocess.run(
            [sys.executable, "-I", "-B", str(PLUGIN / "board.py"), "--store", str(self.store), name],
            capture_output=True, text=True, input=json.dumps(request), check=True, timeout=10,
        )
        return json.loads(result.stdout)

    def clone(self):
        subprocess.run(["git", "clone", "--bare", "--quiet", "--no-hardlinks", str(self.source),
                        str(self.copy)], check=True, capture_output=True)

    def test_full_replay_preserves_history_and_materializes_final_cards(self):
        self.commit("editor: initialize")
        self.path.write_text(LEGACY)
        self.commit("editor: new sample-task")
        self.path.write_text(LEGACY.replace("status: doing", "status: done"))
        self.commit("editor: sample-task doing -> done")
        self.path.unlink()
        self.commit("editor: reported done sample-task [receipt:" + "a" * 64 + "]")
        renamed = LEGACY.replace("sample-task", "sample-other")
        (self.path.parent / "sample-other.md").write_text(renamed)
        self.commit("editor: new sample-other")
        self.clone()

        result = self.run_cli()
        self.assertEqual(result.returncode, 0, result.stdout)
        summary = json.loads(result.stdout)
        self.assertTrue(summary["ok"])
        self.assertEqual((summary["commits"], summary["cards"]), (5, 1))
        self.assertEqual(summary["source_rev"], repo_git(self.source, "rev-parse", "HEAD"))
        self.assertEqual(summary["rev"], repo_git(self.store, "rev-parse", "HEAD"))
        formats = ["log", "--format=%an%x00%ae%x00%aI%x00%cn%x00%ce%x00%cI%x00%s"]
        self.assertEqual(repo_git(self.store, *formats), repo_git(self.source, *formats))
        self.assertEqual(repo_git(self.store, "status", "--porcelain", "--untracked-files=no"), "")
        self.assertEqual(repo_git(self.store, "log", "--format=%s", "--", "cards/sample-task.json"),
                         "\n".join(["editor: reported done sample-task [receipt:" + "a" * 64 + "]",
                                    "editor: sample-task doing -> done", "editor: new sample-task"]))
        card = json.loads((self.store / "cards" / "sample-other.json").read_text())
        self.assertEqual(card["created"], "2026-01-01T10:00:00+00:00")
        self.assertEqual(card["extra"], {"custom": {"order": 1}})
        self.assertEqual(card["waiting_on"], [])
        self.assertEqual(card["state"], "")
        self.assertEqual(card["notes"][0]["text"], "Started drawing.\nContinues here.")
        self.assertEqual(self.query("get", id="sample-other")["card"]["extra"], card["extra"])
        self.assertEqual(len(self.query("history")["history"]), 5)
        historical = self.query("list", include_removed=True)["cards"]
        self.assertEqual([entry["id"] for entry in historical if entry.get("removed")], ["sample-task"])
        self.assertNotEqual(self.run_cli().returncode, 0)

    def test_refuses_source_git_directory_mismatch(self):
        self.commit("editor: initialize")
        self.clone()
        result = self.run_cli(self.source)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(json.loads(result.stdout)["ok"])
        self.assertFalse(self.store.exists())

    def test_first_generation_card_keeps_absent_fields_and_timezone(self):
        card = importer.parse_card("sample-task", LEGACY, "2000-01-01T00:00:00+00:00", None)
        self.assertNotIn("asana", card["extra"])
        self.assertEqual(card["waiting_on"], [])
        self.assertIsNotNone(importer.datetime.fromisoformat(card["updated"]).utcoffset())


if __name__ == "__main__":
    unittest.main()
