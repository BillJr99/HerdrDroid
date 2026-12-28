"""Tests for android_regex.py (run: python3 -I tools/ci/test_android_regex.py). Needs python3-icu."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import android_regex  # noqa: E402

Q = '"""'


class AndroidRegex(unittest.TestCase):
    def read(self, source):
        return [pattern for _, pattern in android_regex.patterns(source)]

    def test_the_pattern_that_crashed_is_refused(self):
        old, new = self.read(f"Regex({Q}\\$\\{{[^}}]*}}{Q}) Regex({Q}\\$\\{{[^}}]*\\}}{Q})")
        self.assertEqual((old, new), (r"\$\{[^}]*}", r"\$\{[^}]*\}"))
        self.assertIsNotNone(android_regex.refusal(old))
        self.assertIsNone(android_regex.refusal(new))

    def test_strings_are_joined_and_values_stand_as_a_letter(self):
        source = f'Regex({Q}a${{NAME}}{Q} + // why\n  "\\\\d\\u0041" + OTHER, RegexOption.IGNORE_CASE)'
        self.assertEqual(self.read(source), [r"aX\dAX"])

    def test_what_is_put_together_another_way_is_not_guessed(self):
        self.assertEqual(self.read('Regex(list.joinToString("|")) Regex("a" + Regex.escape(b))'), [None, None])


if __name__ == "__main__":
    unittest.main()
