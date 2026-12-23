"""Exercise the packaged installer with a fake CLI and an isolated filesystem."""
import base64
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import subprocess
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[3] / "app/src/main/assets/board_setup.py"
SPEC = importlib.util.spec_from_file_location("board_setup", SCRIPT)
setup = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(setup)


class Killed(BaseException):
    """The app stopped setup at its time limit: nothing after this point runs, no rollback either."""


class BoardInstallerTest(unittest.TestCase):
    def setUp(self):
        self.home = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.target = self.home / ".local/share/herdrdroid/plugins/board"
        self.settings = self.home / "plugin-settings"
        self.commands = []
        self.registered = [[], []]
        self.entry = None
        self.fail_at = None
        self.owned_state = None
        self.reserve_state = False
        self.replacement = "/srv/fake-herdr/plugins/replacement"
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

    def command(self, *args, **options):
        self.commands.append(args)
        verb = args[1:]
        if self.fail_at == "killed" and verb[:2] in {("plugin", "link"), ("plugin", "enable")}:
            raise Killed
        if verb == ("--version",):
            return self.version
        if verb == ("plugin", "list", "--json"):
            entries = self.registered.pop(0) if self.registered else ([self.entry] if self.entry else [])
            return json.dumps({"result": {"plugins": entries}})
        if verb == ("plugin", "config-dir", setup.PLUGIN_ID):
            self.settings.mkdir(exist_ok=True)
            return str(self.settings)
        if verb[:2] == ("plugin", "link"):
            self.assertEqual(verb, ("plugin", "link", str(self.target)))  # no option before the path (herdr 0.9.5)
            self.assertEqual(tuple(self.target.joinpath(name).read_text() for name in setup.FILES), setup.FILES)
            self.assertRegex((self.target / setup.SETUP_NONCE_FILE).read_text(), r"^[0-9a-f]{32}\n$")
            self.entry = {"plugin_id": setup.PLUGIN_ID, "enabled": True, "plugin_root": str(self.target)}
            if self.fail_at == "link":
                raise subprocess.CalledProcessError(1, args)
            return ""
        if verb == ("plugin", "action", "invoke", "initialize", "--plugin", setup.PLUGIN_ID):
            if self.reserve_state:
                nonce = (self.target / setup.SETUP_NONCE_FILE).read_text()
                if self.owned_state is None:
                    self.owned_state = nonce
                    (self.settings / setup.STATE_MARKER).write_text(json.dumps({"store": str(self.home / "board-state")}))
                self.assertEqual(self.owned_state, nonce)
            if self.fail_at == "replacement":
                self.entry["plugin_root"] = self.replacement
            if self.fail_at in {"initialize", "replacement", "disable"}:
                raise subprocess.CalledProcessError(1, args)
            return ""
        if verb == ("plugin", "unlink", setup.PLUGIN_ID):
            if self.fail_at == "disable":
                raise subprocess.CalledProcessError(1, args)
            self.entry = None
            return ""
        if verb == ("plugin", "disable", setup.PLUGIN_ID):
            self.entry["enabled"] = False
            return ""
        if verb == ("plugin", "enable", setup.PLUGIN_ID):
            self.entry["enabled"] = True
            return ""
        if args[-1] == "locate":
            if self.fail_at == "unexpected-json":
                return "[]"
            if self.fail_at == "verify":
                raise subprocess.CalledProcessError(2, args)
            path = Path(args[-2]).parent
            if self.reserve_state:
                self.assertEqual((path / setup.SETUP_NONCE_FILE).read_text(), self.owned_state)
            return json.dumps({"ok": True, "plugin_root": str(path), "store": str(self.home / "board-state")})
        if args[-1] == "info":
            return json.dumps({"ok": True, "interface_version": 1, "store_id": "1" * 32})
        self.fail(f"Unexpected fake command: {verb}")

    def install(self):
        raw = json.dumps(self.bundle).encode()
        with patch.object(setup.sys, "stdin", SimpleNamespace(buffer=io.BytesIO(raw))):
            return setup.install()

    def test_copies_verified_files_and_invokes_native_initialization(self):
        self.assertEqual(self.install(), {"ok": True, "root": str(self.target)})
        self.assertIn(("herdr", "plugin", "link", str(self.target)), self.commands)
        self.assertIn(("herdr", "plugin", "action", "invoke", "initialize", "--plugin", setup.PLUGIN_ID), self.commands)
        self.assertEqual([command[-1] for command in self.commands[-3:-1]], ["locate", "info"])

    def test_refuses_a_disabled_registration_before_resolving_settings(self):
        self.registered[0] = [{"plugin_id": setup.PLUGIN_ID, "enabled": False, "plugin_root": self.replacement}]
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

    def killed_then_tried_again(self):
        self.fail_at = "killed"
        with self.assertRaises(Killed):
            self.install()
        self.assertTrue((self.target / "board.py").exists())
        self.fail_at = None
        self.assertEqual(self.install(), {"ok": True, "root": str(self.target)})
        self.assertTrue(self.entry["enabled"])

    def test_a_setup_killed_after_its_files_moved_into_place_can_be_tried_again(self):
        self.killed_then_tried_again()

    def test_a_retry_killed_after_its_files_moved_into_place_can_be_tried_again(self):
        self.fail_at = "disable"
        self.install()
        self.killed_then_tried_again()

    def test_a_setup_folder_with_anything_else_in_it_is_never_moved(self):
        self.target.mkdir(parents=True)
        (self.target / setup.SETUP_NONCE_FILE).write_text("0" * 32 + "\n")
        (self.target / "notes.txt").write_text("mine")
        self.assertIn("folder already exists", self.install()["reason"])
        self.assertEqual((self.target / "notes.txt").read_text(), "mine")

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
        self.assertFalse(self.target.exists())
        self.assertFalse(any("link" in command for command in self.commands))

    def test_upload_failure_moves_only_its_stage(self):
        def fail(stage, files, nonce, *marker):
            (stage / "first-file").write_text("incomplete")
            raise OSError("sample failure")

        with patch.object(setup, "write_bundle", side_effect=fail):
            reply = self.install()
        self.assertEqual(reply["step"], "uploading")
        self.assertIn("reported configuration", reply["rollback"])
        self.assertFalse(self.target.exists())
        staged = list((self.settings / setup.ARCHIVE_FOLDER).glob("*/first-file"))
        self.assertEqual([p.read_text() for p in staged], ["incomplete"])

    def test_link_action_and_readiness_failures_unlink_and_permit_retry(self):
        for failure, step in [("link", "linking"), ("initialize", "initializing"), ("verify", "verifying")]:
            with self.subTest(failure=failure):
                self.fail_at = failure
                with patch.object(setup.time, "sleep"):
                    reply = self.install()
                self.assertEqual(reply["step"], step)
                self.assertIn("Removed the setup registration", reply["rollback"])
                self.assertIsNone(self.entry)
                self.assertFalse(self.target.exists())
        self.fail_at = None
        self.assertTrue(self.install()["ok"])

    def test_rollback_never_unlinks_a_replacement_registration(self):
        self.fail_at = "replacement"
        reply = self.install()
        self.assertEqual(reply["step"], "initializing")
        self.assertEqual(self.entry["plugin_root"], self.replacement)
        self.assertFalse(any("unlink" in command or "disable" in command for command in self.commands))
        self.assertFalse(self.target.exists())

    def test_unlink_refusal_disables_only_the_owned_registration(self):
        self.fail_at = "disable"
        reply = self.install()
        self.assertIn("Disabled the setup registration", reply["rollback"])
        self.assertFalse(self.entry["enabled"])
        self.assertFalse(self.target.exists())
        self.assertTrue(reply["retry_disabled"])
        self.fail_at = None
        self.assertTrue(self.install()["ok"])
        self.assertTrue(self.entry["enabled"])
        self.assertIn(("herdr", "plugin", "enable", setup.PLUGIN_ID), self.commands)

    def test_confirmed_retry_can_resume_the_state_reserved_during_timed_out_setup(self):
        self.reserve_state = True
        self.fail_at = "verify"
        with patch.object(setup.time, "sleep"):
            failure = self.install()
        self.assertEqual(failure["step"], "verifying")
        self.assertIn("can resume", failure["rollback"])
        nonce = self.owned_state
        self.assertIsNotNone(nonce)
        self.assertIsNone(self.entry)
        self.assertFalse(self.target.exists())

        self.fail_at = None
        self.assertTrue(self.install()["ok"])
        self.assertEqual(self.owned_state, nonce)
        self.assertEqual((self.target / setup.SETUP_NONCE_FILE).read_text(), nonce)
        self.assertFalse((self.target.parent / ".board-setup-retry").exists())

    def test_unexpected_json_shape_also_rolls_back(self):
        self.fail_at = "unexpected-json"
        reply = self.install()
        self.assertEqual(reply["step"], "verifying")
        self.assertIsNone(self.entry)
        self.assertFalse(self.target.exists())
        self.assertIn("reported configuration", reply["rollback"])
