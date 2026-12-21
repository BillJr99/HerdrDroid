#!/usr/bin/env python3
"""Rewrite a person's first name out of comments, KDoc, Markdown and test names, leaving code alone.

Use a neutral reference in Kotlin comments, KDoc and Markdown prose. For example,
"The user saw" replaces "Alex saw". Test declarations can use TheUser in place of
the name. Review the diff before committing, particularly for Kotlin templates.

  python3 tools/strip-owner-name.py NAME [TREE] [--check] [--write] [--comments-only]

The default lists proposed changes. `--check` also exits 1 if any remain.
Only `--write` rewrites files. Use `--comments-only` to leave Markdown and test
function names alone. The tool skips release files and license files.
"""
import argparse
import pathlib
import re
import sys

SUFFIXES = (".kt", ".kts", ".md")
USER = "the user"

# Only rename declarations directly annotated with @Test. Helpers can have callers.
TEST_NAME = re.compile(r"@Test(?:\([\w., =:]*\))?\s+fun\s+(?P<name>[A-Za-z_]\w*)\s*\(")


def name_pattern(name):
    """Match a standalone name or possessive, leaving paths and identifiers intact."""
    return re.compile(rf"(?<![\w/])(?P<owner>{re.escape(name)})(?P<poss>'s|s'|\u2019s)?(?![\w/])")


def owner_to_user(match, name, sentence_start=False):
    if match.group("poss"):
        owner = match.group("owner") or ""
        first = USER[0].upper() if owner and owner[0].isupper() and sentence_start else USER[0]
        return first + USER[1:] + "'s"
    owner = match.group("owner")
    if owner.isupper():
        return "THE USER"
    if owner[0].isupper() and sentence_start:
        return USER[0].upper() + USER[1:]
    return USER


def strip_line(text, name, pattern):
    """Rewrite a prose span. A capitalized owner becomes "The user" only at a sentence start, so a mid-sentence
    "(Alex, 2026-12-04)" reads "the user" and "Alex saw it" still reads "The user saw it"."""
    if "@author" in text:
        return text

    def sub(match):
        start = match.start()
        # Only a true sentence start capitalizes: the beginning of the row, or straight after its sentence mark.
        # "(Alex, ...)" and "(Alex's log: ...)" stay lowercase, since they are not the start of the sentence.
        before = text[:start]
        sentence_start = before.strip() in ("", "//", "/**", "*") or before.rstrip().endswith((".", "!", "?"))
        return owner_to_user(match, name, sentence_start)

    return pattern.sub(sub, text)


def prose_spans(text, functions=None):
    """Yield (start, end) spans of prose in a Kotlin file: line comments, block comments, and KDoc.

    A comment marker inside a string literal is not prose: `Regex("...ask Alex to run...")` is a pattern the app
    runs and a test compares, so a quote, a raw triple quote and a char literal are stepped over.
    """
    spans, i, n = [], 0, len(text)
    while i < n:
        c = text[i]
        if c == '"' and text.startswith('"""', i):
            end = text.find('"""', i + 3)
            i = n if end == -1 else end + 3
            while i < n and text[i] == '"':
                i += 1
        elif c in ('"', "'", '`'):
            i += 1
            while i < n and text[i] not in (c, "\n"):
                i += 2 if text[i] == "\\" else 1
            i += 1
        elif text.startswith("//", i):
            end = text.find("\n", i)
            end = n if end == -1 else end
            spans.append((i, end))
            i = end
        elif text.startswith("/*", i):
            start, depth = i, 1
            i += 2
            while depth and i < n:
                if text.startswith("/*", i):
                    depth += 1
                    i += 2
                elif text.startswith("*/", i):
                    depth -= 1
                    i += 2
                else:
                    i += 1
            spans.append((start, i))
        elif functions is not None and c == "@" and (m := TEST_NAME.match(text, i)):
            functions.append(m.span("name"))
            i = m.end()
        else:
            i += 1
    return spans




def strip_kotlin(text, name, rename_tests=True):
    """Rewrite Kotlin comments and optionally the names of annotated tests."""
    pattern = name_pattern(name)
    functions = [] if rename_tests else None
    changes = []
    for start, end in prose_spans(text, functions):
        rows = text[start:end].split("\n")
        changes.append((start, end, "\n".join(strip_line(row, name, pattern) for row in rows)))
    if functions:
        word = re.compile(rf"{re.escape(name)}(?=[A-Z0-9_]|$)")
        for start, end in functions:
            changes.append((start, end, word.sub("TheUser", text[start:end])))
    out, last = [], 0
    for start, end, replacement in sorted(changes):
        out.extend((text[last:start], replacement))
        last = end
    out.append(text[last:])
    return "".join(out)


def strip_markdown(text, name):
    """Rewrite prose lines and headings; a fenced code block is left alone."""
    pattern = name_pattern(name)
    out, fence = [], None
    for line in text.splitlines(keepends=True):
        stripped = line.strip()
        if stripped.startswith("```") or stripped.startswith("~~~"):
            fence = None if fence else stripped[:3]
            out.append(line)
            continue
        if fence:
            out.append(line)
            continue
        out.append(strip_line(line, name, pattern))
    return "".join(out)


def strip_file(path, name, comments_only=False):
    """Rewrite one file in place; returns the number of lines changed."""
    try:
        text = path.read_text(encoding="utf-8")
    except (UnicodeDecodeError, OSError):
        return 0, ""
    before = text
    if path.suffix in (".kt", ".kts"):
        text = strip_kotlin(text, name, rename_tests=not comments_only)
    elif path.suffix == ".md" and not comments_only:
        text = strip_markdown(text, name)
    else:
        return 0, before
    if text == before:
        return 0, before
    path.write_text(text, encoding="utf-8")
    changed = sum(1 for a, b in zip(before.splitlines(), text.splitlines()) if a != b)
    changed += abs(len(before.splitlines()) - len(text.splitlines()))
    return changed, before


def candidates(root, name, comments_only=False):
    suffixes = (".kt", ".kts") if comments_only else SUFFIXES
    for path in sorted(root.rglob("*")):
        if not path.is_file() or path.suffix not in suffixes:
            continue
        if "LICENSE" in path.name.upper() or "license" in path.relative_to(root).parts:
            continue
        if "release" in path.relative_to(root).parts:
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (UnicodeDecodeError, OSError):
            continue
        if name in text:
            yield path, text


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("name", help="the first name to strip (the script holds no name of its own)")
    ap.add_argument("tree", nargs="?", default=".", help="the repository root (default: this checkout)")
    ap.add_argument("--check", action="store_true", help="list the lines that would change, write nothing")
    ap.add_argument("--write", action="store_true", help="rewrite the files in place (the default is to list only)")
    ap.add_argument("--comments-only", action="store_true",
                    help="Kotlin comments and KDoc only: no Markdown, no test-function renames")
    args = ap.parse_args()

    root = pathlib.Path(args.tree).resolve()
    total_lines = total_files = 0
    for path, text in candidates(root, args.name, comments_only=args.comments_only):
        rel = path.relative_to(root)
        after = (strip_kotlin(text, args.name, rename_tests=not args.comments_only)
                 if path.suffix != ".md" else strip_markdown(text, args.name))
        if args.check:
            for i, (a, b) in enumerate(zip(text.splitlines(), after.splitlines()), 1):
                if a != b:
                    print(f"{rel}:{i}: {a.strip()}")
                    print(f"{' ' * len(str(i))}  -> {b.strip()}")
                    total_lines += 1
            if after != text:
                total_files += 1
            continue
        if not args.write:
            # No --check and no --write: list what a --write would change, and touch nothing.
            for i, (a, b) in enumerate(zip(text.splitlines(), after.splitlines()), 1):
                if a != b:
                    print(f"{rel}:{i}: {a.strip()}")
                    total_lines += 1
            if after != text:
                total_files += 1
            continue
        changed, _ = strip_file(path, args.name, comments_only=args.comments_only)
        if changed:
            total_lines += changed
            total_files += 1
    if args.check:
        if total_files:
            print(f"strip-owner-name: {total_lines} lines name {args.name} in {total_files} files")
            return 1
        print(f"strip-owner-name: no line names {args.name}")
        return 0
    print(f"strip-owner-name: {total_lines} lines in {total_files} files rewritten")
    return 0


if __name__ == "__main__":
    sys.exit(main())
