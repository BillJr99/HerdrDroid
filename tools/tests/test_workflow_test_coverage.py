#!/usr/bin/env python3
"""Card hd238-unrun-tests: fail when a test file under tools/, scripts/ or plugins/
is started by no workflow in .github/workflows.

A file counts as started when a workflow names its path, when a plugin directory is
covered by a `plugins/{a,b}/tests/test_*.py` loop, or when its folder is the
working-directory of an `unittest discover`. Run from the repository root:
python3 -I tools/tests/test_workflow_test_coverage.py
"""
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github" / "workflows"
TOPS = ("tools", "scripts", "plugins")


def test_files():
    found = []
    for top in TOPS:
        for path in sorted((ROOT / top).rglob("*.py")):
            if re.fullmatch(r"(?:test_[^/]*|[^/]*_test)\.py", path.name):
                found.append(path.relative_to(ROOT).as_posix())
    return found


class WorkflowTestCoverage(unittest.TestCase):
    def test_every_test_file_is_started_by_a_workflow(self):
        text = "\n".join(path.read_text() for path in sorted(WORKFLOWS.glob("*.yml")))
        discover_dirs = set(re.findall(r"working-directory:\s*(\S+)", text))
        glob_plugins = set()
        for match in re.finditer(r"plugins/\{([^}]+)\}/tests/test_\*\.py", text):
            glob_plugins |= {name.strip() for name in match.group(1).split(",")}
        missing = []
        for rel in test_files():
            parts = rel.split("/")
            covered = rel in text
            if not covered and len(parts) >= 3 and parts[0] == "plugins":
                covered = parts[1] in glob_plugins
            if not covered:
                covered = "/".join(parts[:-1]) in discover_dirs and "discover" in text
            if not covered:
                missing.append(rel)
        self.assertEqual([], missing, "no workflow starts these test files: " + ", ".join(missing))


if __name__ == "__main__":
    unittest.main()
