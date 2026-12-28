#!/usr/bin/env python3
"""check_parts.py BEFORE PARTS: every part of a tour is there, and every listed check ran.
Report new checks and reject duplicates (docs/tour.md).
Test: python3 -I tools/tour/test_index.py"""
import sys
import pathlib
from collections import Counter

# The artifacts of the parts, in step with the matrices of .github/workflows/tour.yml.
EXPECTED = [f"tour-emulator-{n}" for n in range(1, 11)] + \
    ["tour-emulator-speed", "tour-emulator-memory-1", "tour-emulator-memory-2",
     "tour-emulator-still-1", "tour-emulator-still-2"] + \
    [f"tour-sizes-{n}" for n in range(1, 17)]


def walk_key(line):
    """The identity of a check: the scene, its part, the size, theme and letters it ran with."""
    import json
    d = json.loads(line)
    return f"{d['scene']}|{d['part']}|{d['size']}|{d['dark']}|{d['font']}"


def main(before, parts):
    wanted = [line for line in pathlib.Path(before).read_text(encoding="utf-8").splitlines()
              if line and not line.startswith("#")]
    got = []
    for f in sorted(pathlib.Path(parts).rglob("*.jsonl")):
        for line in f.read_text(encoding="utf-8").splitlines():
            if '"passed"' in line:
                got.append(walk_key(line))
    expected, found = Counter(wanted), Counter(got)
    missing = expected - found
    extra = found.keys() - expected.keys()
    double = found - expected - Counter(extra)
    absent = [name for name in EXPECTED if not (pathlib.Path(parts) / name).is_dir()]
    print(f"{len(wanted)} checks in the list, {len(got)} found")
    for name in absent:
        print(f"::error::the part {name} is missing")
    for key, n in sorted(missing.items()):
        print(f"::error::missing {n}x: {key}")
    for key, n in sorted(double.items()):
        print(f"::error::double {n}x: {key}")
    if absent or missing or double:
        sys.exit(1)
    for key in sorted(extra):
        print(f"new check: {key}, add it to parts-before.txt")
    print("every part and listed check is present, with no duplicates")


if __name__ == "__main__":
    if len(sys.argv) < 3:
        print("Usage: check_parts.py <before_parts_file> <parts_directory>")
        sys.exit(1)
    main(sys.argv[1], sys.argv[2])
