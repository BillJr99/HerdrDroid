"""hd236: the pane setup file is the one source of private panes for recommendations.

Every case uses a temporary file, never the real ~/.config/herdr/agent-startup.json. The shared table of cases
lives in tests/private_cases.json and is read by the app's Kotlin test too.
"""
import importlib.util
import json
import re
from pathlib import Path
import stat
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "private_panes.py"


def load():
    spec = importlib.util.spec_from_file_location("private_panes", SOURCE)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class PrivatePanesBase(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)
        self.p = self.dir / "agent-startup.json"
        self.m = load()

    def write(self, obj):
        self.p.write_text(json.dumps(obj))

    def get(self):
        try:
            return self.m.read_private(self.p)
        except self.m.Unreadable as e:
            return e


class ReadPrivate(PrivatePanesBase):
    def test_no_file_is_all_public(self):
        """Point 1 and 13: with no file every pane is public."""
        self.assertEqual(([], []), self.get())

    def test_no_lists_is_all_public(self):
        self.write(dict(agents={"hermes": {}}))
        self.assertEqual(([], []), self.get())

    def test_the_two_keys_are_read(self):
        self.write(dict(never_open=["hermes"], private_panes=["pane-1"], agents={"hermes": {}}, mode="always"))
        names, panes = self.get()
        self.assertEqual(["hermes"], names)
        self.assertEqual(["pane-1"], panes)

    def test_a_symlinked_file_is_read_and_its_marks_count(self):
        """The server's file may be a symlink; a name mark there still covers its family."""
        target = self.dir / "real-agent-startup.json"
        target.write_text(json.dumps(dict(never_open=["hermes"], private_panes=["pane-1"])))
        self.p.symlink_to(target)
        self.assertEqual((["hermes"], ["pane-1"]), self.get())
        self.assertTrue(self.m.is_private(*self.get(), "hermes-telegram", "", "", ""))
        self.assertFalse(self.m.is_private(*self.get(), "claude", "", "", ""))

    def test_a_symlink_that_points_nowhere_is_unreadable(self):
        """The marks were in the file that is gone, so nothing may count as public."""
        self.p.symlink_to(self.dir / "gone.json")
        with self.assertRaises(self.m.Unreadable):
            self.m.read_private(self.p)

    def test_a_broken_list_is_unreadable_not_empty(self):
        """Point 6 and 13: broken is not "not set"."""
        for bad in ("hermes", [1], ["bad name!"], {"a": 1}):
            with self.subTest(bad=bad):
                self.write(dict(never_open=bad))
                self.assertIsInstance(self.get(), self.m.Unreadable)
                self.write(dict(private_panes=bad))
                self.assertIsInstance(self.get(), self.m.Unreadable)

    def test_broken_json_is_unreadable(self):
        self.p.write_text("{not json")
        self.assertIsInstance(self.get(), self.m.Unreadable)

    def test_a_directory_in_place_of_the_file_is_unreadable(self):
        self.p.mkdir()
        self.assertIsInstance(self.get(), self.m.Unreadable)


class Matching(PrivatePanesBase):
    def setUp(self):
        super().setUp()
        self.write(dict(never_open=["hermes", "writer"], private_panes=["pane-7f3a"]))

    def test_name_tab_label_and_family(self):
        """Point 5 and 8: agent, tab or label, ignoring case, and NAME covers NAME-something."""
        cases = [
            ("hermes", "", "", "", True),
            ("hERMES", "", "", "", True),
            ("", "Hermes-Telegram", "", "", True),
            ("", "", "hermes-telegram", "", True),
            ("hermes-telegram", "", "", "", True),
            ("writer", "", "", "", True),
            ("", "WRITER-work", "", "", True),
            ("claude", "lead", "", "", False),
            ("hermesx", "", "", "", False),
            ("copilot", "", "", "", False),
        ]
        for agent, tab, label, pane_id, want in cases:
            with self.subTest(agent=agent, tab=tab, label=label):
                names, panes = self.get()
                self.assertEqual(want, self.m.is_private(names, panes, agent, tab, label, pane_id))

    def test_a_pane_id_covers_only_that_tab(self):
        """Point 9: a mark on one tab does not make the whole program private."""
        # Only a pane id is marked here, so the writer name itself stays public.
        self.write(dict(private_panes=["pane-7f3a"]))
        names, panes = self.get()
        self.assertTrue(self.m.is_private(names, panes, "writer", "t", "Renamed", "pane-7f3a"))
        self.assertFalse(self.m.is_private(names, panes, "writer", "t2", "Other", "pane-aaaa"))
        self.assertFalse(self.m.is_private(names, panes, "writer", "t2", "Other", ""))

    def test_families_names_what_a_mark_covers_now(self):
        names, _ = self.get()
        self.assertEqual(["hermes"], self.m.families(names, [], "hermes", "", "hermes-telegram"))
        self.assertEqual(["pane:abc"], self.m.families([], "writer", "t", "", "abc", pane_ids=["abc"]))


class WritePrivate(PrivatePanesBase):
    def setUp(self):
        super().setUp()
        self.calls = 0

    def roundtrip(self, **kw):
        ok, err, names, panes = self.m.set_private(kw.pop("name", ""), kw.pop("pane", ""), kw.pop("on", True), path=self.p)
        return ok, err, names, panes

    def test_first_mark_creates_the_file_with_just_that_key(self):
        """Point 13: the first mark creates it with never_open only."""
        ok, err, names, panes = self.roundtrip(name="hermes")
        self.assertTrue(ok, err)
        self.assertEqual([], [])
        self.assertEqual({"never_open": ["hermes"]}, json.loads(self.p.read_text()))
        self.assertFalse((self.p.parent / (self.p.name + ".tmp")).exists())

    def test_an_unknown_key_survives_in_order(self):
        """Point 12: keep every other key and its order."""
        self.write(dict(mode="always", agents={"writer": {}}, never_open=["writer"]))
        ok, err, _, _ = self.roundtrip(name="hermes")
        self.assertTrue(ok, err)
        data = json.loads(self.p.read_text())
        self.assertEqual(["mode", "agents", "never_open"], list(data.keys()))
        self.assertEqual(["writer", "hermes"], data["never_open"])

    def test_turning_off_removes_only_that_name(self):
        self.write(dict(never_open=["writer", "hermes"]))
        ok, err, names, _ = self.roundtrip(name="writer", on=False)
        self.assertTrue(ok, err)
        self.assertEqual(["hermes"], names)

    def test_a_mark_on_a_pane_id_uses_the_other_key(self):
        ok, err, names, panes = self.roundtrip(pane="pane-7f3a", on=True)
        self.assertTrue(ok, err)
        self.assertEqual([], names)
        self.assertEqual(["pane-7f3a"], panes)
        self.assertEqual({"private_panes": ["pane-7f3a"]}, json.loads(self.p.read_text()))

    def test_a_change_someone_else_made_in_between_is_kept(self):
        """Point 12: apply the one change to the new content."""
        self.write(dict(never_open=["writer"], agents={"writer": {}}))
        # A second writer adds hermes while this call holds no lock yet.
        def race():
            self.write(dict(never_open=["writer", "copilot"], agents={"writer": {}}))

        original = self.m._read_raw

        def hooked(path):
            data = original(path)
            race()
            return data

        self.m._read_raw = hooked
        ok, err, names, _ = self.roundtrip(name="hermes")
        self.assertTrue(ok, err)
        self.assertIn("copilot", names)
        self.assertIn("hermes", names)

    def test_a_symlink_stays_a_symlink_and_points_at_the_new_content(self):
        """Point 12: follow a symlink instead of replacing it."""
        target = self.dir / "real.json"
        target.write_text(json.dumps(dict(never_open=[])))
        self.p.symlink_to(target)
        ok, err, names, _ = self.roundtrip(name="hermes")
        self.assertTrue(ok, err)
        self.assertTrue(self.p.is_symlink(), "the link itself must survive")
        self.assertEqual(target, self.p.resolve())
        self.assertEqual(["hermes"], json.loads(target.read_text())["never_open"])

    def test_the_file_mode_is_kept_after_a_write(self):
        """Point 12: same owner and mode after the rename."""
        self.write(dict(never_open=[], keep=1))
        self.p.chmod(0o600)
        ok, err, _, _ = self.roundtrip(name="hermes")
        self.assertTrue(ok, err)
        self.assertEqual(0o600, stat.S_IMODE(self.p.stat().st_mode))

    def test_other_keys_keep_their_order_exactly(self):
        """Point 12: the bytes around the changed key are not reordered or reformatted away."""
        before = '{\n  "mode": "always",\n  "agents": {"writer": {}},\n  "never_open": ["writer"],\n  "zz": [1]\n}\n'
        self.p.write_text(before)
        ok, err, _, _ = self.roundtrip(name="hermes")
        self.assertTrue(ok, err)
        keys = re.findall(r'^  "([a-z_]+)":', self.p.read_text(), re.M)
        self.assertEqual(["mode", "agents", "never_open", "zz"], keys)
        self.assertEqual("always", json.loads(self.p.read_text())["mode"])
        self.assertEqual([1], json.loads(self.p.read_text())["zz"])

    def test_a_write_leaves_a_dangling_setup_link_alone(self):
        target = self.dir / "gone.json"
        self.p.symlink_to(target)
        ok, _, _, _ = self.roundtrip(name="writer")
        self.assertFalse(ok)
        self.assertFalse(target.exists())

    def test_a_backup_cannot_overwrite_another_file(self):
        self.write(dict(never_open=[]))
        target = self.dir / "unrelated"
        target.write_text("leave alone")
        backup = self.p.with_name(self.p.name + ".bak")
        backup.symlink_to(target)
        ok, err, _, _ = self.roundtrip(name="writer")
        self.assertTrue(ok, err)
        self.assertEqual("leave alone", target.read_text())
        self.assertEqual(0o600, stat.S_IMODE(backup.stat().st_mode))

    def test_a_backup_copy_is_left(self):
        self.write(dict(never_open=[]))
        self.roundtrip(name="hermes")
        self.assertTrue(self.p.with_name(self.p.name + ".bak").exists())

    def test_a_failed_write_changes_nothing(self):
        """Point 12: write failed leaves the file alone."""
        self.write(dict(never_open=[]))
        before = self.p.read_bytes()
        self.p.chmod(0o444)
        self.p.parent.chmod(0o555)
        try:
            ok, err, _, _ = self.roundtrip(name="hermes")
            self.assertFalse(ok)
            self.assertTrue(err)
            self.assertEqual(before, self.p.read_bytes())
        finally:
            self.p.parent.chmod(0o755)

    def test_a_broken_file_is_not_written(self):
        """Point 13: broken file changes nothing."""
        self.p.write_text("{not json")
        ok, err, _, _ = self.roundtrip(name="hermes")
        self.assertFalse(ok)
        self.assertTrue(err)
        self.assertEqual("{not json", self.p.read_text())


class TwoWriters(PrivatePanesBase):
    def test_two_writers_do_not_lose_each_other(self):
        """Point 12: two writers at once."""
        self.write(dict(never_open=[], agents={"writer": {}, "lead": {}}))
        errs = []

        def one():
            try:
                self.m.set_private("writer", "", True, path=self.p)
            except Exception as e:  # pragma: no cover
                errs.append(e)

        import threading
        ts = [threading.Thread(target=one) for _ in range(4)]
        for t in ts:
            t.start()
        for t in ts:
            t.join(20)
        self.assertEqual([], errs)
        names, _ = self.get()
        self.assertEqual(1, len([n for n in names if n.lower() == "writer"]))


class Table(PrivatePanesBase):
    def test_the_shared_table_agrees_with_the_module(self):
        """The app's Kotlin test reads the same cases; this keeps them honest."""
        table = json.loads((Path(__file__).resolve().parent / "private_cases.json").read_text())
        for case in table["match"]:
            with self.subTest(case=case["id"]):
                self.assertEqual(
                    case["private"],
                    self.m.is_private(case["names"], case["panes"], case["agent"], case["tab"], case["label"], case["pane"]),
                )


if __name__ == "__main__":
    unittest.main()
