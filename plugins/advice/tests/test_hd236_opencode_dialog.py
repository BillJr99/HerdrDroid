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

    def test_permission_owns_wrapped_command_below_notes(self):
        frame = ("  ┃  △ Permission required\n  ┃\n  ┃  $ git log\n"
                 "  ┃  --oneline\n  ┃  --stat\n  ┃\n"
                 "  ┃   Allow once   Always allow   Reject       ctrl+f fullscreen  ⇆ select  enter confirm\n  ┃\n")
        expected = self.a.question(self.pane(), frame)
        self.assertEqual("Permission required git log --oneline --stat", expected["question"])
        self.assertEqual(["Allow once", "Always allow", "Reject"], expected["options"])
        for count in (3, 7):
            notes = (f"     - Reviewed {count} samples with\n       several formats\n"
                     "     - Read the report\n     - Updated the index\n\n"
                     "  ┃  ⠦ git log …\n  ┃\n     press ctrl+b to move running work to the background\n")
            self.assertEqual(expected, self.a.question(self.pane(), notes + frame))

    def test_opencode_note_bullets_are_not_a_selector(self):
        notes = "• Review notes\n- Read the index\n- Which samples changed?"
        self.assertIsNone(self.a.question(self.pane("done"), notes))

    def test_bullets_leave_a_wrapped_question_for_typing(self):
        pane = self.pane("done")
        permission = self.a.question(pane, DIALOG)
        for lead in ("Which one do\nyou want?", "Review notes"):
            text = "• " + lead + "\n- Alpha\n- Beta\n"
            self.assertEqual(permission, self.a.question(pane, text + DIALOG))
            found = self.a.question(pane, text)
            self.assertEqual(found, self.a.question(pane, text[2:]))
            self.assertEqual(found, self.a.question(pane, text.replace("- ", "• ")))
            if lead.endswith("?"):
                self.assertIsNotNone(found)
                self.assertEqual("Which one do you want?", found["question"])
                self.assertEqual([], found["options"])
            else:
                self.assertIsNone(found)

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

    def test_tips_heading_with_one_bullet_is_not_a_question(self):
        """hd238: an agent's log text 'Tips for this brief (NAME):' with one bullet is prose,
        and the real permission prompt under it still opens its card."""
        tips = ("  ┃  Tips for this brief (sample-tips):\n"
                "  ┃  - Close a card only with a `verified:` note that names the evidence.\n"
                "  ┃\n")
        self.assertIsNone(self.a.question(self.pane("done"), tips))
        self.assertIsNone(self.a.question(self.pane("blocked"), tips))
        found = self.a.question(self.pane(), tips + DIALOG)
        self.assertIsNotNone(found)
        self.assertIn("Permission required", found["question"])
        self.assertEqual(["Allow once", "Always allow", "Reject"], found["options"])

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
        self.assertIsNone(found)


if __name__ == "__main__":
    unittest.main()
