#!/usr/bin/env python3
"""A scripted herdr for the loop tests. It reads its script from FAKE_HERDR_HOME.

Files in that folder:
  snapshot.json   the answer to `api snapshot`
  screen.txt      the answer to `pane read`
  typed.txt       appended by `agent prompt`, one "pane<TAB>text" line per call
  change_after    when present, the Nth `api snapshot` call onward uses change_agent
  change_agent    the agent name to substitute from that call on
"""
import json
import os
from pathlib import Path
import sys

home = Path(os.environ["FAKE_HERDR_HOME"])
args = sys.argv[1:]

if args[:2] == ["api", "snapshot"]:
    counter = home / "snapshots"
    n = int(counter.read_text()) if counter.exists() else 0
    n += 1
    counter.write_text(str(n))
    snap = json.loads((home / "snapshot.json").read_text())
    after = home / "change_after"
    change = home / "change_agent"
    if after.exists() and change.exists() and n >= int(after.read_text()):
        for a in snap["result"]["snapshot"]["agents"]:
            a["agent"] = change.read_text().strip()
    sys.stdout.write(json.dumps(snap))
elif args[:2] == ["pane", "read"]:
    sys.stdout.write((home / "screen.txt").read_text())
elif args[:2] == ["agent", "prompt"]:
    pid, text = args[2], args[3]
    with open(home / "typed.txt", "a", encoding="utf-8") as f:
        f.write(pid + "\t" + text + "\n")
else:
    sys.exit(1)
