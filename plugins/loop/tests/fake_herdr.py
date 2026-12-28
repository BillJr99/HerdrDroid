#!/usr/bin/env python3
"""A scripted herdr for the loop tests. It reads its script from FAKE_HERDR_HOME.

Files in that folder:
  snapshot.json   the answer to `api snapshot`
  screen.txt      the answer to `pane read`
  screen2.txt     from the read named by read_after, the screen this call returns
  typed.txt       appended by `agent prompt`, one "pane<TAB>text" line per call
  change_after    when present, the Nth `api snapshot` call onward uses the change files
  change_agent    the agent name to substitute from that call on
  change_status   the agent_status to substitute from that call on
  change_session  the agent_session value to substitute from that call on
  read_after      the `pane read` call number that first returns screen2.txt
  fail_prompt     when present, `agent prompt` exits 1 without recording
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
    if after.exists() and n >= int(after.read_text()):
        for a in snap["result"]["snapshot"]["agents"]:
            for name, key in (("change_agent", "agent"), ("change_status", "agent_status")):
                change = home / name
                if change.exists():
                    a[key] = change.read_text().strip()
            session = home / "change_session"
            if session.exists():
                a["agent_session"] = {"kind": "id", "value": session.read_text().strip(), "agent": a.get("agent", "")}
    sys.stdout.write(json.dumps(snap))
elif args[:2] == ["pane", "read"]:
    counter = home / "reads"
    n = int(counter.read_text()) if counter.exists() else 0
    n += 1
    counter.write_text(str(n))
    after = home / "read_after"
    second = home / "screen2.txt"
    if after.exists() and second.exists() and n >= int(after.read_text()):
        sys.stdout.write(second.read_text())
    else:
        sys.stdout.write((home / "screen.txt").read_text())
elif args[:2] == ["agent", "prompt"]:
    if (home / "fail_prompt").exists():
        sys.exit(1)
    if args[3].startswith("-") and args[3] != "--":
        sys.exit(2)
    pid, text = args[2], args[4] if args[3] == "--" else args[3]
    with open(home / "typed.txt", "a", encoding="utf-8") as f:
        f.write(pid + "\t" + text + "\n")
else:
    sys.exit(1)
