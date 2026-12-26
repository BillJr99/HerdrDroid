"""python3 -I tools/tour/test_index.py"""
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent


class Index(unittest.TestCase):
    def test_crash_offer_in_the_split_tour_index(self):
        with tempfile.TemporaryDirectory() as d:
            parts = Path(d, "parts")
            for n, (size, font) in enumerate([("320dp", 1.0), ("411dp", 2.0)]):
                part = parts / f"tour-{n}" / "device"
                part.mkdir(parents=True)
                name = f"crash-offer-{n}.png"
                (part / name).write_bytes(b"picture")
                row = dict(scene="crash-offer", part="report", size=size, dark=False, font=font,
                           kind="picture", text="crash report 1", file=name, looks=[])
                (part / "crash-offer.jsonl").write_text(json.dumps(row) + "\n")
            subprocess.run([sys.executable, "-I", HERE / "index.py", parts, Path(d, "out")], check=True)
            index = Path(d, "out", "INDEX.md").read_text()
            for detail in ("320dp | light | 1.0", "411dp | light | 2.0"):
                self.assertIn("crash-offer | report | crash report 1 | " + detail, index)

    def test_every_picture_and_failure_is_listed(self):
        with tempfile.TemporaryDirectory() as d:
            part = Path(d, "parts", "tour-1", "device")
            part.mkdir(parents=True)
            (part / "chat-01.png").write_bytes(b"picture")
            base = {"scene": "chat", "part": "send", "size": "411dp", "dark": False, "font": 1.0}
            (part / "chat.jsonl").write_text("".join(json.dumps({**base, **x}) + "\n" for x in (
                {"kind": "picture", "text": "sent", "file": "chat-01.png", "looks": ["target 40x40 dp: a|b"]},
                {"kind": "failed", "text": "two\nlines"}, {"kind": "arrived", "text": "the message"})))
            subprocess.run([sys.executable, "-I", HERE / "index.py", Path(d, "parts"), Path(d, "out")], check=True)
            index = Path(d, "out", "INDEX.md").read_text()
            self.assertIn("1 pictures of 1 scenes", index)
            self.assertIn("- chat, send (411dp, 1.0): two lines", index)
            self.assertIn("| chat-01.png | chat | send | sent | 411dp | light | 1.0 | target 40x40 dp: a/b |", index)
            self.assertEqual(b"picture", Path(d, "out", "chat-01.png").read_bytes())

    def test_the_times_of_two_versions_stand_side_by_side(self):
        with tempfile.TemporaryDirectory() as d:
            for name, ms in (("before-1", 90), ("now-1", 80), ("before-2", 95), ("now-2", 85)):
                Path(d, "speed-%s.txt" % name).write_text(json.dumps({"way": "open Usage", "first": 99, "middle": ms, "longest": 120, "gap": 3}) + "\n")
            out = subprocess.run([sys.executable, "-I", HERE / "speed.py", *Path(d).iterdir()], check=True, capture_output=True, text=True).stdout.splitlines()
            self.assertEqual("| ms: middle (longest) | before 1 | now 1 | before 2 | now 2 |", out[0])
            self.assertEqual("| open Usage | 90 (120) | 80 (120) | 95 (120) | 85 (120) |", out[2])




class CheckParts(unittest.TestCase):
    """check_parts.py fails when a part is missing, or a check is missing or double (docs/tour.md)."""

    def setUp(self):
        import importlib.util
        spec = importlib.util.spec_from_file_location("check_parts", HERE / "check_parts.py")
        if spec is None:
            raise ImportError(f"Could not load check_parts from {HERE / 'check_parts.py'}")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        self.expected = module.EXPECTED
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.parts = Path(self.dir.name, "parts")
        for name in self.expected:
            (self.parts / name).mkdir(parents=True)

    def run_check(self, before):
        return subprocess.run([sys.executable, "-I", HERE / "check_parts.py", before, self.parts], capture_output=True, text=True)

    @staticmethod
    def record(scene, part):
        return json.dumps({"scene": scene, "part": part, "kind": "passed", "text": "1 ms", "size": "411dp", "dark": False, "font": 1}) + "\n"

    def test_the_same_parts_pass(self):
        before = Path(self.dir.name, "before.txt")
        before.write_text("# a comment\nchat|send|411dp|False|1\nchat|menu|411dp|False|1\n")
        (self.parts / self.expected[0] / "chat.jsonl").write_text(self.record("chat", "send") + self.record("chat", "menu"))
        out = self.run_check(before)
        self.assertEqual(0, out.returncode, out.stdout + out.stderr)
        self.assertIn("2 checks in the list, 2 found", out.stdout)

    def test_a_missing_check_fails(self):
        before = Path(self.dir.name, "before.txt")
        before.write_text("chat|send|411dp|False|1\nchat|menu|411dp|False|1\n")
        (self.parts / self.expected[0] / "chat.jsonl").write_text(self.record("chat", "send"))
        out = self.run_check(before)
        self.assertEqual(1, out.returncode)
        self.assertIn("missing 1x: chat|menu", out.stdout)

    def test_a_double_check_fails(self):
        before = Path(self.dir.name, "before.txt")
        before.write_text("chat|send|411dp|False|1\n")
        (self.parts / self.expected[0] / "chat.jsonl").write_text(self.record("chat", "send") + self.record("chat", "send"))
        out = self.run_check(before)
        self.assertEqual(1, out.returncode)
        self.assertIn("double 1x: chat|send", out.stdout)

    def test_a_missing_artifact_fails(self):
        before = Path(self.dir.name, "before.txt")
        before.write_text("")
        import shutil
        shutil.rmtree(self.parts / self.expected[3])
        out = self.run_check(before)
        self.assertEqual(1, out.returncode)
        self.assertIn(f"the part {self.expected[3]} is missing", out.stdout)

    def test_the_list_is_the_one_of_the_run(self):
        lines = [l for l in (HERE / "parts-before.txt").read_text().splitlines() if l and not l.startswith("#")]
        self.assertEqual(857, len(lines))
        self.assertTrue(all(l.count("|") == 4 for l in lines))


if __name__ == "__main__":
    unittest.main()

    def test_a_new_check_passes(self):
        """A check found once that is NOT in parts-before.txt should print a message
        and not fail the run (docs/tour.md)."""
        before = Path(self.dir.name, "before.txt")
        before.write_text("# a comment\\nchat|send|411dp|False|1\\n")
        # Add a new check that's not in the wanted list, exactly once
        (self.parts / self.expected[0] / "chat.jsonl").write_text(
            self.record("chat", "new-check") + self.record("chat", "menu")
        )
        out = self.run_check(before)
        # Should not fail (returncode 0)
        self.assertEqual(0, out.returncode, out.stdout + out.stderr)
        # Should print the new check message
        self.assertIn("new check: chat|new-check|411dp|False|1", out.stdout)
