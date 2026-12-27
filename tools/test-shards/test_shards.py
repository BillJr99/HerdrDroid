#!/usr/bin/env python3
"""Unit tests for shards.py (run: python3 -I tools/test-shards/test_shards.py)."""
import atexit
import io
import os
import sys
import tempfile
import unittest
from contextlib import redirect_stdout

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import shards  # noqa: E402

_TMP = []
atexit.register(lambda: [t.cleanup() for t in _TMP])


def tree(files):
    t = tempfile.TemporaryDirectory()
    _TMP.append(t)
    for rel, text in files.items():
        p = os.path.join(t.name, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "w", encoding="utf-8") as f:
            f.write(text)
    return t.name


T = "app/src/test/java/com/x/"
SOURCES = {
    T + "ATest.kt": "package com.x\n\nclass ATest {\n    @Test fun a() {}\n    private inner class Fake\n}\n"
                    "private class Helper\n",
    T + "BTest.kt": "package com.x\nabstract class Base { @Test fun b() {} }\nclass BTest : Base()\n",
    T + "ui/CTest.java": "package com.x.ui;\npublic class CTest {\n  @Test public void c() {}\n}\n",
    "app/src/sharedTest/java/com/x/DTest.kt": "package com.x\nclass DTest { @Test fun d() {} }\n",
    T + "Util.kt": "package com.x\nobject Util\nenum class Mode { A }\n",
}


def suite(name, tests, failures=0, errors=0, skipped=0):
    return (f'<?xml version="1.0"?><testsuite name="{name}" tests="{tests}" failures="{failures}" '
            f'errors="{errors}" skipped="{skipped}"></testsuite>')


class Split(unittest.TestCase):
    def test_finds_top_level_runnable_classes_only(self):
        found = shards.classes(tree(SOURCES))
        self.assertEqual(sorted(found), ["com.x.ATest", "com.x.BTest", "com.x.DTest", "com.x.Helper", "com.x.ui.CTest"])

    def test_every_class_in_exactly_one_shard(self):
        names = [f"p.C{i}" for i in range(37)]
        for n in (1, 2, 3, 4, 7):
            parts = shards.split(names, n)
            self.assertEqual(len(parts), n)
            flat = [c for p in parts for c in p]
            self.assertEqual(sorted(flat), sorted(names))
            self.assertLessEqual(max(map(len, parts)) - min(map(len, parts)), 1)

    def test_split_is_deterministic(self):
        names = ["b.Z", "a.Y", "c.X", "a.A"]
        self.assertEqual(shards.split(names, 2), shards.split(list(reversed(names)), 2))
        self.assertEqual(shards.split(names, 2), [["a.A", "b.Z"], ["a.Y", "c.X"]])

    def test_check_passes_and_flags_missed_test_file(self):
        root = tree(SOURCES)
        _, parts, problems = shards.check(root, 2)
        self.assertEqual(problems, [])
        self.assertEqual(sum(map(len, parts)), 5)
        bad = dict(SOURCES)
        bad[T + "Indented.kt"] = "package com.x\n  class Indented { @Test fun i() {} }\n"
        _, _, problems = shards.check(tree(bad), 2)
        self.assertEqual(len(problems), 1)
        self.assertIn("Indented.kt has @Test", problems[0])

    def test_check_flags_empty_shard(self):
        _, _, problems = shards.check(tree(SOURCES), 9)
        self.assertTrue(any("is empty" in p for p in problems))

    def test_cli_list_and_check(self):
        root = tree(SOURCES)
        out = io.StringIO()
        with redirect_stdout(out):
            self.assertEqual(shards.main(["list", "--shard", "0", "--of", "2", "--root", root]), 0)
        self.assertEqual(out.getvalue().split(), ["com.x.ATest", "com.x.DTest", "com.x.ui.CTest"])
        out = io.StringIO()
        with redirect_stdout(out):
            self.assertEqual(shards.main(["check", "--of", "2", "--root", root]), 0)
        self.assertIn("5 classes in 4 files; shard sizes 3 2", out.getvalue())

    def test_real_tree_check(self):
        """The repository's own test sources split cleanly into eight shards, and seconds.txt names only real classes."""
        found, parts, problems = shards.check(shards.ROOT, 8)
        self.assertEqual(problems, [])
        self.assertGreater(len(found), 0)
        slow = shards.seconds()
        self.assertEqual(sorted(set(slow) - set(found)), [], "remove or rename these in seconds.txt")
        load = [sum(slow.get(c, 1) for c in p) for p in parts]
        self.assertLessEqual(max(load) - min(load), 30)

    def test_split_shares_out_the_time(self):
        names = ["Big", "Mid", "a", "b", "c", "d"]
        self.assertEqual(shards.split(names, 2, {"Big": 10, "Mid": 6}), [["Big"], ["Mid", "a", "b", "c", "d"]])


class Aggregate(unittest.TestCase):
    def results(self, per_shard):
        files = {}
        for i, suites in per_shard.items():
            for name, xml in suites:
                files[f"test-results-shard-{i}/test-results/testDebugUnitTest/TEST-{name}.xml"] = xml
        return tree(files)

    def test_sums_and_passes(self):
        d = self.results({0: [("a.A", suite("a.A", 3, skipped=1))], 1: [("a.B", suite("a.B", 2))]})
        lines, rc = shards.aggregate(d, 2)
        self.assertEqual(rc, 0, lines)
        self.assertEqual(lines[-1], "TESTS total=5 failures=0 errors=0 skipped=1 shards=2 classes=2")
        self.assertEqual(lines[0], "shard 0: tests=3 failures=0 errors=0 skipped=1 classes=1")

    def test_measure_lists_classes_of_two_seconds_or_more(self):
        with tempfile.TemporaryDirectory() as d:
            for name, took in (("a.Slow", "12.6"), ("a.Quick", "0.4")):
                with open(os.path.join(d, f"TEST-{name}.xml"), "w", encoding="utf-8") as f:
                    f.write(f'<testsuite name="{name}" tests="1" time="{took}"/>')
            self.assertEqual(shards.measured(d), {"a.Slow": 13})

    def test_failures_missing_shard_duplicate_and_empty(self):
        d = self.results({0: [("a.A", suite("a.A", 3, failures=1, errors=1))], 1: [("a.B", suite("a.B", 2))]})
        lines, rc = shards.aggregate(d, 2)
        self.assertEqual(rc, 1)
        self.assertIn("FAILED 1 failures and 1 errors", lines)
        lines, rc = shards.aggregate(d, 3)
        self.assertEqual(rc, 1)
        self.assertIn("FAILED shard 2 uploaded no results", lines)
        d = self.results({0: [("a.A", suite("a.A", 1))], 1: [("a.A", suite("a.A", 1))]})
        lines, rc = shards.aggregate(d, 2)
        self.assertIn("FAILED a.A ran in shard 0 and shard 1", lines)
        d = self.results({0: [("a.A", suite("a.A", 0))]})
        lines, rc = shards.aggregate(d, 1)
        self.assertEqual(rc, 1)
        self.assertIn("FAILED no tests ran", lines)


if __name__ == "__main__":
    unittest.main()
