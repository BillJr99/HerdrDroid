"""2.2.13: install, create, adopt and initialize through the real installer, the real board.py and git,
against a fake Herdr CLI (tests/fake_herdr.py) and a throwaway HOME. Each test is one server shape."""
import base64
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
PLUGIN = HERE.parent
INSTALLER = PLUGIN.parents[1] / "app/src/main/assets/board_setup.py"
FILES = ("board.py", "herdr-plugin.toml", "README.md")


def bundle():
    files = {}
    for name in FILES:
        data = (PLUGIN / name).read_bytes()
        files[name] = {"bytes": base64.b64encode(data).decode(), "sha256": hashlib.sha256(data).hexdigest()}
    return json.dumps(files).encode()


@unittest.skipUnless(sys.version_info >= (3, 12) and shutil.which("git"), "needs Python 3.12 and Git")
class BoardSetupModesTest(unittest.TestCase):
    def setUp(self):
        self.home = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.herdr = self.home / "bin/herdr"
        self.herdr.parent.mkdir()
        shutil.copyfile(HERE / "fake_herdr.py", self.herdr)
        self.herdr.chmod(0o755)
        self.env = {
            "PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(self.home),
            "HERDR_BIN_PATH": str(self.herdr), "FAKE_HERDR_STATE": str(self.home / "fake-herdr.json"),
        }
        self.store = self.home / ".local/state/herdr/plugins/herdrdroid.board"
        self.target = self.home / ".local/share/herdrdroid/plugins/board"

    def setup(self, *args, fail=None, at_link=None):
        env = self.env | ({"FAKE_HERDR_FAIL": fail} if fail else {}) | (
            {"FAKE_HERDR_AT_LINK": at_link} if at_link else {})
        result = subprocess.run([sys.executable, "-I", "-B", "-c", INSTALLER.read_text(), *args],
                                input=b"" if args == ("probe",) else bundle(), capture_output=True,
                                env=env, timeout=120, check=False)
        self.assertEqual(result.returncode, 0, result.stderr.decode())
        return json.loads(result.stdout)

    def herdr_cli(self, *args):
        return subprocess.run([str(self.herdr), *args], env=self.env, capture_output=True, text=True, check=True).stdout

    def plugins(self):
        return json.loads(self.herdr_cli("plugin", "list", "--json"))["result"]["plugins"]

    def board(self, command, root=None, data=None, store=None):
        script = (root or self.target) / "board.py"
        extra = ["--store", str(store)] if store else []
        result = subprocess.run([sys.executable, "-I", "-B", str(script), *extra, command],
                                input=json.dumps(data or {}), capture_output=True, text=True,
                                env=self.env, timeout=60, check=False)
        return json.loads(result.stdout)

    def git(self, *args):
        return subprocess.run(["git", "-C", str(self.store), *args], capture_output=True, text=True,
                              check=True).stdout.strip()

    def make_store(self, cards=3):
        """A populated store made by board.py itself, with no plugin registered (the hand-made shape)."""
        tools = self.home / "board-tools"
        tools.mkdir()
        shutil.copyfile(PLUGIN / "board.py", tools / "board.py")
        for index in range(cards):
            reply = self.board("create", tools, {"title": f"Card {index}", "by": "Test"}, store=self.store)
            self.assertTrue(reply["ok"], reply)
        self.assertEqual(self.plugins(), [])
        return self.snapshot()

    def snapshot(self):
        tree = self.git("ls-tree", "-r", "HEAD")
        return {
            "rev": self.git("rev-parse", "HEAD"), "id": (self.store / ".board-id").read_text(),
            "cards": len([line for line in tree.splitlines() if "\tcards/" in line]),
            "tree": hashlib.sha256(tree.encode()).hexdigest(),
            "commits": self.git("rev-list", "--count", "HEAD"),
        }

    def test_fresh_server_installs_the_plugin_and_creates_a_board(self):
        self.assertEqual(self.setup("probe"), {"ok": True, "plugin": "none", "store": "none", "retry": False})
        reply = self.setup()
        self.assertEqual(reply, {"ok": True, "root": str(self.target)})
        self.assertEqual([(p["plugin_id"], p["enabled"], p["plugin_root"]) for p in self.plugins()],
                         [("herdrdroid.board", True, str(self.target))])
        self.assertRegex((self.target / ".board-setup-nonce").read_text(), r"^[0-9a-f]{32}\n$")
        info = self.board("info")
        self.assertTrue(info["ok"], info)
        self.assertEqual(info["store_id"], (self.store / ".board-id").read_text().strip())
        self.assertEqual(sum(info["counts"].values()), 0)
        probe = self.setup("probe")
        self.assertEqual((probe["plugin"], probe["store"], probe["setup_folder"]), ("enabled", "valid", True))

    def test_plugin_without_a_board_creates_one(self):
        manual = self.home / "herdr-plugins/board"
        manual.mkdir(parents=True)
        for name in FILES:
            shutil.copyfile(PLUGIN / name, manual / name)
        state = {"plugins": {"herdrdroid.board": {"root": str(manual), "enabled": False}}}
        Path(self.env["FAKE_HERDR_STATE"]).write_text(json.dumps(state))
        self.assertEqual(self.setup("probe"),
                         {"ok": True, "plugin": "disabled", "store": "none", "retry": False, "setup_folder": False})
        self.assertIn("already registered", self.setup()["reason"])
        reply = self.setup("initialize")
        self.assertEqual(reply, {"ok": True, "root": str(manual), "mode": "initialize"})
        self.assertTrue(self.plugins()[0]["enabled"])
        self.assertTrue(self.board("info", manual)["ok"])
        self.assertTrue((self.store / ".git").is_dir())
        self.assertFalse(self.target.exists())

    def test_existing_store_without_plugin_is_adopted_untouched(self):
        before = self.make_store(cards=4)
        listing = sorted(p.name for p in self.store.iterdir())
        probe = self.setup("probe")
        self.assertEqual(probe, {"ok": True, "plugin": "none", "store": "valid", "cards": 4, "retry": False})
        refused = self.setup()
        self.assertFalse(refused["ok"])
        self.assertIn("Use the existing board", refused["reason"])
        self.assertFalse(self.target.exists())
        reply = self.setup("adopt")
        self.assertEqual(reply, {"ok": True, "root": str(self.target), "mode": "adopt",
                                 "store_id": before["id"].strip(), "cards": 4})
        self.assertEqual(self.snapshot(), before)
        self.assertEqual(sorted(p.name for p in self.store.iterdir()), listing)
        self.assertFalse((self.target / ".board-setup-nonce").exists())
        self.assertFalse((self.store / ".board-setup-nonce").exists())
        info = self.board("info")
        self.assertEqual((info["store_id"], sum(info["counts"].values())), (before["id"].strip(), 4))
        # The adopted board stays writable through the plugin.
        self.assertTrue(self.board("create", data={"title": "After adoption", "by": "Test"})["ok"])
        self.assertEqual(self.snapshot()["cards"], 5)

    def test_plugin_and_store_present_is_a_no_op(self):
        self.assertTrue(self.setup()["ok"])
        self.assertTrue(self.board("create", data={"title": "Kept", "by": "Test"})["ok"])
        before = self.snapshot()
        plugins = self.plugins()
        for mode in ((), ("adopt",)):
            with self.subTest(mode=mode):
                reply = self.setup(*mode)
                self.assertFalse(reply["ok"])
                self.assertIn("already registered", reply["reason"])
                self.assertNotIn("rollback", reply)
        self.assertEqual(self.plugins(), plugins)
        self.assertEqual(self.snapshot(), before)

    def test_failed_adoption_rolls_back_the_plugin_and_keeps_the_store(self):
        before = self.make_store(cards=2)
        reply = self.setup("adopt", fail="initialize")
        self.assertFalse(reply["ok"])
        self.assertEqual(reply["step"], "initializing")
        self.assertIn("Removed the setup registration", reply["rollback"])
        self.assertIn("never moves or deletes the existing Board store", reply["rollback"])
        self.assertEqual(self.plugins(), [])
        self.assertFalse(self.target.exists())
        self.assertEqual(self.snapshot(), before)
        # A later confirmed adoption still works (board-state.json written by the failed run is accepted).
        self.assertTrue(self.setup("adopt")["ok"])
        self.assertEqual(self.snapshot(), before)

    def test_adoption_never_writes_a_store_with_a_pending_mirror(self):
        before = self.make_store(cards=2)
        (self.store / ".board-mirror").write_text("pending\n")
        listing = sorted(p.name for p in self.store.iterdir())
        for mode in ("adopt", "create"):
            with self.subTest(mode=mode):
                reply = self.setup(mode)
                self.assertFalse(reply["ok"], reply)
                self.assertEqual(self.plugins(), [])
                self.assertFalse(self.target.exists())
                self.assertEqual((self.store / ".board-mirror").read_text(), "pending\n")
                self.assertEqual(self.snapshot(), before)
                self.assertEqual(sorted(p.name for p in self.store.iterdir()), listing)
        self.assertIn("unfinished", self.setup("adopt")["reason"])

    def files(self):
        """Every file under the store (the Git data included) with its bytes."""
        found = {}
        for path in sorted(self.store.rglob("*")):
            found[str(path.relative_to(self.store))] = None if path.is_dir() else path.read_bytes()
        return found

    def test_adoption_does_not_create_the_lock_file_of_a_store_that_lacks_one(self):
        before = self.make_store(cards=2)
        (self.store / ".board.lock").unlink()
        files = self.files()
        reply = self.setup("adopt")
        self.assertTrue(reply["ok"], reply)
        self.assertEqual(self.files(), files)
        self.assertFalse((self.store / ".board.lock").exists())
        self.assertEqual(self.snapshot(), before)
        # Reads through the adopted plugin stay write-free too.
        for command in ("info", "list", "locate"):
            self.assertTrue(self.board(command)["ok"], command)
        self.assertEqual(self.files(), files)
        # The first write is the user's act and creates the lock as usual.
        self.assertTrue(self.board("create", data={"title": "After adoption", "by": "Test"})["ok"])
        self.assertTrue((self.store / ".board.lock").exists())

    def test_adoption_never_repairs_a_checkout_that_turns_pending_while_linking(self):
        before = self.make_store(cards=2)
        files = self.files()
        reply = self.setup("adopt", at_link=".board-mirror=pending\\n")
        # The startup hook ran with the pending marker present and left every byte as the server set it.
        self.assertEqual((self.store / ".board-mirror").read_bytes(), b"pending\n")
        files[".board-mirror"] = b"pending\n"
        self.assertEqual(self.files(), files)
        self.assertEqual(self.snapshot(), before)
        # The change is noticed, so adoption does not report success and rolls back.
        self.assertFalse(reply["ok"], reply)
        self.assertEqual(self.plugins(), [])

    def test_an_adopted_plugin_reads_a_pending_store_without_repairing_it_until_the_first_write(self):
        before = self.make_store(cards=2)
        self.assertTrue(self.setup("adopt")["ok"])
        (self.store / ".board-mirror").write_text("pending\n")
        files = self.files()
        for command in ("startup", "info", "list", "locate"):
            self.assertTrue(self.board(command)["ok"], command)
        self.assertEqual(self.files(), files)
        self.assertEqual(self.snapshot(), before)
        self.assertTrue(self.board("create", data={"title": "Claimed", "by": "Test"})["ok"])
        self.assertEqual((self.store / ".board-mirror").read_bytes(), b"synced\n")

    def test_failed_unlink_after_failed_adoption_leaves_a_registration_that_can_finish(self):
        before = self.make_store(cards=2)
        reply = self.setup("adopt", fail="initialize,unlink")
        self.assertFalse(reply["ok"])
        self.assertIn("left its files in place", reply["rollback"])
        self.assertNotIn("was not changed", reply["rollback"])
        # The registration and the folder it points to stay paired; nothing was archived under it.
        entry = self.plugins()
        self.assertEqual([(p["enabled"], p["plugin_root"]) for p in entry], [(False, str(self.target))])
        self.assertTrue((self.target / "board.py").is_file())
        self.assertEqual(self.snapshot(), before)
        probe = self.setup("probe")
        self.assertEqual((probe["plugin"], probe["store"], probe["setup_folder"]), ("disabled", "valid", True))
        # The retry the page offers (Create board, initialize mode) completes it.
        done = self.setup("initialize")
        self.assertTrue(done["ok"], done)
        self.assertTrue(self.plugins()[0]["enabled"])
        info = self.board("info")
        self.assertEqual((info["store_id"], sum(info["counts"].values())), (before["id"].strip(), 2))
        self.assertEqual(self.snapshot(), before)

    @unittest.skipUnless("LEGACY_STATUSES" in (PLUGIN / "board.py").read_text(),
                         "needs the plugin that reads the pre-1.1.0 status (feat/2213-waiting-on-user)")
    def test_adoption_serves_a_store_with_a_pre_1_1_0_status(self):
        before = self.make_store(cards=1)
        card = json.loads(self.git("show", "HEAD:cards/" + self.git("ls-tree", "--name-only", "HEAD", "cards/")
                                   .splitlines()[0].split("/")[1]))
        card["status"] = "waiting-on-bill"
        name = "cards/" + card["id"] + ".json"
        blob = subprocess.run(["git", "-C", str(self.store), "hash-object", "-w", "--stdin"], input=json.dumps(card),
                              capture_output=True, text=True, check=True).stdout.strip()
        env = os.environ | {"GIT_INDEX_FILE": str(self.store / ".git/old-index"), "GIT_AUTHOR_NAME": "t",
                            "GIT_AUTHOR_EMAIL": "t@example.invalid", "GIT_COMMITTER_NAME": "t",
                            "GIT_COMMITTER_EMAIL": "t@example.invalid"}
        def out(*args):
            return subprocess.run(["git", "-C", str(self.store), *args], env=env, capture_output=True, text=True,
                                  check=True).stdout.strip()
        out("read-tree", "HEAD")
        out("update-index", "--cacheinfo", f"100644,{blob},{name}")
        commit = out("commit-tree", out("write-tree"), "-p", "HEAD", "-m", "base plugin")
        out("update-ref", "HEAD", commit)
        (self.store / ".git/old-index").unlink()
        self.git("read-tree", "--reset", "-u", "HEAD")
        old = self.snapshot()
        reply = self.setup("adopt")
        self.assertTrue(reply["ok"], reply)
        self.assertEqual(self.snapshot(), old)
        info = self.board("info")
        self.assertTrue(info["ok"], info)
        self.assertEqual(info["counts"]["waiting-on-user"], 1)
        self.assertEqual([c["id"] for c in self.board("list")["cards"]], [card["id"]])

    def test_unverifiable_store_is_neither_adopted_nor_replaced(self):
        before = self.make_store(cards=1)
        (self.store / ".board-id").write_text("not an identity\n")
        self.assertEqual(self.setup("probe")["store"], "invalid")
        for mode in ((), ("adopt",)):
            with self.subTest(mode=mode):
                reply = self.setup(*mode)
                self.assertFalse(reply["ok"])
                self.assertEqual(self.plugins(), [])
        self.assertEqual(self.git("rev-parse", "HEAD"), before["rev"])
        self.assertEqual((self.store / ".board-id").read_text(), "not an identity\n")

    def test_link_takes_no_option_before_the_path(self):
        with self.assertRaises(subprocess.CalledProcessError) as raised:
            self.herdr_cli("plugin", "link", "--enabled", str(self.home))
        self.assertIn("unknown option", raised.exception.stderr)
        self.assertTrue(self.setup()["ok"])


if __name__ == "__main__":
    unittest.main()
