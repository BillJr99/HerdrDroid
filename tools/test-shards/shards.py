#!/usr/bin/env python3
"""Split the unit-test classes into CI shards, check the split, and add up the shards' JUnit results.

    python3 -I tools/test-shards/shards.py list --shard 2 --of 8   # shard 2's classes, one per line
    python3 -I tools/test-shards/shards.py check --of 8            # every class lands in exactly one shard
    python3 -I tools/test-shards/shards.py measure DIR             # the lines of seconds.txt, from a green run
    python3 -I tools/test-shards/shards.py aggregate DIR --of 8    # add up DIR/test-results-shard-N/**/TEST-*.xml

The classes are dealt out slowest first, each to the shard with the least time so far, so that every shard
takes about as long. seconds.txt holds the measured seconds of the slow classes; a class it does not list
counts as 1 second. Wrong or old numbers only make the shards uneven. The classes are
every top-level class declared in a test source file (src/test and src/sharedTest), whether or not the file
has @Test itself, so a test class that inherits its tests is still placed. Helper classes are harmless:
Gradle's --tests filter that matches no test is ignored while the shard has other tests.
Standard library only (Python 3.8 or later).
"""
import argparse
import os
import re
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TEST_DIRS = ("app/src/test/java", "app/src/sharedTest/java")
PACKAGE = re.compile(r"^package\s+([\w.]+)", re.M)
# A top-level class starts in column 0. Abstract, sealed, enum and annotation classes never run as tests.
CLASS = re.compile(r"^((?:(?:public|internal|private|protected|open|final|data|abstract|sealed|enum|annotation"
                   r"|value|static)\s+)*)class\s+([A-Za-z_]\w*)", re.M)
SKIP = {"abstract", "sealed", "enum", "annotation"}


def classes(root=ROOT):
    """{full class name: source file} for every runnable top-level class in the test sources."""
    out = {}
    for d in TEST_DIRS:
        for dirpath, _, files in os.walk(os.path.join(root, d)):
            for f in sorted(files):
                if not f.endswith((".kt", ".java")):
                    continue
                path = os.path.join(dirpath, f)
                with open(path, encoding="utf-8") as fh:
                    src = fh.read()
                m = PACKAGE.search(src)
                pkg = m[1] + "." if m else ""
                for mods, name in CLASS.findall(src):
                    if not SKIP & set(mods.split()):
                        out[pkg + name] = os.path.relpath(path, root)
    return out


def seconds(path=os.path.join(os.path.dirname(os.path.abspath(__file__)), "seconds.txt")):
    """{full class name: measured seconds} of the slow classes."""
    with open(path, encoding="utf-8") as fh:
        return {c: int(s) for c, s in (row.split() for row in fh if row.strip() and not row.startswith("#"))}


def split(names, n, slow=None):
    """n sorted lists of about equal time; every name in exactly one."""
    slow = seconds() if slow is None else slow
    shards, load = [[] for _ in range(n)], [0] * n
    for c in sorted(names, key=lambda c: (-slow.get(c, 1), c)):
        i = load.index(min(load))
        shards[i].append(c)
        load[i] += slow.get(c, 1)
    return [sorted(s) for s in shards]


def measured(xml_dir):
    """{class: whole seconds} of every class that took 2 seconds or more, from the TEST-*.xml under xml_dir."""
    out = {}
    for dirpath, _, files in os.walk(xml_dir):
        for f in files:
            if f.startswith("TEST-") and f.endswith(".xml"):
                root = ET.parse(os.path.join(dirpath, f)).getroot()
                for s in ([root] if root.tag == "testsuite" else root.iter("testsuite")):
                    took = round(float(s.get("time") or 0))
                    if took >= 2:
                        out[s.get("name")] = took
    return out


def check(root, n):
    """Problems with the split: a test file with no class placed, a class placed twice or never, an empty shard."""
    found = classes(root)
    shards = split(found, n)
    problems = []
    placed = [c for s in shards for c in s]
    if sorted(placed) != sorted(found):
        problems.append("the shards do not hold every class exactly once")
    for i, s in enumerate(shards):
        if not s:
            problems.append(f"shard {i} is empty")
    files = set(found.values())
    for d in TEST_DIRS:
        for dirpath, _, fs in os.walk(os.path.join(root, d)):
            for f in fs:
                p = os.path.relpath(os.path.join(dirpath, f), root)
                if f.endswith((".kt", ".java")) and p not in files:
                    with open(os.path.join(root, p), encoding="utf-8") as fh:
                        if re.search(r"@(?:org\.junit\.)?Test\b", fh.read()):
                            problems.append(f"{p} has @Test but no top-level class was found")
    return found, shards, problems


def totals(xml_dir):
    """(tests, failures, errors, skipped, suite names) from the TEST-*.xml files under xml_dir."""
    t = [0, 0, 0, 0]
    suites = []
    for dirpath, _, files in os.walk(xml_dir):
        for f in sorted(files):
            if not (f.startswith("TEST-") and f.endswith(".xml")):
                continue
            root = ET.parse(os.path.join(dirpath, f)).getroot()
            for s in ([root] if root.tag == "testsuite" else root.iter("testsuite")):
                for i, k in enumerate(("tests", "failures", "errors", "skipped")):
                    t[i] += int(s.get(k) or 0)
                suites.append(s.get("name") or f)
    return t[0], t[1], t[2], t[3], suites


def aggregate(d, n):
    """Lines to print and the exit status for the shards' results under d (test-results-shard-0 .. n-1)."""
    lines, bad, seen, total = [], [], {}, [0, 0, 0, 0]
    for i in range(n):
        p = os.path.join(d, f"test-results-shard-{i}")
        if not os.path.isdir(p):
            bad.append(f"shard {i} uploaded no results")
            lines.append(f"shard {i}: missing")
            continue
        tests, fails, errs, skipped, suites = totals(p)
        for s in suites:
            if s in seen and seen[s] != i:
                bad.append(f"{s} ran in shard {seen[s]} and shard {i}")
            seen[s] = i
        for k, v in enumerate((tests, fails, errs, skipped)):
            total[k] += v
        lines.append(f"shard {i}: tests={tests} failures={fails} errors={errs} skipped={skipped} classes={len(suites)}")
    if total[0] == 0:
        bad.append("no tests ran")
    if total[1] or total[2]:
        bad.append(f"{total[1]} failures and {total[2]} errors")
    lines.append(f"TESTS total={total[0]} failures={total[1]} errors={total[2]} skipped={total[3]} shards={n} "
                 f"classes={len(seen)}")
    lines += [f"FAILED {b}" for b in bad]
    return lines, 1 if bad else 0


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("cmd", choices=("list", "check", "aggregate", "measure"))
    ap.add_argument("dir", nargs="?", help="aggregate, measure: the folder holding test-results-shard-N")
    ap.add_argument("--shard", type=int)
    ap.add_argument("--of", type=int, default=8)
    ap.add_argument("--root", default=ROOT)
    a = ap.parse_args(argv)
    if a.of < 1:
        ap.error("--of must be 1 or more")
    if a.cmd == "list":
        if a.shard is None or not 0 <= a.shard < a.of:
            ap.error("list needs --shard 0..N-1")
        print("\n".join(split(classes(a.root), a.of)[a.shard]))
        return 0
    if a.cmd == "check":
        found, shards, problems = check(a.root, a.of)
        print(f"shard check: {len(found)} classes in {len(set(found.values()))} files; shard sizes "
              + " ".join(str(len(s)) for s in shards))
        for p in problems:
            print(f"FAILED {p}")
        return 1 if problems else 0
    if not a.dir:
        ap.error(f"{a.cmd} needs DIR")
    if a.cmd == "measure":
        print("\n".join(f"{c} {t}" for c, t in sorted(measured(a.dir).items())))
        return 0
    lines, rc = aggregate(a.dir, a.of)
    print("\n".join(lines))
    return rc


if __name__ == "__main__":
    sys.exit(main())
