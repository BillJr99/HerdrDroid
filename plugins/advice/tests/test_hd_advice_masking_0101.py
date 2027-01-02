"""Shared command masking table: the app and the plugin decide alike (2.3.24)."""
import importlib.util
import json
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parent / "advice.py"


def load():
    spec = importlib.util.spec_from_file_location("advice_masking", SOURCE)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


a = load()


def row(**kw):
    base = dict(pane="writer", tab="t2", agent="other", cwd="/work", reason="Clean", summary="Run it",
                id="R-1", digest="a" * 64, command="look", status="open", cut=False, masked=False)
    base.update(kw)
    return base


class SharedMaskingTable(unittest.TestCase):
    def test_table(self):
        table = json.loads((HERE / "masking-commands.json").read_text(encoding="utf-8"))
        for command in table["whole"]:
            got = a.request(row(command=command))
            self.assertIsNotNone(got)
            self.assertFalse(got["masked"], "a word alone hid: %r" % command)
            self.assertEqual(command, got["command"])
        for case in table["hide"]:
            got = a.request(row(command=case["command"]))
            self.assertIsNotNone(got)
            self.assertTrue(got["masked"], "secret value not masked: %r" % case["command"])
            self.assertNotIn(case["value"], got["command"])
            self.assertIn(case["keep"], got["command"])
            # The value is masked, never the whole command replaced by one sentence.
            self.assertNotEqual(got["command"], "the command is masked")


if __name__ == "__main__":
    unittest.main()
