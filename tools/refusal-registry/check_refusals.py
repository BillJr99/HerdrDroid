#!/usr/bin/env python3
"""Refusal registry check (2.2.15).

Every user-facing refusal message in the app's main sources ("Not sent ...", "Not cleared ...",
"Not answered ...", "Not stopped ...", "Not submitted ...") must be listed in docs/refusals.md with a
class and a reason:

  A-guard  a real safety guard (typing over the user's own typing, a different agent in the pane,
           answering a different approval than the one shown, an explicit setting, the user's own
           input being invalid, the target being gone). The reason says why it must hold, and how
           the user still gets a way forward (Send anyway, Show terminal).
  B-soft   the message is shown, but the action is not dropped: it was re-read and proceeded,
           queued with a visible status, or offers Send anyway. The reason names that path.
  B-open   a heuristic refusal not converted yet. Allowed only with the kanban card that owns the
           fix (an id such as hd2215-background-occupant) in the reason, so none is left untracked.

The check fails when the code has a refusal message the registry does not list (so a new refusal
cannot be added without a decision), when a row has no class or reason, and when a row lists a
message the code no longer has (so the registry stays exact).

Usage: check_refusals.py [--root DIR] [--list]
"""
import argparse
import os
import re
import sys

PREFIXES = ("Not sent", "Not cleared", "Not answered", "Not stopped", "Not submitted")
CLASSES = ("A-guard", "B-soft", "B-open")
CARD = re.compile(r"\bhd\d+-[a-z0-9-]+")
SRC = os.path.join("app", "src", "main")
REGISTRY = os.path.join("docs", "refusals.md")


def _scan_literal(s, i):
    """s[i] is the opening quote (or the first of three). Returns (template, raw_interps, end)."""
    raw = s.startswith('"""', i)
    q = '"""' if raw else '"'
    j = i + len(q)
    out, interps = [], []
    while j < len(s):
        if s.startswith(q, j):
            return "".join(out), interps, j + len(q)
        c = s[j]
        if c == "\\" and not raw:
            out.append(s[j:j + 2])
            j += 2
            continue
        if c == "$" and j + 1 < len(s) and s[j + 1] == "{":
            depth, k, start = 1, j + 2, j + 2
            while k < len(s) and depth:
                if s[k] == '"':
                    _, _, k = _scan_literal(s, k)
                    continue
                if s[k] == "{":
                    depth += 1
                elif s[k] == "}":
                    depth -= 1
                k += 1
            interps.append(s[start:k - 1])
            out.append("{}")
            j = k
            continue
        if c == "$" and j + 1 < len(s) and (s[j + 1].isalpha() or s[j + 1] == "_"):
            k = j + 1
            while k < len(s) and (s[k].isalnum() or s[k] == "_"):
                k += 1
            interps.append(s[j + 1:k])
            out.append("{}")
            j = k
            continue
        if c == "\n" and not raw:
            return "".join(out), interps, j
        out.append(c)
        j += 1
    return "".join(out), interps, j


def literals(text):
    """Yields (line, template, raw_interps) for each top-level string literal outside comments."""
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if text.startswith("//", i):
            i = text.find("\n", i)
            i = n if i < 0 else i
            continue
        if text.startswith("/*", i):
            e = text.find("*/", i + 2)
            i = n if e < 0 else e + 2
            continue
        if c == "'":
            m = re.match(r"'(\\.|[^'\\])'", text[i:])
            i += len(m.group(0)) if m else 1
            continue
        if c == '"':
            line = text.count("\n", 0, i) + 1
            tpl, interps, i = _scan_literal(text, i)
            yield line, tpl, interps
            continue
        i += 1


def refusal_key(tpl, interps):
    if tpl.startswith(PREFIXES):
        return tpl
    # "${if (clear) "Not cleared" else "Not sent"}: the draft changed ..." -> "{}: the draft changed ..."
    if tpl.startswith("{}") and interps and any(p in interps[0] for p in PREFIXES):
        return tpl
    return None


def code_refusals(root):
    found = {}
    base = os.path.join(root, SRC)
    for d, _, files in os.walk(base):
        for f in sorted(files):
            if not f.endswith((".kt", ".java")):
                continue
            path = os.path.join(d, f)
            with open(path, encoding="utf-8") as fh:
                text = fh.read()
            for line, tpl, interps in literals(text):
                key = refusal_key(tpl, interps)
                if key:
                    found.setdefault(key, []).append("%s:%d" % (os.path.relpath(path, root), line))
    return found


ROW = re.compile(r"^\|\s*`(?P<key>(?:[^`]|``)+)`\s*\|\s*(?P<cls>[^|]*?)\s*\|\s*(?P<why>.*?)\s*\|\s*$")


def registry_rows(root):
    rows, problems = {}, []
    path = os.path.join(root, REGISTRY)
    if not os.path.exists(path):
        return rows, ["%s is missing" % REGISTRY]
    with open(path, encoding="utf-8") as fh:
        for n, line in enumerate(fh, 1):
            m = ROW.match(line.rstrip("\n"))
            if not m:
                continue
            key = m.group("key").replace("\\|", "|")
            if key in rows:
                problems.append("%s:%d: duplicate row for `%s`" % (REGISTRY, n, key))
            rows[key] = (m.group("cls"), m.group("why"), n)
    return rows, problems


def check(root):
    code = code_refusals(root)
    rows, problems = registry_rows(root)
    for key, sites in sorted(code.items()):
        if key not in rows:
            problems.append("refusal not in %s (add a row: A-guard with why it must hold, or B-soft with how the "
                            "action still goes): `%s` at %s" % (REGISTRY, key, ", ".join(sites)))
    for key, (cls, why, n) in sorted(rows.items(), key=lambda kv: kv[1][2]):
        if cls not in CLASSES:
            problems.append("%s:%d: class must be one of %s, not %r" % (REGISTRY, n, "/".join(CLASSES), cls))
        if cls == "B-open" and not CARD.search(why):
            problems.append("%s:%d: B-open `%s` must name the card that owns its fix (hdNNNN-...)" % (REGISTRY, n, key))
        if len(why) < 20:
            problems.append("%s:%d: `%s` needs a reason (20+ characters)" % (REGISTRY, n, key))
        if key not in code:
            problems.append("%s:%d: `%s` is no longer in the code; remove the row" % (REGISTRY, n, key))
    return code, problems


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=os.path.normpath(os.path.join(os.path.dirname(__file__), "..", "..")))
    ap.add_argument("--list", action="store_true", help="print every refusal message found, with its sites")
    a = ap.parse_args(argv)
    code, problems = check(a.root)
    if a.list:
        for key, sites in sorted(code.items()):
            print("%s\t%s" % (key, ", ".join(sites)))
        return 0
    for p in problems:
        print("refusal-registry: " + p, file=sys.stderr)
    print("refusal-registry: %d messages, %d problems" % (len(code), len(problems)))
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
