"""Static packaging regression test for the container-only tour reset guard."""

import ast
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parent


class HostPackagingTest(unittest.TestCase):
    def test_dockerfile_installs_guard_beside_herdr(self):
        dockerfile = (ROOT / "Dockerfile").read_text(encoding="utf-8")
        self.assertIn(
            "COPY tools/tour/host/herdr tools/tour/host/reset_guard.py tools/tour/host/gh /usr/local/bin/",
            dockerfile,
        )

    def test_herdr_imports_guard_from_installed_directory(self):
        herdr = (ROOT / "herdr").read_text(encoding="utf-8")
        self.assertIn("from reset_guard import IMAGE_MARKER, reset_eligible", herdr)
        self.assertIn("pwd.getpwuid(os.geteuid()).pw_name", herdr)

    def test_reset_refuses_before_processing_the_scene(self):
        tree = ast.parse((ROOT / "herdr").read_text(encoding="utf-8"))
        reset = next(node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == "reset")
        guard = reset.body[0]
        self.assertIsInstance(guard, ast.If)
        self.assertIn("not reset_eligible(", ast.unparse(guard.test))
        self.assertIsInstance(guard.body[0], ast.Raise)


if __name__ == "__main__":
    unittest.main()
