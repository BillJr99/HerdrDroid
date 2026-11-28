"""Synthetic tests for the legacy Board history converter."""

import importlib.util
import json
import os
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


def repo_git(path, *args, env=None):
    return subprocess.run(
        ["git", "-C", str(path), "-c", "user.name=Fixture Editor", "-c",
         "user.email=editor@example.invalid", *args],
        capture_output=True, text=True, check=True, env=env,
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

    def commit(self, subject, stamp="2026-01-01T12:00:00+00:00"):
        repo_git(self.source, "add", "-A")
        repo_git(self.source, "commit", "--quiet", "--allow-empty", "-m", subject,
                 env=os.environ | {"GIT_AUTHOR_DATE": stamp, "GIT_COMMITTER_DATE": stamp})

    def run_cli(self, source=None, git_dir=None, env=None):
        return subprocess.run(
            [sys.executable, "-I", "-B", str(PLUGIN / "board.py"), "--store",
             str(self.store), "import-kanban", "--from", str(source or self.copy), "--git-dir", str(git_dir or self.copy),
             "--source-timezone", "UTC"],
            capture_output=True, text=True, check=False, env=env,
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
        self.assertEqual(card["extra"], {"custom": {"order": 1}})
        self.assertEqual(card["waiting_on"], [])
        self.assertIsNotNone(importer.datetime.fromisoformat(card["updated"]).utcoffset())

    def test_import_rotates_an_initialized_empty_store_and_ignores_repository_selectors(self):
        self.path.write_text(LEGACY)
        self.commit("editor: add sample")
        self.clone()
        old_identity = self.query("info")["store_id"]
        env = os.environ | {"GIT_DIR": str(self.copy), "GIT_WORK_TREE": str(self.source),
                            "GIT_CONFIG_COUNT": "1", "GIT_CONFIG_KEY_0": "core.bare",
                            "GIT_CONFIG_VALUE_0": "true"}
        result = self.run_cli(env=env)
        self.assertEqual(result.returncode, 0, result.stdout)
        identity = self.query("info")["store_id"]
        self.assertRegex(identity, r"^[0-9a-f]{32}$")
        self.assertNotEqual(identity, old_identity)
        self.assertTrue((self.store / "cards" / "sample-task.json").is_file())

    def test_refuses_destination_inside_external_git_directory_checkout(self):
        self.commit("editor: initialize")
        external = self.source.parent / "external.git"
        repo_git(self.source, "init", "--separate-git-dir", str(external))
        self.store = self.source / "nested"
        result = self.run_cli(source=self.source, git_dir=external)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(self.store.exists())

    def test_legacy_notes_keep_heading_and_ignore_blank_separators(self):
        fixture = LEGACY.replace("owner: editor", "owner: [legacy]")
        fixture = fixture.replace("Continues here.", "Continues here.\n\n## Goal\n\nDetails.\n")
        card = importer.parse_card("sample-task", fixture, "", None)
        self.assertEqual(card["owner"], "[legacy]")
        self.assertEqual(card["goal"], "Finish the drawing.")
        self.assertEqual(card["notes"][0]["text"], "Started drawing.\nContinues here.\n\n## Goal\n\nDetails.")
        self.assertEqual(len(card["notes"]), 2)
        empty_log = fixture.split("## Log")[0] + "## Log\n\n(none yet)\n"
        self.assertEqual(importer.parse_card("sample-task", empty_log, "", None)["notes"], [])

    def test_refuses_a_card_with_an_invalid_status_or_field_type(self):
        for old, new in (("status: doing", "status: obsolete"),
                         ('title: "Draw a boat"', "title: []"),
                         ("links: []", "links: [42]")):
            with self.subTest(new=new), self.assertRaises(importer.ImportFailure):
                importer.parse_card("sample-task", LEGACY.replace(old, new), "", None)

    def test_creation_fallback_stays_at_first_commit_after_an_edit(self):
        undated = "\n".join(line for line in LEGACY.splitlines()
                            if not line.startswith(("created:", "updated:")))
        self.path.write_text(undated)
        self.commit("editor: add sample", "2026-01-01T12:00:00+00:00")
        self.path.write_text(undated.replace("status: doing", "status: done"))
        self.commit("editor: mark done", "2026-01-02T15:00:00-05:00")
        self.clone()
        result = self.run_cli()
        self.assertEqual(result.returncode, 0, result.stdout)
        card = json.loads((self.store / "cards" / "sample-task.json").read_text())
        self.assertEqual(card["created"], "2026-01-01T12:00:00+00:00")
        self.assertEqual(card["updated"], "2026-01-02T15:00:00-05:00")


if __name__ == "__main__":
    unittest.main()
