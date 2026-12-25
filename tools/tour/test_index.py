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


if __name__ == "__main__":
    unittest.main()
