#!/usr/bin/env python3
"""Unit tests for check_refusals.py (run: python3 -I tools/refusal-registry/test_check_refusals.py)."""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import check_refusals as cr  # noqa: E402

SRC = '''package x
// "Not sent: only in a comment"
/* "Not sent: block comment" */
const val A = "Not sent. The pane is gone."
fun f(name: String, clear: Boolean) {
    flash("Not stopped: $name isn't connected (${name.length} chars).")
    val c = '"'
    val m = "${if (clear) "Not cleared" else "Not sent"}: the draft changed."
    val ok = "Sent."
}
'''


_TMP = []


def tree(src, registry):
    t = tempfile.TemporaryDirectory()
    _TMP.append(t)
    d = t.name
    os.makedirs(os.path.join(d, "app", "src", "main", "k"))
    os.makedirs(os.path.join(d, "docs"))
    with open(os.path.join(d, "app", "src", "main", "k", "F.kt"), "w") as f:
        f.write(src)
    if registry is not None:
        with open(os.path.join(d, "docs", "refusals.md"), "w") as f:
            f.write(registry)
    return d


def row(key, cls="A-guard", why="A-gone: the pane is not in the list at all."):
    return "| `%s` | %s | %s |\n" % (key, cls, why)


KEYS = ["Not sent. The pane is gone.", "Not stopped: {} isn't connected ({} chars).", "{}: the draft changed."]


class Extract(unittest.TestCase):
    def test_finds_literals_with_templates_and_skips_comments(self):
        found = cr.code_refusals(tree(SRC, None))
        self.assertEqual(sorted(found), sorted(KEYS))
        self.assertEqual(found["Not sent. The pane is gone."], [os.path.join("app", "src", "main", "k", "F.kt") + ":4"])


class Check(unittest.TestCase):
    def test_all_listed_passes(self):
        _, problems = cr.check(tree(SRC, "".join(row(k) for k in KEYS)))
        self.assertEqual(problems, [])

    def test_a_new_refusal_without_a_row_fails(self):
        _, problems = cr.check(tree(SRC, "".join(row(k) for k in KEYS[:2])))
        self.assertEqual(len(problems), 1)
        self.assertIn("not in docs/refusals.md", problems[0])

    def test_missing_registry_fails(self):
        _, problems = cr.check(tree(SRC, None))
        self.assertTrue(any("missing" in p for p in problems))

    def test_bad_class_short_reason_and_stale_rows_fail(self):
        reg = row(KEYS[0], cls="maybe") + row(KEYS[1], why="short") + row(KEYS[2]) + row("Not sent. Gone from code.")
        _, problems = cr.check(tree(SRC, reg))
        text = "\n".join(problems)
        self.assertIn("class must be one of", text)
        self.assertIn("needs a reason", text)
        self.assertIn("no longer in the code", text)

    def test_b_open_needs_its_card(self):
        reg = row(KEYS[0], cls="B-open", why="not converted yet, someone will do it") + row(KEYS[1]) + row(KEYS[2])
        _, problems = cr.check(tree(SRC, reg))
        self.assertTrue(any("must name the card" in p for p in problems))
        reg = row(KEYS[0], cls="B-open", why="not converted yet; card hd2215-refusal-audit") + row(KEYS[1]) + row(KEYS[2])
        self.assertEqual(cr.check(tree(SRC, reg))[1], [])

    def test_the_repository_itself_passes(self):
        root = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
        self.assertEqual(cr.check(root)[1], [])


if __name__ == "__main__":
    try:
        unittest.main()
    finally:
        for t in _TMP:
            t.cleanup()
