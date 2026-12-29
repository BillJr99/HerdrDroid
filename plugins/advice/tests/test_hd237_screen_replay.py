"""hd237: the sanitized wrong-card screens replay through the advice plugin.

Each fixture under app/src/test/resources/screens/opencode/derived-2.3.7-wrong-card/
has a .expect pinning the card the app shows; this runner feeds the same screen to the
plugin and requires the same option labels, in order, so a plugin change cannot quietly
change what the user is offered.
"""
import importlib.util
from pathlib import Path
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"
FIXTURES = Path(__file__).resolve().parents[3] / "app/src/test/resources/screens/opencode/derived-2.3.7-wrong-card"


class ScreenReplay(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.file = Path(cls.tmp.name) / "advice.py"
        src = SOURCE.read_text().replace("Path(pwd.getpwuid(os.getuid()).pw_dir)", "Path(__file__).parent")
        cls.file.write_text(src)
        (cls.file.parent / "private_panes.py").write_text(SOURCE.with_name("private_panes.py").read_text())
        spec = importlib.util.spec_from_file_location("fixture", cls.file)
        cls.a = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.a)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def pane(self, status="blocked"):
        return dict(agent="opencode", tab_id="t", pane_id="p", agent_status=status, revision=1)

    def test_every_sanitized_screen_gives_the_plugin_the_pinned_options(self):
        files = sorted(FIXTURES.glob("*.txt"))
        self.assertTrue(files, "no sanitized wrong-card screens found")
        for f in files:
            with self.subTest(f.name):
                expect = f.with_name(f.stem + ".expect")
                self.assertTrue(expect.is_file(), f"{f.name}: no {expect.name}")
                want = next((l.split(": ", 1)[1] for l in expect.read_text().splitlines()
                             if l.startswith("options: ")), None)
                self.assertIsNotNone(want, f"{f.name}: the expect file names no options")
                found = self.a.question(self.pane(), f.read_text())
                self.assertIsNotNone(found, f"{f.name}: the plugin missed the dialog")
                self.assertEqual(want.split(" | "), found["options"],
                                 f"{f.name}: the plugin offers different options")


if __name__ == "__main__":
    unittest.main()
