"""hd236: the private list comes from the server's pane setup file, and the two commands report and change it.

Every case uses a temporary copy of advice.py with HOME pointed at a temporary folder, so the real
~/.config/herdr/agent-startup.json is never read or written.
"""
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"
CASES = Path(__file__).resolve().parent / "private_cases.json"


class Base(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.file = self.root / "advice.py"
        src = SOURCE.read_text().replace("Path(pwd.getpwuid(os.getuid()).pw_dir)", "Path(__file__).parent")
        src = src.replace("for d in BINS + SYSTEM", "for d in BINS")
        # The module sits beside advice.py; the copy must find its own.
        self.file.write_text(src)
        (self.root / "private_panes.py").write_text(
            (SOURCE.parent / "private_panes.py").read_text())
        spec = importlib.util.spec_from_file_location("fixture", self.file)
        self.a = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.a)
        self.assertEqual(self.a.HOME, self.root)

    def write_setup(self, obj):
        p = self.a.STARTUP
        if obj is None:
            if p.exists():
                p.unlink()
            return
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(obj))


class PrivateCommand(Base):
    def test_get_with_no_file_says_all_public(self):
        """Point 1 and 13: no file, nothing private."""
        out = self.a.execute("private-get", {})
        self.assertTrue(out["ok"])
        self.assertEqual({"names": [], "panes": [], "state": "all-public", "error": ""},
                         {k: out[k] for k in ("names", "panes", "state", "error")})

    def test_get_reports_the_two_lists(self):
        self.write_setup(dict(agents={"hermes": {}, "writer": {}}, never_open=["hermes"], private_panes=["pane-1"]))
        out = self.a.execute("private-get", {})
        self.assertTrue(out["ok"])
        self.assertEqual(["hermes"], out["names"])
        self.assertEqual(["pane-1"], out["panes"])
        self.assertEqual("some-private", out["state"])

    def test_get_on_a_broken_file_is_unreadable_not_empty(self):
        """Point 6 and 13."""
        self.a.STARTUP.parent.mkdir(parents=True, exist_ok=True)
        self.a.STARTUP.write_text("{not json")
        out = self.a.execute("private-get", {})
        self.assertFalse(out["ok"])
        self.assertEqual([], out["names"])
        self.assertEqual("unreadable", out["state"])
        self.assertTrue(out["error"])

    def test_set_marks_one_name(self):
        """Point 12 and 15: create with never_open only."""
        out = self.a.execute("private-set", {"name": "hermes"})
        self.assertTrue(out["ok"], out)
        self.assertEqual("hermes", out["changed"])
        self.assertEqual(["hermes"], out["names"])
        data = json.loads(self.a.STARTUP.read_text())
        self.assertEqual({"never_open": ["hermes"]}, data)

    def test_set_keeps_every_other_key_and_its_order(self):
        self.write_setup(dict(mode="always", agents={"writer": {}}, never_open=["writer"], extra=[1, 2]))
        out = self.a.execute("private-set", {"name": "hermes", "on": True})
        self.assertTrue(out["ok"], out)
        data = json.loads(self.a.STARTUP.read_text())
        self.assertEqual(["mode", "agents", "never_open", "extra"], list(data.keys()))
        self.assertEqual(["writer", "hermes"], data["never_open"])
        self.assertEqual([1, 2], data["extra"])

    def test_set_turning_off_removes_it(self):
        self.write_setup(dict(never_open=["writer", "hermes"]))
        out = self.a.execute("private-set", {"name": "writer", "on": False})
        self.assertTrue(out["ok"], out)
        self.assertEqual(["hermes"], out["names"])

    def test_set_on_a_pane_id_uses_the_extra_key(self):
        """Point 9 and 15: pane ids live in an optional key old versions ignore."""
        out = self.a.execute("private-set", {"pane": "pane-7f3a"})
        self.assertTrue(out["ok"], out)
        self.assertEqual({"private_panes": ["pane-7f3a"]}, json.loads(self.a.STARTUP.read_text()))

    def test_set_refuses_both_or_neither(self):
        for bad in ({}, {"name": "a", "pane": "b"}, {"name": "bad name!"}, {"pane": "pane-x", "on": "yes"}):
            with self.subTest(bad=bad):
                out = self.a.execute("private-set", dict(bad))
                self.assertFalse(out["ok"])
                self.assertTrue(out["error"])

    def test_set_leaves_a_broken_file_alone(self):
        self.a.STARTUP.parent.mkdir(parents=True, exist_ok=True)
        self.a.STARTUP.write_text("{not json")
        before = self.a.STARTUP.read_bytes()
        out = self.a.execute("private-set", {"name": "hermes"})
        self.assertFalse(out["ok"])
        self.assertEqual(before, self.a.STARTUP.read_bytes())


class AllowedFromTheFile(Base):
    def pane(self, agent="claude", tab="t", label="", pane_id=""):
        return dict(agent=agent, tab=tab, label=label, pane_id=pane_id, agent_status="idle")

    def setUp(self):
        super().setUp()
        self.cfg = dict(mode="always", agents=["lead", "writer"])
        self.write_setup(dict(agents={"lead": {}, "writer": {}, "hermes": {}}))

    def test_a_marked_name_blocks_it(self):
        self.write_setup(dict(agents={"lead": {}, "writer": {}}, never_open=["writer"]))
        self.assertFalse(self.a.allowed(self.pane("writer"), self.cfg, self.a.read(self.a.STARTUP)))

    def test_a_private_server_blocks_every_pane(self):
        """The app refuses such a server; the plugin must not send what the app would not."""
        for flag in (True, "yes", 1, None):
            self.write_setup(dict(private=flag, agents={"lead": {}, "writer": {}}))
            setup = self.a.read(self.a.STARTUP)
            self.assertFalse(self.a.allowed(self.pane("writer"), self.cfg, setup), flag)
            self.assertFalse(self.a.allowed(self.pane("lead"), self.cfg, setup), flag)
            out = self.a.execute("private-get", {})
            self.assertFalse(out["ok"])
            self.assertEqual("this server is private", out["error"])
        self.write_setup(dict(private=False, agents={"lead": {}, "writer": {}}))
        self.assertTrue(self.a.allowed(self.pane("writer"), self.cfg, self.a.read(self.a.STARTUP)))

    def test_a_marked_family_blocks_the_tabs(self):
        """Point 8: hermes covers hermes-telegram."""
        self.write_setup(dict(agents={"lead": {}, "hermes": {}}, never_open=["hermes"]))
        self.assertTrue(self.a.allowed(self.pane("lead"), self.cfg, self.a.read(self.a.STARTUP)))
        self.assertFalse(self.a.allowed(self.pane("hermes", "hermes-telegram"), self.cfg, self.a.read(self.a.STARTUP)))

    def test_hermes_and_copilot_are_not_private_by_themselves(self):
        """Point 2: no name is private by itself any more."""
        self.write_setup(dict(agents={"lead": {}, "writer": {}, "copilot": {}}))
        cfg = dict(self.cfg, agents=["lead", "writer", "copilot"])
        self.assertTrue(self.a.allowed(self.pane("copilot"), cfg, self.a.read(self.a.STARTUP)))

    def test_no_file_means_all_public(self):
        """Point 2: no file at all is every pane public; the worker passes its own agent names."""
        self.write_setup(None)
        self.assertTrue(self.a.allowed(self.pane("writer"), self.cfg, dict(agents={"writer": {}})))
        self.assertFalse(self.a.allowed(self.pane("someoneelse"), self.cfg, dict(agents={"writer": {}})))

    def test_a_pane_id_mark_blocks_only_that_tab(self):
        self.write_setup(dict(agents={"lead": {}, "writer": {}}, private_panes=["pane-1"]))
        self.assertFalse(self.a.allowed(self.pane("writer", "t", "", "pane-1"), self.cfg, self.a.read(self.a.STARTUP)))
        self.assertTrue(self.a.allowed(self.pane("writer", "t2", "", "pane-2"), self.cfg, self.a.read(self.a.STARTUP)))

    def test_a_pane_outside_this_server_is_still_refused(self):
        self.assertFalse(self.a.allowed(self.pane("someoneelse"), self.cfg, self.a.read(self.a.STARTUP)))


class Table(Base):
    def test_the_shared_table_is_what_the_commands_use(self):
        table = json.loads(CASES.read_text())
        for case in table["match"]:
            with self.subTest(case=case["id"]):
                self.assertEqual(
                    case["private"],
                    self.a.private_panes.is_private(
                        case["names"], case["panes"], case["agent"], case["tab"], case["label"], case["pane"]),
                )


if __name__ == "__main__":
    unittest.main()
