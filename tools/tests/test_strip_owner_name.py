#!/usr/bin/env python3
"""Card hd-first-name-comments: host tests for tools/strip-owner-name.py.

`python3 -m unittest discover -s tools/tests -p 'test_strip_owner_name.py'` from the repository root. The tool takes
the name as an argument and holds none of its own, so these use made-up names ("Alex") and made-up files.
"""
import pathlib
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
TOOL = ROOT / "tools" / "strip-owner-name.py"

KT = """package com.example.demo

/** The home screen. Alex asked for the reload on card 12. */
object Reload {
    // Alex's plan: the pane that stayed busy kept its last frame.
    const val MAX_MS = 12
    fun plan() { /* Alex saw the settings list blank; 2026-12-04: fixed */ }
    fun plain() = Regex("ask Alex to run the guard")
    fun shown() = "Reload requested by Alex"
}

// 2.2.7 (Alex: "have it kick in anytime") and the log (Alex's log: 2026-12-04).
class ReloadTest {
    @Test
    fun reloadHappensWhileAlexTypes() { }
}
"""

MD = """# The reload screen

Alex asked for the reload on card 12. The pane that stayed busy kept its last frame.

```kotlin
val s = "Reload requested by Alex"
```

- 2.2.7 (Alex: "have it kick in anytime")
- 2.2.17 (Alex, 2026-12-17, dashboard, waits cleared)
"""

LICENSE = "# MIT\n\nCopyright (c) 2026 Alex Example\n"


def run(args):
    return subprocess.run([sys.executable, str(TOOL), *args], capture_output=True, text=True)


class StripOwnerName(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)
        self.addCleanup(self.tmp.cleanup)

    def write(self, rel, text):
        p = self.root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text)
        return p

    def test_a_line_comment_is_rewritten(self):
        self.write("a.kt", KT)
        r = run(["Alex", str(self.root), "--write"])
        self.assertEqual(r.returncode, 0, r.stderr)
        out = (self.root / "a.kt").read_text()
        self.assertIn("The user asked for the reload", out)
        self.assertIn("The user's plan", out)
        self.assertIn("the user saw the settings list blank", out)
        # the name is gone from the prose; the two string literals keep it on purpose (see below)
        prose = [l for l in out.splitlines() if l.strip().startswith(("//", "*", "/*", "*/"))]
        self.assertTrue(prose)
        self.assertFalse(any("Alex" in l for l in prose), prose)

    def test_raw_string_and_nested_comments(self):
        raw = 'val x = Regex(""""([^"]+)"""")'
        p = self.write("a.kt", raw + "\n/** Alex saw /* a marker */ by Alex. */")
        run(["Alex", str(self.root), "--comments-only", "--write"])
        self.assertEqual(p.read_text(), raw + "\n/** The user saw /* a marker */ by the user. */")

    def test_apostrophe_inside_backticks_does_not_hide_the_next_comment(self):
        code = "fun `the pane's title`() {}"
        p = self.write("a.kt", code + "\n// Alex saw it")
        run(["Alex", str(self.root), "--comments-only", "--write"])
        self.assertEqual(p.read_text(), code + "\n// The user saw it")

    def test_paths_credits_and_identifiers_are_preserved(self):
        original = "// AlexJr99/repo /src/Alex/file AlexCode\n/** @author Alex Example */"
        p = self.write("a.kt", original)
        run(["Alex", str(self.root), "--write"])
        self.assertEqual(p.read_text(), original)

    def test_helper_in_test_class_keeps_its_name(self):
        code = ("class ExampleTest {\n"
                "    @Test fun checkAlexView() { AlexHelper() }\n"
                "    fun AlexHelper() = 1\n"
                "    override fun AlexOverride() {}\n}")
        p = self.write("a.kt", code)
        run(["Alex", str(self.root), "--write"])
        self.assertEqual(p.read_text(), code.replace("checkAlexView", "checkTheUserView"))

    def test_release_ancestor_is_outside_the_checkout(self):
        p = self.write("release/license/project/a.kt", "// Alex saw it")
        self.assertEqual(run(["Alex", str(p.parent), "--check"]).returncode, 1)

    def test_only_test_declarations_are_renamed(self):
        original = '// Alex saw it\nfun showAlexInfo() = "fun showAlexStatus()"'
        p = self.write("a.kt", original)
        run(["Alex", str(self.root), "--write"])
        self.assertEqual(p.read_text(), original.replace("Alex saw", "The user saw"))

    def test_a_string_literal_is_left_alone(self):
        self.write("a.kt", KT)
        run(["Alex", str(self.root), "--write"])
        out = (self.root / "a.kt").read_text()
        self.assertIn('Regex("ask Alex to run the guard")', out)
        self.assertIn('"Reload requested by Alex"', out)

    def test_a_date_and_a_quote_are_kept(self):
        self.write("a.kt", KT)
        run(["Alex", str(self.root), "--write"])
        out = (self.root / "a.kt").read_text()
        self.assertIn('2.2.7 (the user: "have it kick in anytime")', out)
        self.assertIn("2026-12-04", out)

    def test_a_test_name_is_rewritten(self):
        self.write("a.kt", KT)
        run(["Alex", str(self.root), "--write"])
        out = (self.root / "a.kt").read_text()
        self.assertIn("fun reloadHappensWhileTheUserTypes()", out)

    def test_comments_only_leaves_test_names_and_markdown_alone(self):
        self.write("a.kt", KT)
        self.write("docs/a.md", MD)
        r = run(["Alex", str(self.root), "--write", "--comments-only"])
        self.assertEqual(r.returncode, 0, r.stderr)
        kt = (self.root / "a.kt").read_text()
        md = (self.root / "docs" / "a.md").read_text()
        self.assertIn("fun reloadHappensWhileAlexTypes()", kt, "comments-only does not rename tests")
        self.assertIn("Alex asked for the reload", md, "comments-only does not touch Markdown")
        self.assertIn("The user asked for the reload", kt, "the KDoc line is still rewritten")

    def test_comments_only_check_reports_no_markdown(self):
        self.write("docs/a.md", MD)
        r = run(["Alex", str(self.root), "--check", "--comments-only"])
        self.assertEqual(r.returncode, 0, "comments-only finds nothing in a Markdown file")
        self.assertNotIn("a.md", r.stdout)

    def test_markdown_prose_is_rewritten_and_its_fence_is_not(self):
        self.write("docs/a.md", MD)
        run(["Alex", str(self.root), "--write"])
        out = (self.root / "docs" / "a.md").read_text()
        self.assertIn("The user asked for the reload", out)
        self.assertIn('2.2.7 (the user: "have it kick in anytime")', out)
        self.assertIn("2.2.17 (the user, 2026-12-17, dashboard, waits cleared)", out)
        self.assertIn('val s = "Reload requested by Alex"', out, "a fenced block is not prose")

    def test_a_license_is_left_alone(self):
        self.write("LICENSE", LICENSE)
        run(["Alex", str(self.root), "--write"])
        self.assertEqual((self.root / "LICENSE").read_text(), LICENSE)

    def test_a_release_file_is_left_alone(self):
        self.write("release/notes-2.2.7.md", "# 2.2.7\n\nAlex asked for it.\n")
        run(["Alex", str(self.root), "--write"])
        self.assertIn("Alex asked for it.", (self.root / "release" / "notes-2.2.7.md").read_text())

    def test_check_writes_nothing_and_exits_one(self):
        p = self.write("a.kt", KT)
        before = p.read_text()
        r = run(["Alex", str(self.root), "--check"])
        self.assertEqual(r.returncode, 1)
        self.assertIn("a.kt:", r.stdout)
        self.assertEqual(p.read_text(), before)

    def test_running_it_twice_changes_nothing_more(self):
        self.write("a.kt", KT)
        run(["Alex", str(self.root), "--write"])
        once = (self.root / "a.kt").read_text()
        r = run(["Alex", str(self.root), "--write"])
        self.assertEqual(r.returncode, 0)
        self.assertEqual((self.root / "a.kt").read_text(), once)
        self.assertIn("0 lines", r.stdout)


if __name__ == "__main__":
    unittest.main()
