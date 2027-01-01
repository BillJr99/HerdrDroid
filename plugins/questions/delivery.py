#!/usr/bin/env python3
"""Return app answers to an idle editor. Never repeat an uncertain submission."""
import fcntl
from importlib.machinery import SourceFileLoader
from importlib.util import module_from_spec, spec_from_loader
import json
import os
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
import loop

loader = SourceFileLoader("questions", str(ROOT / "user-question"))
store = module_from_spec(spec_from_loader(loader.name, loader))
loader.exec_module(store)

UNCLEAR = "Check the pane before passing on this answer. Submission could not be confirmed."
CHANGED = "Check the original request. The asking agent or terminal is gone or has changed."
ERRORS = (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError,
          loop.Failure, loop.private_panes.Unreadable)


def message(row):
    """Share the space between questions so a long title cannot crowd out its answer."""
    def field(value, limit):
        text = store.line(value)
        return text if len(text) <= limit else text[:limit - 1] + "…"

    prefix = "Answer to " + row["id"] + ": "
    questions = row["questions"]
    if not 1 <= len(questions) <= 4:
        raise ValueError("invalid question count")
    budget = (1024 - len(prefix)) // len(questions) - 6
    pairs = []
    for index, question in enumerate(questions):
        picks = [a for a in row["answers"] if a["question"] == index]
        if not picks:
            raise ValueError("missing answer")
        values = ["(skipped)" if a["skipped"] else a["label"] or a["text"] for a in picks]
        answer = field(", ".join(values), budget // 2)
        pairs.append(field(question["text"], budget - len(answer)) + " = " + answer)
    return prefix + " | ".join(pairs)


def failed(row, why):
    row.update(delivery="failed", delivery_note=why)


def check(row):
    """Use the same session, privacy and editor checks as a Loop round."""
    pid = row["pane"]
    pane = loop.snapshot().get(pid)
    if (not pane or pane["tab_id"] != row["tab"] or pane["agent"] != row["agent"]
            or not all(loop.occupant(pane)) or loop.occupant(pane) != row.get("occupant")):
        return CHANGED
    names, ids = loop.private_lists()
    if store.is_private(pid, row["tab"], row["agent"]) or loop.private_panes.is_private(
            names, ids, pane["agent"], pane["tab"], pane["label"], pid):
        return "private"
    if pane.get("agent_status") not in ("idle", "done"):
        return "busy"
    text = loop.screen(pid)
    if loop.DIALOG.search(loop.SGR.sub("", text)):
        return "question"
    return loop.ready(row, pane, text, names, ids)


def pending(row):
    return (row["state"] == "answered" and row["decided_by"] == "app"
            and not row["acked"] and not row["delivered"]
            and row.get("delivery", "answered") in ("answered", "sent"))


def once():
    with store.queue(time.time()) as records:
        waiting = sorted(filter(pending, records.values()), key=lambda r: r["created"])
    seen = set()
    for row in waiting:
        pid = row["pane"]
        if pid in seen:
            continue
        seen.add(pid)
        if row.get("delivery") == "sent":
            reason = UNCLEAR
        elif row["expires"] <= time.time():
            reason = "The question timed out before delivery."
        elif row["private"] or row["digest"] != store.digest({k: row[k] for k in store.CORE_KEYS}):
            reason = "Check this private or changed question."
        else:
            try:
                body = message(row)
                reason = check(row) or check(row)
            except ERRORS:
                continue
            if reason and reason != CHANGED:
                continue
        # Another worker or an acknowledgement may have won during the screen reads.
        with store.queue(time.time()) as records:
            current = records.get(row["id"])
            if current != row:
                continue
            if reason:
                failed(current, reason)
                continue
            # Write and fsync before Herdr can take any input. A crash leaves a visible
            # uncertain attempt, even if it happens before the command returns.
            current.update(delivery="sent", delivery_note=UNCLEAR)
            store.write(current)
            if current["expires"] <= time.time():
                failed(current, "The question timed out before delivery.")
                continue
            try:
                loop.call("agent", "prompt", pid, "--", body)
            except ERRORS:
                failed(current, UNCLEAR)
            else:
                current.update(delivery="delivered", delivery_note="", delivered=True)


def enabled():
    plugins = json.loads(loop.call("plugin", "list", "--json", timeout=4))["result"]["plugins"]
    return any(p.get("plugin_id") == store.PLUGIN_ID and p.get("enabled") is True
               and p.get("plugin_root") == str(ROOT) for p in plugins)


def worker():
    with store.queue(time.time()):
        fd = os.open(Path(store.folder()) / "delivery.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    try:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        while enabled():
            try:
                once()
            except ERRORS + (store.Stop,):
                pass
            time.sleep(5)
    finally:
        os.close(fd)


if __name__ == "__main__":
    if sys.argv[1:] == ["startup"]:
        subprocess.Popen([sys.executable, "-I", "-B", str(ROOT / "delivery.py"), "worker"],
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         start_new_session=True, cwd=store.home())
    elif sys.argv[1:] == ["worker"]:
        worker()
    elif sys.argv[1:] == ["once"]:
        once()
    else:
        sys.exit("usage: delivery.py once | startup | worker")
