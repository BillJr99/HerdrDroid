"""Exercise the app's server-side settings editor in disposable homes only."""
import importlib.util
import json
import os
from pathlib import Path
import stat
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[3] / "app/src/main/assets/question_hooks.py"
spec = importlib.util.spec_from_file_location("question_hooks", SCRIPT)
hooks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(hooks)


class SettingsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        self.folder = self.home / ".claude"
        self.path = self.folder / "settings.json"

    def change(self, action):
        return hooks.configure(self.home, action)

    def test_install_again_and_remove(self):
        self.assertEqual("off", self.change("status"))
        self.assertFalse(self.folder.exists())
        self.assertEqual("ok", self.change("on"))
        self.assertEqual(0o600, stat.S_IMODE(self.path.stat().st_mode))
        first = self.path.stat()
        self.assertEqual("already", self.change("on"))
        self.assertEqual(first.st_ino, self.path.stat().st_ino)
        self.assertEqual([], list(self.folder.glob("*.bak")))
        self.assertEqual("already", self.change("status"))
        self.assertEqual("ok", self.change("off"))
        self.assertEqual("off", self.change("status"))
        self.assertEqual("already", self.change("off"))

    def test_order_mode_and_exact_backup(self):
        self.folder.mkdir()
        other = {"matcher": "Read", "hooks": [{"type": "command", "command": "echo ok"}]}
        original = {"z": 1, "hooks": {"PreToolUse": [other], "Stop": []}, "a": "demo"}
        raw = json.dumps(original).encode()
        self.path.write_bytes(raw)
        self.path.chmod(0o640)
        self.assertEqual("ok", self.change("on"))
        backup, = self.folder.glob("settings.json.questions-*.bak")
        self.assertEqual(raw, backup.read_bytes())
        self.assertEqual(0o640, stat.S_IMODE(self.path.stat().st_mode))
        self.assertEqual([other, hooks.ENTRY], json.loads(self.path.read_bytes())["hooks"]["PreToolUse"])
        self.assertEqual("ok", self.change("off"))
        self.assertEqual(list(original.items()), list(json.loads(self.path.read_bytes()).items()))

    def test_manual_entry_is_not_ours(self):
        self.folder.mkdir()
        entry = {"matcher": "^AskUserQuestion$", "hooks": [{"type": "command", "command": hooks.COMMAND}]}
        raw = json.dumps({"hooks": {"PreToolUse": [entry]}})
        self.path.write_text(raw)
        for op in ("on", "off"):
            self.assertEqual("already", self.change(op))
            self.assertEqual(raw, self.path.read_text())

    def test_broken_settings_and_links(self):
        self.folder.mkdir()
        for raw in ("{broken", "[]", '{"hooks":false}', '{"a":1,"a":2}', '{"hooks":{"PreToolUse":[null]}}'):
            self.path.write_text(raw)
            for op in ("on", "off", "status"):
                self.assertEqual("invalid", self.change(op))
                self.assertEqual(raw, self.path.read_text())
        dest = self.home / "other"
        self.path.rename(dest)
        self.path.symlink_to(dest)
        self.assertEqual("unsafe", self.change("on"))
        self.assertTrue(self.path.is_symlink())
        self.folder.rename(self.home / "other-folder")
        self.folder.symlink_to(self.home / "other-folder")
        self.assertEqual("unsafe", self.change("off"))

    def test_concurrent_change_survives(self):
        self.folder.mkdir()
        self.path.write_text("{}")
        write = hooks.write

        def race(*args):
            write(*args)
            self.path.write_text('{"later":true}')

        with patch.object(hooks, "write", side_effect=race):
            self.assertEqual("changed", self.change("on"))
        self.assertEqual('{"later":true}', self.path.read_text())
