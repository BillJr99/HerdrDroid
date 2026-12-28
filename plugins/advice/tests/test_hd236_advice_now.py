"""hd236 slice 4, part A: dialogs are read from the screen, not only herdr's status."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"


class Dialog(unittest.TestCase):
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

    def pane(self, status="done", agent="pi"):
        return dict(agent=agent, tab_id="t", pane_id="p", agent_status=status, revision=1)

    # --- A6: a command echo or a spinner is never a question ------------------

    def test_a_command_echo_is_not_a_question_whatever_the_status_says(self):
        """The reported bug: pi-tmp2 ran a heredoc, the app showed '$ cd ...' as a
        question with a text box because herdr still said done."""
        echo = ("$ cd /srv/app && python3 - <<'EOF'\n"
                "import re\n"
                "print(re.findall(r'\\d+', open('log.txt').read()))\n"
                "EOF\n"
                "\x1b[38;5;10m●\x1b[0m Working…")
        for status in ("done", "idle", "blocked"):
            with self.subTest(status=status):
                self.assertIsNone(self.a.question(self.pane(status), echo))

    def test_a_working_spinner_is_not_a_question(self):
        for status in ("done", "idle"):
            with self.subTest(status=status):
                self.assertIsNone(self.a.question(
                    self.pane(status),
                    "● Running the test suite…\n  ✓ parser  ✓ lexer\n❯"))

    def test_tool_output_with_a_question_mark_is_not_a_question(self):
        self.assertIsNone(self.a.question(
            self.pane("done"), "tests: 12 passed, 1 failed?\n> Build finished\n❯"))

    # --- A1/A3: options without bullets, and an unreadable dialog -------------

    def test_pi_yes_no_without_bullets_becomes_options_when_blocked(self):
        found = self.a.question(self.pane("blocked", "pi"),
                                "Approve the change?\n  Yes\n→ No\n↑↓ navigate  enter select")
        self.assertIsNotNone(found)
        self.assertEqual("Approve the change?", found["question"])
        self.assertEqual(["Yes", "No"], found["options"])

    def test_an_arrow_only_choice_still_captures(self):
        found = self.a.question(self.pane("blocked"),
                                "Which one?\n❯ Continue\n  Cancel\n──────────")
        self.assertIsNotNone(found)
        self.assertEqual(["Continue", "Cancel"], found["options"])

    # --- A1/A2: the screen decides, and a changed screen is re-read ----------

    def test_a_dialog_on_screen_is_treated_as_blocked_even_when_done(self):
        """The user's report: herdr said done for 30 min while pi showed Working."""
        w = self.a.Worker.__new__(self.a.Worker)
        pane = dict(self.pane("done", "pi"), agent_status="done")
        text = "Approve the change?\n  Yes\n→ No\n↑↓ navigate  enter select"
        # The dialog detector must say blocked from the screen alone.
        self.assertTrue(self.a.dialog_open(pane, text))

    def test_no_dialog_means_not_blocked(self):
        self.assertFalse(self.a.dialog_open(self.pane("done", "pi"),
                                            "Working.\nNeed anything else?\n❯"))

    def test_a_restarted_agent_showing_work_is_not_read_as_a_dialog(self):
        """Status done, screen Working: no question and no advice sent."""
        text = "\x1b[38;5;10m●\x1b[0m Working…\n  ✓ parser\n❯"
        self.assertFalse(self.a.dialog_open(self.pane("done", "pi"), text))
        self.assertIsNone(self.a.question(dict(self.pane("done", "pi"), agent_status="blocked"), text))

    def test_a_command_echo_with_a_bullet_is_not_a_dialog(self):
        echo = "$ cd /srv/app && make test\n● build ok\n❯"
        self.assertFalse(self.a.dialog_open(self.pane("done"), echo))

    def test_prose_ending_in_a_question_mark_still_yields_nothing(self):
        """Slice 3 stays fixed: no list, no bullet, no question."""
        self.assertIsNone(self.a.question(self.pane("done", "pi"),
                                           "Working.\nNeed anything else?\n❯"))


if __name__ == "__main__":
    unittest.main()
