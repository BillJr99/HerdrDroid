#!/usr/bin/env python3
"""Compare an Android lint report against the checked-in error baseline.

Usage: lint_gate.py <lint report path>

Prints "lint errors: N (baseline B)" and exits 1 when N > B. When the report
lists the error ids, the ids that are new over the baseline are printed too.
"""

import re
import sys
from pathlib import Path

BASELINE = Path(__file__).with_name("lint-baseline.txt")

ERROR_LINE = re.compile(r"^([0-9]+) errors?, .*")
COUNT_LINE = re.compile(r"Lint found ([0-9]+) errors?,")


def read_baseline():
    text = BASELINE.read_text(encoding="utf-8")
    match = re.search(r"\d+", text)
    if match is None:
        raise SystemExit(f"no baseline number in {BASELINE}")
    return int(match.group(0))


def parse_report(path):
    text = Path(path).read_text(encoding="utf-8", errors="replace")
    count = None
    for line in text.splitlines():
        stripped = line.strip()
        match = ERROR_LINE.match(stripped) or COUNT_LINE.search(stripped)
        if match:
            count = int(match.group(1))
            break
    return count, text


def error_ids(text):
    ids = []
    for line in text.splitlines():
        stripped = line.strip()
        if stripped.startswith("Error:"):
            match = re.search(r"\[([\w-]+)\]", stripped)
            if match:
                ids.append(match.group(1))
    return ids


def main(argv):
    if len(argv) != 2:
        print(f"usage: {Path(argv[0]).name} <lint report path>", file=sys.stderr)
        return 2

    baseline = read_baseline()
    count, text = parse_report(argv[1])
    if count is None:
        print("::error::no lint error count line in the report")
        return 1

    print(f"lint errors: {count} (baseline {baseline})")
    if count > baseline:
        new_ids = error_ids(text)
        if new_ids:
            print("new error ids: " + " ".join(new_ids))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
