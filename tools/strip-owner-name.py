#!/usr/bin/env python3
"""Rewrite a person's first name out of comments, KDoc, Markdown and test names, leaving code alone.

The repository's comments cite the person who asked for a change ("2.2.7 (Bill: \\"have it kick in anytime\\")",
"Bill's log", "Bill saw"). Those citations are useful; the first name is not. This replaces the given name with a
neutral word that keeps the sentence reading: "the user", "the user's", "by the user". Dates and quoted text stay
exactly as they are.

Only prose is touched: `//` line comments, `#` line comments, `/* */` and `/** */` block comments, Markdown prose
lines and their headings, and Kotlin test function names (a name such as
`barMergedIntoTheTextAsBillSawIt` becomes `...AsTheUserSawIt`). A mention inside a string literal is left alone,
because the app shows it or a test compares it. LICENSE and `release/` are not touched, and neither are `@author`
credits, a path (`com.billmongan...`), or a repository name (`BillJr99`). A file that is not UTF-8, or not
`.kt`/`.kts`/`.md`, is skipped.

  python3 tools/strip-owner-name.py NAME [TREE] [--check] [--write] [--comments-only]

`--check` writes nothing and exits 1 after listing every line it would change. Without it, files are rewritten in
place. Running it twice changes nothing more. `--comments-only` restricts a run to Kotlin comments and KDoc: no
Markdown and no test-function renames, which is the scope Bill asked for on card hd-first-name-comments.
"""
import argparse
import pathlib
import re
import sys

SUFFIXES = (".kt", ".kts", ".md")
USER = "the user"

# A Kotlin test function's name is prose, so it is rewritten whole.
TEST_NAME = re.compile(r"\bfun\s+(?P<name>[A-Za-z0-9_]*[A-Za-z0-9])")


def name_pattern(name):
    """`Bill` as a word, or `Bill's`, or a CamelCase piece (`BillSaw`, `byBill`, `Bill20261206`)."""
    bare = re.escape(name)
    return re.compile(
        rf"(?P<owner>{bare})(?P<poss>'s|s'|\u2019s)?"
        rf"|(?<=[A-Za-z0-9_]){bare}(?=[A-Z])"
        rf"|(?P<after>By){bare}(?=[A-Z]|20[0-9]{2}|[0-9])"
    )


def owner_to_user(match, name, sentence_start=False):
    """One match to its neutral words. Capitalized only where the name was capitalized *and* it starts a sentence:
    "Bill saw it" opens one, "(Bill, 2026-12-04)" does not."""
    if match.group("after"):
        return "by the user"
    if match.group("poss"):
        owner = match.group("owner") or ""
        first = USER[0].upper() if owner and owner[0].isupper() and sentence_start else USER[0]
        return first + USER[1:] + "'s"
    owner = match.group("owner") if match.group("owner") is not None else match.group(0)
    if owner.isupper():
        return "THE USER"
    if owner[0].isupper() and sentence_start:
        return USER[0].upper() + USER[1:]
    return USER


def strip_line(text, name, pattern):
    """Rewrite a prose span. A capitalized owner becomes "The user" only at a sentence start, so a mid-sentence
    "(Bill, 2026-12-04)" reads "the user" and "Bill saw it" still reads "The user saw it"."""
    def sub(match, at=None):
        start = match.start()
        # Only a true sentence start capitalizes: the beginning of the row, or straight after its sentence mark.
        # "(Bill, ...)" and "(Bill's log: ...)" stay lowercase, since they are not the start of the sentence.
        before = text[:start]
        sentence_start = before.strip() == "" or before.rstrip().endswith((".", "!", "?", "\n"))
        return owner_to_user(match, name, sentence_start)

    return pattern.sub(sub, text)


def prose_spans(text):
    """Yield (start, end) spans of prose in a Kotlin file: line comments, block comments, and KDoc.

    A comment marker inside a string literal is not prose: `Regex("...ask Bill to run...")` is a pattern the app
    runs and a test compares, so a quote, a raw triple quote and a char literal are stepped over.
    """
    spans, i, n = [], 0, len(text)
    while i < n:
        c = text[i]
        if c == '"' and text.startswith('"""', i):
            end = text.find('"""', i + 3)
            i = n if end == -1 else end + 3
        elif c == '"':
            i += 1
            while i < n and text[i] != '"':
                i += 2 if text[i] == "\\" else 1
            i += 1
        elif c == "'":
            i += 1
            while i < n and text[i] != "'":
                i += 2 if text[i] == "\\" else 1
            i += 1
        elif text.startswith("//", i):
            end = text.find("\n", i)
            end = n if end == -1 else end
            spans.append((i, end))
            i = end
        elif text.startswith("/*", i):
            end = text.find("*/", i + 2)
            end = n if end == -1 else end + 2
            spans.append((i, end))
            i = end
        else:
            i += 1
    return spans




def strip_kotlin(text, name, rename_tests=True):
    """Rewrite the prose of one Kotlin file; string literals and code are never touched."""
    pattern = name_pattern(name)
    spans = prose_spans(text)
    if not spans:
        return text
    out = []
    last = 0
    for start, end in spans:
        out.append(text[last:start])
        block = text[start:end]
        # A block comment keeps its `/**` and `*/` and the leading `*` of each row; only the words change, and each
        # row is judged for a sentence start on its own, so " * Bill saw it" is "The user".
        rows = block.split("\n")
        out.append("\n".join(strip_line(row, name, pattern) for row in rows))
        last = end
    out.append(text[last:])
    text = "".join(out)
    # A test function's name is prose too: the whole name is rewritten, not just the matched piece.
    def rename(m):
        # The whole name is prose, so it is rebuilt word by word: "ReloadWhileAlexTypes" -> "ReloadWhileTheUserTypes".
        # A CamelCase word the name starts ("AlexTypes") loses the name and keeps the rest ("Types").
        out = []
        for word in re.findall(r"[A-Z][a-z0-9]*|[a-z0-9]+", m.group("name")):
            if word.lower() == name.lower():
                out.append("TheUser" if word[0].isupper() else USER)
            elif word.startswith(name):
                rest = word[len(name):]
                out.append("The" + rest if word[0].isupper() else USER)
            else:
                out.append(word)
        return "fun " + "".join(out)

    if not rename_tests:
        return text
    return TEST_NAME.sub(rename, text)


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
        return 0, text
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
        if "LICENSE" in path.name.upper() or "license" in path.parts:
            continue
        if "release" in path.parts:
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
        if total_lines:
            print(f"strip-owner-name: {total_lines} lines name {args.name} in {total_files} files")
            return 1
        print(f"strip-owner-name: no line names {args.name}")
        return 0
    print(f"strip-owner-name: {total_lines} lines in {total_files} files rewritten")
    return 0


if __name__ == "__main__":
    sys.exit(main())
