"""hd236 slice 2: an OpenCode permission dialog is the card, and it gets one id."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"

#: The real shape, rebuilt from the brief with made-up text.
DIALOG = (
    "△ Permission required\n"
    "$ cd /srv/app && git push origin main\n"
    " Allow once   Always allow   Reject\n"
    "──────────────────────────────────────────\n"
)

#: An agent's own notes above that dialog: prose, not a question.
NOTES = (
    "Notes for this task:\n"
    "- Close a card only with a `verified:` note that names the evidence.\n"
    "- Never report on a file you did not open.\n"
)


class OpenCodeDialog(unittest.TestCase):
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

    def pane(self, status="blocked", agent="opencode"):
        return dict(agent=agent, tab_id="t", pane_id="p", agent_status=status, revision=1)

    def test_the_dialog_is_the_question_and_notes_are_not_options(self):
        found = self.a.question(self.pane(), NOTES + DIALOG)
        self.assertIsNotNone(found)
        self.assertIn("Permission required", found["question"])
        self.assertEqual(["Allow once", "Always allow", "Reject"], found["options"])

    def test_user_prose_above_a_dialog_is_never_taken_for_the_question(self):
        """The reported fault: a quoted brief line became the question and its
        '- ' bullets became options."""
        found = self.a.question(self.pane(), NOTES + DIALOG)
        self.assertNotIn("Notes for this task", found["question"])
        for choice in found["options"]:
            self.assertNotIn("verified:", choice)
            self.assertFalse(choice.startswith("- "))

    def test_a_line_ending_in_a_colon_with_one_bullet_is_not_a_question(self):
        """With no dialog on screen that prose is nothing at all."""
        text = ("Notes for this task:\n"
                "- Close a card only with a `verified:` note\n❯")
        self.assertIsNone(self.a.question(self.pane("done"), text))

    def test_one_screen_keeps_one_id_across_a_spinner(self):
        """Four ids appeared within three minutes for one OpenCode dialog; only
        the spinner changed. The id must not move when nothing meaningful does."""
        base = NOTES + DIALOG
        first = self.a.question(self.pane(), base)
        second = self.a.question(self.pane(), base.replace(
            "git push origin main", "git push origin main   ◐"))
        self.assertEqual(first["digest"], second["digest"])

    def test_always_allow_is_never_the_recommended_choice(self):
        found = self.a.question(self.pane(), NOTES + DIALOG)
        self.assertNotEqual("Always allow", found["options"][0])

    def test_no_prose_question_while_a_dialog_is_open(self):
        text = NOTES + DIALOG + "\nNeed anything else?\n"
        found = self.a.question(self.pane(), text)
        self.assertIn("Permission required", found["question"])


if __name__ == "__main__":
    unittest.main()
