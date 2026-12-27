"""Contract shared with the app's simulator fixtures. No live panes are read."""
import importlib.util
import json
from pathlib import Path
import unittest

PLUGIN = Path(__file__).resolve().parents[1]
SCREENS = PLUGIN.parents[1] / "app/src/test/resources/screens"
spec = importlib.util.spec_from_file_location("advice", PLUGIN / "advice.py")
advice = importlib.util.module_from_spec(spec)
spec.loader.exec_module(advice)


class Screens(unittest.TestCase):
    def test_simulators(self):
        self.assertTrue(SCREENS.is_dir())
        history, ordinary = [], []
        for folder in sorted(SCREENS.iterdir()):
            if folder.name.startswith("hermes"):
                continue
            total = cards = passed = 0
            for path in sorted((folder / "sim").glob("*.ansi")):
                total += 1
                with self.subTest(screen=str(path.relative_to(SCREENS))):
                    expected = json.loads(path.with_suffix(".expect.json").read_text())
                    pane = dict(agent=folder.name, pane_id="sample", agent_status=expected.get("status", expected["kind"]))
                    text = path.read_text()
                    card = advice.question(pane, text)
                    for status in ("done", "idle", "blocked"):
                        self.assertEqual(card, advice.question(dict(pane, agent_status=status), text), status)
                    # A subagent preview needs a key to open its menu. An incomplete
                    # Ask list has no usable selection. Neither supplies answer labels.
                    if expected["kind"] not in ("question", "approval") or expected["card"] in ("terminal-review", "none"):
                        ordinary.append((folder.name, path.name, text))
                        self.assertIsNone(card)
                    else:
                        history.append((folder.name, path.name, text))
                        cards += 1
                        self.assertIsNone(advice.question(pane, text + "\n❯ "))
                        self.assertIsNotNone(card)
                        self.assertTrue(card["question"].strip())
                        if "question_contains" in expected:
                            self.assertIn(expected["question_contains"], card["question"])
                        self.assertEqual(expected["options"], card["options"])
                    passed += 1
            if total:
                print(folder.name, passed, "of", total, "including", cards, "cards")

        self.assertTrue(history and ordinary)
        # A stale blocked status must not revive a menu printed above later work.
        for source, name, old in history:
            quoted = "\n".join("  │ " + row for row in old.split("\n"))
            for agent, current, text in ordinary:
                pane = dict(agent=agent, pane_id="sample", agent_status="blocked")
                for prefix, is_quote in ((old, False), (quoted, True)):
                    with self.subTest(previous=(source, name), current=(agent, current), quoted=is_quote):
                        self.assertIsNone(advice.question(pane, prefix + "\n" + text))
        print("History combinations:", 2 * len(history) * len(ordinary))

    def test_omp_status_below_tool(self):
        pane = dict(agent="omp", pane_id="sample", agent_status="blocked")
        for command in ("echo one", "echo one &&\n│ echo two &&\n│ echo three", "echo one …"):
            with self.subTest(command=command):
                screen = ("╭─ Allow tool: bash ─╮\n│ Command: " + command + " │\n"
                          "│ ❯ Approve │\n│   Approve bash for this session │\n│   Deny │\n"
                          "├────────┤\n│ ↑/↓ choose · ⏎ select · ⎋ deny · type to deny and steer │\n"
                          "╰────────╯\n ⠧ 3s > sample > 📁 [home] ▶─0%─┃─\n╰─")
                card = advice.question(pane, screen)
                self.assertIsNotNone(card)
                self.assertEqual("Allow tool: bash", card["question"])
                self.assertEqual(["Approve", "Approve bash for this session", "Deny", "Type to deny and steer"],
                                 card["options"])
                self.assertIn(command.replace("\n│ ", " "), card["context"])
                self.assertEqual("…" in command, "not complete on screen" in card["context"])
                self.assertIsNone(advice.question(pane, screen + "\n❯ "))
