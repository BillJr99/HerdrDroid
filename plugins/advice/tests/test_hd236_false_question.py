"""hd236: a screen that merely ends in a question mark is not a question."""
import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"


class FalseQuestion(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.file = self.root / "advice.py"
        src = SOURCE.read_text().replace("Path(pwd.getpwuid(os.getuid()).pw_dir)", "Path(__file__).parent")
        # advice.py imports private_panes from beside it; a lone copy needs the sibling too.
        self.file.parent.joinpath("private_panes.py").write_text((SOURCE.parent / "private_panes.py").read_text())
        self.file.write_text(src)
        spec = importlib.util.spec_from_file_location("fixture", self.file)
        self.a = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.a)

    def pane(self, status="idle", agent="claude"):
        return dict(agent=agent, tab_id="t", pane_id="p", agent_status=status, revision=1)

    # --- screens that must NOT be captured as questions ------------------------

    def test_a_plain_line_ending_in_a_question_mark_is_not_a_question(self):
        """The brief's example: an assistant's own prose ending in '?'."""
        for text in ("Running.\nNeed anything else?\n❯",
                     "I can do that.\nShall I continue?\n❯",
                     "Done.\nWant me to commit this?\n❯"):
            with self.subTest(text=text):
                self.assertIsNone(self.a.question(self.pane(), text))

    def test_an_unfinished_question_is_not_a_question(self):
        """A trailing '?' whose line is still being typed has no options yet."""
        self.assertIsNone(self.a.question(self.pane(), "Which one?\n❯"))

    def test_a_question_mark_inside_a_sentence_is_not_a_question(self):
        for text in ("Why did it fail? Check the log.\n❯",
                     "Note: the plan said 4 files?\n❯"):
            with self.subTest(text=text):
                self.assertIsNone(self.a.question(self.pane(), text))

    # --- screens that must still be captured ---------------------------------

    def test_a_real_choice_still_captures(self):
        text = "Which next?\n1. Read the plan now\n2. Wait\n────────────────────"
        found = self.a.question(self.pane("blocked"), text)
        self.assertIsNotNone(found)
        self.assertEqual("Which next?", found["question"])
        self.assertEqual(["Read the plan now", "Wait"], found["options"])

    def test_clear_ignores_a_screen_with_no_selectable_question(self):
        """clear() must not treat trailing prose as a question to offer."""
        own = set()
        text = "Running.\nNeed anything else?\n❯"
        self.assertFalse(self.a.clear(text, self.pane(), "always", own))


if __name__ == "__main__":
    unittest.main()
