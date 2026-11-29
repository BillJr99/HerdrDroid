"""Exercise setup with neutral runtime directories supplied by a fake plugin host."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


class RuntimeSetupTest(unittest.TestCase):
    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        plugin = root / "plugin-bundle"
        plugin.mkdir()
        self.settings = root / "plugin-settings"
        self.settings.mkdir()
        self.state = root / "board-state"
        self.state.mkdir()
        self.script = plugin / "board.py"
        shutil.copyfile(Path(__file__).resolve().parents[1] / "board.py", self.script)
        self.nonce = "a" * 32 + "\n"
        (plugin / ".board-setup-nonce").write_text(self.nonce)

    def rpc(self, command):
        result = subprocess.run(
            [sys.executable, "-I", "-B", str(self.script), command],
            input="{}", text=True, capture_output=True, check=False, timeout=10,
            env=os.environ | {
                "HERDR_PLUGIN_CONFIG_DIR": str(self.settings),
                "HERDR_PLUGIN_STATE_DIR": str(self.state),
            },
        )
        return result.returncode, json.loads(result.stdout)

    def test_orphaned_state_remains_unmodified(self):
        (self.state / ".git").mkdir()
        identity = self.state / ".board-id"
        identity.write_text("b" * 32 + "\n")
        for command in ("startup", "locate", "info"):
            with self.subTest(command=command):
                status, reply = self.rpc(command)
                self.assertNotEqual(status, 0)
                self.assertEqual(reply["error"]["code"], "setup_refused")
        self.assertEqual(identity.read_text(), "b" * 32 + "\n")
        self.assertEqual({entry.name for entry in self.state.iterdir()}, {".git", ".board-id"})
        self.assertFalse(list(self.settings.iterdir()))

    def test_owned_partial_setup_can_resume_but_is_not_ready(self):
        (self.state / ".board-setup-nonce").write_text(self.nonce)
        self.assertNotEqual(self.rpc("locate")[0], 0)
        self.assertFalse((self.state / ".git").exists())
        self.assertEqual(self.rpc("startup")[0], 0)
        status, location = self.rpc("locate")
        self.assertEqual(status, 0)
        self.assertEqual(location["store"], str(self.state))
        identity = self.rpc("info")[1]["store_id"]
        self.assertEqual(self.rpc("startup")[0], 0)
        self.assertEqual(self.rpc("info")[1]["store_id"], identity)

    def test_retained_settings_are_not_adopted(self):
        existing = self.settings / "retained"
        existing.write_text("old settings")
        status, reply = self.rpc("startup")
        self.assertNotEqual(status, 0)
        self.assertEqual(reply["error"]["code"], "setup_refused")
        self.assertEqual(existing.read_text(), "old settings")
        self.assertFalse(list(self.state.iterdir()))
