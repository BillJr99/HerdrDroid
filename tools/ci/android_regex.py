#!/usr/bin/env python3
"""Compiles every Regex written out in the app with ICU, the engine Android uses.

The unit tests run on Java's engine, which takes patterns that ICU refuses, such as a bare "}". On a phone such a
pattern crashes the app when its file is first used (2.3.1: "Run as me").

Usage: python3 -I tools/ci/android_regex.py [SOURCE_FOLDER]
Needs python3-icu. A Kotlin value inside a pattern stands as "X". A pattern that is put together in another way than
from strings and names is counted, not checked. Exit: 0 all compile, 1 some do not (each is listed).
"""
import re
import sys
from pathlib import Path

import icu

LITERAL = re.compile(r'"""((?:(?!""").)*)"""(?!")|"((?:[^"\\\n]|\\.)*)"', re.S)
BLANK = re.compile(r"(?:\s|//[^\n]*)*")
NAME = re.compile(r"[A-Za-z_][\w.]*")
TEMPLATE = re.compile(r"\$\{'(\$)'\}|\$\{[A-Za-z_][^}]*\}|\$[A-Za-z_]\w*")
ESCAPES = {"n": "\n", "t": "\t", "r": "\r", "b": "\b"}


def text(literal):
    body = literal[1]
    if body is None:
        body = re.sub(r"\\(?:u([0-9a-fA-F]{4})|(.))",
                      lambda m: chr(int(m[1], 16)) if m[1] else ESCAPES.get(m[2], m[2]), literal[2])
    return TEMPLATE.sub(lambda m: m[1] or "X", body)


def patterns(source):
    """The line and the pattern of each Regex( in source; None for one that can't be read here."""
    for start in re.finditer(r"\bRegex\(", source):
        at, found, strings = start.end(), "", 0
        while True:
            at = BLANK.match(source, at).end()
            literal = LITERAL.match(source, at)
            part = literal or NAME.match(source, at)
            if not part:
                strings = 0
                break
            found += text(literal) if literal else "X"
            strings += bool(literal)
            at = BLANK.match(source, part.end()).end()
            if source[at:at + 1] != "+":
                break
            at += 1
        whole = strings and source[at:at + 1] in (")", ",")
        yield source.count("\n", 0, start.start()) + 1, found if whole else None


def refusal(pattern):
    """Why ICU does not take the pattern, or None."""
    try:
        icu.RegexMatcher(pattern, 0)
    except icu.ICUError as error:
        return str(error).replace("\n", " ")
    return None


def main():
    root = Path(sys.argv[1] if len(sys.argv) > 1 else "app/src/main/java")
    checked = unread = bad = 0
    for path in sorted(root.rglob("*.kt")):
        for line, pattern in patterns(path.read_text(encoding="utf-8")):
            if pattern is None:
                unread += 1
                continue
            checked += 1
            why = refusal(pattern)
            if why:
                bad += 1
                print(f"{path}:{line}: Android refuses {pattern!r}: {why}")
    print(f"android-regex: {checked} checked, {unread} not readable here, {bad} refused")
    return 1 if bad or not checked else 0


if __name__ == "__main__":
    sys.exit(main())
