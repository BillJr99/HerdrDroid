"""Exercise the packaged installer with a fake CLI and an isolated filesystem."""
import base64
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[3] / "app/src/main/assets/board_setup.py"
SPEC = importlib.util.spec_from_file_location("board_setup", SCRIPT)
setup = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(setup)


class BoardInstallerTest(unittest.TestCase):
    def setUp(self):
        self.home = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.target = self.home / ".local/share/herdrdroid/plugins/board"
        self.settings = self.home / "plugin-settings"
        self.commands = []
        self.registered = [[], []]
        self.available = True
        self.version = "herdr 0.9.5"
        self.bundle = {
            name: {
                "bytes": base64.b64encode(name.encode()).decode(),
                "sha256": hashlib.sha256(name.encode()).hexdigest(),
            }
            for name in setup.FILES
        }
        self.enterContext(patch.object(setup.Path, "home", return_value=self.home))
        self.enterContext(patch.object(setup.shutil, "which", side_effect=lambda name: name if self.available else None))
        self.enterContext(patch.object(setup.sys, "version_info", (3, 12)))
        self.enterContext(patch.dict(setup.os.environ, {"HERDR_BIN_PATH": "herdr"}))
        self.enterContext(patch.object(setup, "run", side_effect=self.command))

    def command(self, *args):
        self.commands.append(args)
        verb = args[1:]
        if verb == ("--version",):
            return self.version
        if verb == ("plugin", "list", "--json"):
            return json.dumps({"result": {"plugins": self.registered.pop(0)}})
        if verb == ("plugin", "config-dir", setup.PLUGIN_ID):
            self.settings.mkdir(exist_ok=True)
            return str(self.settings)
        if verb[:3] == ("plugin", "link", "--enabled"):
            self.assertEqual(tuple(self.target.joinpath(name).read_text() for name in setup.FILES), setup.FILES)
            self.assertRegex((self.target / setup.SETUP_NONCE_FILE).read_text(), r"^[0-9a-f]{32}\n$")
            return ""
        if verb == ("plugin", "action", "invoke", "initialize", "--plugin", setup.PLUGIN_ID):
            return ""
        self.fail(f"Unexpected fake command: {verb}")

    def install(self):
        raw = json.dumps(self.bundle).encode()
        with patch.object(setup.sys, "stdin", SimpleNamespace(buffer=io.BytesIO(raw))):
            return setup.install()

    def test_copies_verified_files_and_invokes_native_initialization(self):
        self.assertEqual(self.install(), {"ok": True, "root": str(self.target)})
        self.assertEqual(self.commands[-2:], [
            ("herdr", "plugin", "link", "--enabled", str(self.target)),
            ("herdr", "plugin", "action", "invoke", "initialize", "--plugin", setup.PLUGIN_ID),
        ])

    def test_refuses_a_disabled_registration_before_resolving_settings(self):
        self.registered[0] = [{"plugin_id": setup.PLUGIN_ID, "enabled": False}]
        self.assertIn("already registered", self.install()["reason"])
        self.assertFalse(self.settings.exists())
        self.assertFalse(self.target.exists())

    def test_refuses_data_in_the_reported_settings_directory(self):
        self.settings.mkdir()
        retained = self.settings / "retained"
        retained.write_text("old settings")
        self.assertIn("configuration already exists", self.install()["reason"])
        self.assertEqual(retained.read_text(), "old settings")
        self.assertFalse(self.target.exists())

    def test_refuses_to_replace_existing_plugin_files(self):
        self.target.mkdir(parents=True)
        original = self.target / "board.py"
        original.write_text("original")
        self.assertIn("folder already exists", self.install()["reason"])
        self.assertEqual(original.read_text(), "original")

    def test_refuses_an_old_or_missing_herdr(self):
        self.version = "herdr 0.9.4"
        self.assertIn("0.9.5", self.install()["reason"])
        self.available = False
        self.assertIn("missing", self.install()["reason"])
        self.assertFalse(self.target.exists())

    def test_rejects_invalid_checksum_before_copying(self):
        self.bundle["board.py"]["sha256"] = "0" * 64
        reply = self.install()
        self.assertEqual(reply["step"], "uploading")
        self.assertIn("checksum", reply["reason"])
        self.assertFalse(self.target.exists())

    def test_rechecks_registration_before_linking(self):
        self.registered[1] = [{"plugin_id": setup.PLUGIN_ID, "enabled": False}]
        self.assertEqual(self.install()["step"], "linking")
        self.assertTrue(self.target.is_dir())
        self.assertFalse(any("link" in command for command in self.commands))
