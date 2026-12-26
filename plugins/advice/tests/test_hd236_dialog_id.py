"""hd236 review fixes: a permission dialog is about its command, and an unknown
OpenCode choice is asked about, not silently dropped."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "advice.py"


class DialogId(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.file = root / "advice.py"
        src = SOURCE.read_text().replace("Path(pwd.getpwuid(os.getuid()).pw_dir)", "Path(__file__).parent")
        # advice.py imports private_panes from beside it; a lone copy needs the sibling too.
        self.file.parent.joinpath("private_panes.py").write_text((SOURCE.parent / "private_panes.py").read_text())
        self.file.write_text(src)
        spec = importlib.util.spec_from_file_location("fixture", self.file)
        self.a = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.a)

    def pane(self, status="blocked", agent="opencode"):
        return dict(agent=agent, tab_id="t", pane_id="p", agent_status=status, revision=1)

    def test_omp_scrollbar(self):
        pane = self.pane(agent="omp")

        def read(width, thumb, cursor, partial=False, choice="Keep", ask="Which"):
            import textwrap
            rows = textwrap.wrap(ask + " " + "sample " * 14 + "fits?", width - 5)
            for i, label in enumerate([choice + " █ " + "blue " * 17 + "sky", "Skip"]):
                rows.extend(textwrap.wrap(label, width - 5, initial_indent=("❯ " if cursor == i else "  ") + "○ ",
                                          subsequent_indent="    "))
            if not partial:
                rows.extend(["", "  Submit"])
            body = ["│ " + row.ljust(width - 5) + (" █│" if i == thumb % len(rows) else " ││")
                    for i, row in enumerate(rows)]
            return self.a.question(pane, "\n".join(["╭─ Ask ─╮", *body, "╰───────╯"]))

        first = read(80, 0, 0)
        self.assertEqual(first["options"][:2], ["Keep █ " + "blue " * 17 + "sky", "Skip"])
        self.assertEqual(first["question"], "Which " + "sample " * 14 + "fits?")
        for width, thumb, cursor in [(120, 2, 1), (80, -1, 0)]:
            other = read(width, thumb, cursor)
            self.assertEqual(first["digest"], other["digest"])
            self.assertEqual(first["id"], other["id"])
        self.assertNotEqual(first["id"], read(80, 0, 0, choice="Save")["id"])
        self.assertNotEqual(first["id"], read(80, 0, 0, ask="What")["id"])
        partial = read(80, 1, 1, partial=True)
        self.assertEqual(first["options"], partial["options"])
        self.assertEqual(first["id"], partial["id"])
        self.assertIn("part of the question is not on screen", partial["context"])

    # --- H1: the id must name the command ------------------------------------

    def test_two_different_commands_get_different_ids(self):
        first = self.a.question(self.pane(), "Permission required\n$ git push origin main\n Allow once   Always allow   Reject\n────────\n")
        second = self.a.question(self.pane(), "Permission required\n$ rm -rf /srv/data\n Allow once   Always allow   Reject\n────────\n")
        self.assertNotEqual(first["digest"], second["digest"])

    def test_the_same_command_keeps_its_id_across_a_spinner(self):
        base = "Permission required\n$ git push origin main\n Allow once   Always allow   Reject\n────────\n"
        same = base.replace("git push origin main", "git push origin main ◐")
        self.assertEqual(self.a.question(self.pane(), base)["digest"],
                         self.a.question(self.pane(), same)["digest"])

    # --- H2/H3: the command is shown and always in the choices ---------------

    def test_the_command_is_on_the_card(self):
        notes = "Notes for this task:\n- finish the step first\n"
        card = self.a.question(self.pane(),
                               notes + "Permission required\n$ git push origin main\n Allow once   Always allow   Reject\n────────\n")
        self.assertIn("git push origin main", card["question"])
        self.assertNotIn("finish the step first", card["context"])

    def test_any_new_choice_still_asks_with_all_of_them_listed(self):
        """OpenCode adds 'Ignore file'; it must not be lost or chosen silently."""
        card = self.a.question(self.pane(),
                               "Permission required\n$ pytest -q\n Allow once   Always allow   Reject   Ignore file\n────────\n")
        self.assertEqual(["Allow once", "Always allow", "Reject", "Ignore file"], card["options"])

    def test_shortcuts_are_separate_options(self):
        card = self.a.question(self.pane(),
                               "Permission required\n$ make deploy\n y   a   n\n────────\n")
        self.assertEqual(["y", "a", "n"], card["options"])

    def test_permission_line_followed_by_words_only_is_not_offered(self):
        """No command and no rows of choices: nothing to choose from."""
        self.assertIsNone(self.a.question(self.pane(),
                                          "Permission required\nbe careful with this one\n────────\n"))

    # --- M1/M2: ids for one pane stay distinct -------------------------------

    def test_three_panes_with_three_commands_are_three_ids(self):
        ids = set()
        for command in ("git push origin main", "rm -rf /srv/data", "pytest -q"):
            card = self.a.question(self.pane(),
                                   f"Permission required\n$ {command}\n Allow once   Reject\n────────\n")
            ids.add(card["digest"])
        self.assertEqual(3, len(ids))

    def test_allowed_once_does_not_match_a_later_reject(self):
        """The saved choice must not answer a new, narrower dialog."""
        allow = self.a.question(self.pane(),
                                "Permission required\n$ git push origin main\n Allow once   Reject\n────────\n")
        reject = self.a.question(self.pane(),
                                 "Permission required\n$ git push --force origin main\n Allow once   Reject\n────────\n")
        self.assertNotEqual(allow["digest"], reject["digest"])


if __name__ == "__main__":
    unittest.main()
