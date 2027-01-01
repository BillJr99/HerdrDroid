#!/usr/bin/env python3
"""Return app answers to an idle editor. Never repeat an uncertain submission."""
from contextlib import contextmanager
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
PRIVATE = "Check this private or changed question."
DELIVERY_WINDOW = 24 * 60 * 60
TOO_OLD = "The answer waited 24 hours for delivery. Check with the original asker."
ERRORS = (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError,
          loop.Failure, loop.private_panes.Unreadable)


def message(row, now):
    """Share the space between questions so a long title cannot crowd out its answer."""
    def field(value, limit):
        text = store.line(value)
        return text if len(text) <= limit else text[:limit - 1] + "…"

    late = " (after the time limit)" if now >= row["expires"] else ""
    prefix = "Answer to " + row["id"] + late + ": "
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
        return PRIVATE
    if pane.get("agent_status") not in ("idle", "done"):
        return "busy"
    text = loop.screen(pid)
    return loop.ready(row, pane, text, names, ids)


def pending(row):
    return (row["state"] == "answered" and row["decided_by"] == "app"
            and not row["acked"] and not row["delivered"]
            and row.get("delivery", "answered") in ("answered", "sent"))


def deliver_pending():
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
        elif not row.get("decided_at") or row["decided_at"] >= row["expires"]:
            reason = "No timely answer was recorded."
        elif time.time() >= row["decided_at"] + DELIVERY_WINDOW:
            reason = TOO_OLD
        elif row["private"] or row["digest"] != store.digest({k: row[k] for k in store.CORE_KEYS}):
            reason = PRIVATE
        else:
            try:
                reason = check(row) or check(row)
            except ERRORS:
                continue
            if reason and reason not in (CHANGED, PRIVATE):
                continue
        # Queue exit replaces and fsyncs the record before Herdr can take input.
        # The sender lock keeps other passes from treating a live attempt as a crash.
        with store.queue(time.time()) as records:
            current = records.get(row["id"])
            if current != row:
                continue
            if reason:
                failed(current, reason)
                continue
            current.update(delivery="sent", delivery_note=UNCLEAR)

        now = time.time()
        if now >= row["decided_at"] + DELIVERY_WINDOW:
            reason = TOO_OLD
        else:
            try:
                loop.call("agent", "prompt", pid, "--", message(row, now))
            except ERRORS:
                reason = UNCLEAR

        # Preserve any acknowledgement made while the prompt was in flight.
        with store.queue(time.time()) as records:
            current = records.get(row["id"])
            if not current or current.get("delivery") != "sent" or current["digest"] != row["digest"]:
                continue
            if reason:
                failed(current, reason)
            else:
                current.update(delivery="delivered", delivery_note="", delivered=True)


def enabled():
    plugins = json.loads(loop.call("plugin", "list", "--json", timeout=4))["result"]["plugins"]
    if not isinstance(plugins, list):
        raise ValueError("unreadable plugin list")
    for plugin in plugins:
        if plugin["plugin_id"] == store.PLUGIN_ID:
            if not isinstance(plugin["enabled"], bool):
                raise ValueError("unknown plugin state")
            if not plugin["enabled"]:
                return False
            if not isinstance(plugin["plugin_root"], str) or not plugin["plugin_root"]:
                raise ValueError("unknown plugin directory")
            return plugin["plugin_root"] == str(ROOT)
    return False


@contextmanager
def sender_lock():
    with store.queue(time.time()):
        fd = os.open(Path(store.folder()) / "delivery.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    try:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            yield None
        else:
            os.ftruncate(fd, 0)
            yield fd
    finally:
        os.close(fd)


def once():
    with sender_lock() as fd:
        if fd is not None:
            deliver_pending()


def worker():
    with sender_lock() as fd:
        if fd is None:
            return
        while True:
            try:
                if not enabled():
                    return
                # Only the managed worker advertises delivery to question hooks.
                os.lseek(fd, 0, os.SEEK_SET)
                os.write(fd, b"1")
                deliver_pending()
            except ERRORS + (store.Stop,):
                pass
            time.sleep(5)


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
