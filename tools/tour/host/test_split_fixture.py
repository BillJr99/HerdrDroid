"""Static checks for the scene-gated split-job fixture in `herdr`.

The tour host is never imported or executed here: these tests read its source and
check the shape of the fixture. They run in the container build or any host with
Python 3, and touch no home directory, socket or pane.
"""

import ast
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parent
SOURCE = (ROOT / "herdr").read_text(encoding="utf-8")
TREE = ast.parse(SOURCE)


def assigned(name):
    """The literal value of a module-level ``name = (...)`` assignment."""
    for node in TREE.body:
        if isinstance(node, ast.Assign) and any(
            isinstance(target, ast.Name) and target.id == name for target in node.targets
        ):
            return ast.literal_eval(node.value)
    raise AssertionError("no module constant " + name)


def function(name):
    return next(node for node in TREE.body if isinstance(node, ast.FunctionDef) and node.name == name)


class SplitFixtureTest(unittest.TestCase):
    def test_three_distinct_agents_results_and_approvals(self):
        self.assertEqual(set(assigned("SPLIT_AGENTS")), {"claude", "codex", "pi"})
        results = assigned("SPLIT_RESULTS")
        approvals = assigned("SPLIT_APPROVALS")
        self.assertEqual(len(results), 3)
        self.assertEqual(len(set(results)), 3)
        self.assertEqual(len(approvals), 3)
        self.assertEqual(len(set(approvals)), 3)

    def test_the_launcher_is_real_python(self):
        # tmp_pane.py runs this file with python3; a shell script would fail the probe.
        ast.parse(assigned("SPLIT_LAUNCHER"))

    def test_fixture_helpers_exist(self):
        for name in ("prepare_split_fixture", "split_approval", "split_index"):
            self.assertIsInstance(function(name), ast.FunctionDef)

    def test_prepare_uses_the_packaged_board_and_queue(self):
        self.assertEqual(assigned("SPLIT_BOARD_ROOT"), "/plugins/board")
        source = ast.unparse(function("prepare_split_fixture"))
        self.assertIn("SPLIT_BOARD_ROOT", source)
        self.assertIn("/board.py", source)
        self.assertIn("/plugins/approval-queue/user-ask-queue", source)
        self.assertIn("agent-startup.json", source)
        self.assertIn("agent-startup.py", source)
        self.assertIn("startup", source)

    def test_only_the_split_scene_gets_the_new_behaviour(self):
        main = ast.unparse(function("main"))
        self.assertIn("split_fixture", main)
        arrived = ast.unparse(function("arrived"))
        self.assertIn("split_panes", arrived)
        self.assertIn("kind in ('message', 'text')", arrived)
        # No synthetic board reply: the packaged plugin answers through its own command.
        self.assertNotIn("split_cards", SOURCE)

    def test_unknown_commands_are_still_refused(self):
        main = ast.unparse(function("main"))
        self.assertIn("unknown command:", main)
        self.assertIn("raise Refused", SOURCE)


if __name__ == "__main__":
    unittest.main()
