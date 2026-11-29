"""Exercise the mobile installer's actual script with a fake Herdr CLI."""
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


class BoardSetupTest(unittest.TestCase):
    def setUp(self):
        folder = self.enterContext(tempfile.TemporaryDirectory())
        self.home = Path(folder)
        self.target = self.home / ".local/share/herdrdroid/plugins/board"
        self.config = self.home / "config"
        self.state = self.home / "state"
        self.requests = []
        self.inventories = [[], []]
        self.version = "herdr 0.9.5"
        self.bundle = {}
        for name in setup.FILES:
            data = name.encode()
            self.bundle[name] = {
                "bytes": base64.b64encode(data).decode(),
                "sha256": hashlib.sha256(data).hexdigest(),
            }
        self.enterContext(patch.object(setup.Path, "home", return_value=self.home))
        self.enterContext(patch.object(setup.shutil, "which", side_effect=lambda name: name))
        self.enterContext(patch.object(setup.sys, "version_info", (3, 12)))
        self.enterContext(patch.dict(setup.os.environ, {
            "HERDR_BIN_PATH": "herdr",
            "XDG_CONFIG_HOME": str(self.config),
            "XDG_STATE_HOME": str(self.state),
        }))
        self.enterContext(patch.object(setup, "run", side_effect=self.fake_herdr))

    def fake_herdr(self, *args):
        self.requests.append(args)
        if args[1:] == ("--version",):
            return self.version
        if args[1:] == ("plugin", "list", "--json"):
            return json.dumps({"result": {"plugins": self.inventories.pop(0)}})
        if args[1:4] == ("plugin", "link", "--enabled"):
            self.assertEqual(tuple(self.target.joinpath(name).read_text() for name in setup.FILES), setup.FILES)
        return ""

    def install(self):
        raw = json.dumps(self.bundle).encode()
        with patch.object(setup.sys, "stdin", SimpleNamespace(buffer=io.BytesIO(raw))):
            return setup.install()

    def test_installs_bundled_files_then_links_and_initializes(self):
        self.assertEqual(self.install(), {"ok": True, "root": str(self.target)})
        self.assertEqual(self.requests[-2:], [
            ("herdr", "plugin", "link", "--enabled", str(self.target)),
            ("herdr", "plugin", "action", "invoke", "initialize", "--plugin", setup.PLUGIN_ID),
        ])

    def test_refuses_an_existing_disabled_registration(self):
        self.inventories[0] = [{"plugin_id": setup.PLUGIN_ID, "enabled": False}]
        self.assertIn("already registered", self.install()["reason"])
        self.assertFalse(self.target.exists())

    def test_refuses_an_orphaned_state_directory(self):
        orphan = self.state / "herdr-dev" / "plugins" / setup.PLUGIN_ID
        orphan.mkdir(parents=True)
        self.assertIn("state already exists", self.install()["reason"])
        self.assertTrue(orphan.is_dir())
        self.assertFalse(self.target.exists())

    def test_refuses_existing_plugin_files(self):
        self.target.mkdir(parents=True)
        marker = self.target / "board.py"
        marker.write_text("existing")
        self.assertIn("folder already exists", self.install()["reason"])
        self.assertEqual(marker.read_text(), "existing")

    def test_refuses_old_or_missing_herdr(self):
        self.version = "herdr 0.9.4"
        self.assertIn("0.9.5", self.install()["reason"])
        with patch.object(setup.shutil, "which", return_value=None):
            self.assertIn("missing", self.install()["reason"])
        self.assertFalse(self.target.exists())

    def test_invalid_checksum_refuses_without_writing(self):
        self.bundle["board.py"]["sha256"] = "0" * 64
        reply = self.install()
        self.assertEqual(reply["step"], "uploading")
        self.assertIn("checksum", reply["reason"])
        self.assertFalse(self.target.exists())

    def test_new_registration_during_upload_never_gets_relinked(self):
        self.inventories[1] = [{"plugin_id": setup.PLUGIN_ID, "enabled": False}]
        self.assertEqual(self.install()["step"], "linking")
        self.assertTrue(self.target.is_dir())
        self.assertFalse(any("link" in args for args in self.requests))


if __name__ == "__main__":
    unittest.main()
