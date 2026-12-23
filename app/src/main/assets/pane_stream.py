"""Streams every pane's screen to the phone while the app is in front (2.2.20).

Run as: pane_stream.py __panes__ SECONDS SLOW KNOWN PHONE
  SECONDS  how long to run
  SLOW     1, or more to look less often (battery or data saver, a slow link, the app kept connected behind)
  KNOWN    JSON {pane id: digest}: the rows the phone still holds from an earlier stream, not sent again
  PHONE    a random word for the app's run: a new reader for it ends the one a dropped link left behind

It asks herdr over its local socket, so one SSH command serves all panes and an unchanged pane costs no traffic. Each
line it prints is one JSON object. Where herdr offers its events, an agent whose status turns is looked at that moment
(2.2.33); elsewhere at the next tick. Each line:
  {"n": ms, "p": pane, "t": terminal id, "a": session, "g": agent, "s": status, "d": digest, "f": from, "k": keep, "r": [rows], "h": n, "v": [rows]}
"n" is when the read began, in milliseconds since this program started. The pane's rows are now the rows the phone holds, from row "f" on, "k" of them, then "r". The last "h" of them are the
visible screen; when the rows don't end with it (a dialog over the output), "v" is the visible screen instead. Neither
is there for a pane scrolled back at the computer. {"ready": n} follows the first look at every pane,
{"gone": [ids]} names closed panes, and {"n": ms} is a sign of life: every pane was looked at in its time up to then. Read only: styled reads, which never move a full-screen
program (herdr scrolls the program itself for a plain read). Exits 3 when herdr's socket can't answer.
"""
import hashlib
import json
import os
import re
import select
import signal
import socket
import sys
import threading
import time

ROWS = 200
WAITING_ROWS = 1000  # an agent that starts to wait is read deep once, for the whole question
TICK = 0.5
GAP = {"blocked": 1.0, "working": 2.0}  # seconds between two looks at a pane, by status
IDLE_GAP = 5.0
EXACT_GAP = 15.0  # a working pane whose only change is its clock or spinner is sent this often
SIGN_OF_LIFE = 5.0
SETTLE = 0.05  # several turns at once, or a dialog still being drawn, make one look
SAVING = 3  # up to this pace the app is in front, and hears a sign of life as often as ever
OVERTIME = 10  # seconds past SECONDS at which the system ends the program, even in the middle of a write
CLOCK_ROWS = 3  # a clock or a spinner changes no more rows than this
ORDER = {"blocked": 0, "working": 1, "done": 2, "idle": 3}

ESCAPES = re.compile(r"\x1b(?:\][^\x07\x1b]*(?:\x07|\x1b\\)|\[[0-?]*[ -/]*[@-~]|[@-Z\\-_])")
TICKING = re.compile(r"[0-9]+|[\u2800-\u28ff\u273b\u2736\u2733\u2722\u273d\u273a\u00b7]")


def path():
    return os.environ.get("HERDR_SOCKET_PATH") or os.path.join(
        os.environ.get("XDG_CONFIG_HOME") or os.path.expanduser("~/.config"), "herdr", "herdr.sock")


def call(method, params):
    s = socket.socket(socket.AF_UNIX)
    s.settimeout(5)
    try:
        s.connect(path())
        s.sendall((json.dumps({"id": "herdrdroid-panes", "method": method, "params": params}) + "\n").encode())
        buf = b""
        while not buf.endswith(b"\n"):
            d = s.recv(1 << 20)
            if not d:
                break
            buf += d
    finally:
        s.close()
    r = json.loads(buf.decode("utf-8", "replace"))
    if "error" in r:
        raise LookupError(r["error"].get("code"))
    return r["result"]


def rows_of(text):
    rows = [r.rstrip() for r in ESCAPES.sub("", text).replace("\r", "").split("\n")]
    while rows and not rows[-1]:
        rows.pop()
    return rows


def read(pane, source, lines):
    return rows_of(call("pane.read", {"pane_id": pane, "source": source, "lines": lines,
                                      "format": "ansi", "strip_ansi": False})["read"]["text"])


def digest(rows):
    return hashlib.sha256("\n".join(rows).encode("utf-8", "replace")).hexdigest()[:16]


def change(old, new):
    """(from, keep, rest): new == old[from:from + keep] + rest, keeping the longest run."""
    best = (0, 0)
    if new:
        for a, row in enumerate(old):
            if row != new[0] or len(old) - a <= best[1]:
                continue
            k = 0
            while k < len(new) and a + k < len(old) and old[a + k] == new[k]:
                k += 1
            if k > best[1]:
                best = (a, k)
    return best[0], best[1], new[best[1]:]


def session(p):
    """As the app reads it from the pane list."""
    s, agent = p.get("agent_session") or {}, p.get("agent") or ""
    if agent and s.get("kind") == "id" and s.get("agent") == agent and s.get("value"):
        return s["value"]
    return ((p.get("tokens") or {}).get("bill_session") or "") if agent == "junie" else ""


def ticked(old, new):
    """Only a clock or a spinner moved: output whose new rows differ in a number is not that."""
    moved = [(a, b) for a, b in zip(old, new) if a != b]
    return len(old) == len(new) and len(moved) <= CLOCK_ROWS and all(TICKING.sub("", a) == TICKING.sub("", b) for a, b in moved)


class Turns:
    """Rests between two rounds, but no longer than until herdr says that an agent's status turned (2.2.33)."""

    def __init__(self):
        self.panes = None
        self.events = None

    def subscribe(self, panes):
        self.close()
        self.panes = panes
        s = socket.socket(socket.AF_UNIX)
        try:
            s.settimeout(5)
            s.connect(path())
            s.sendall((json.dumps({"id": "herdrdroid-turns", "method": "events.subscribe", "params": {"subscriptions": [
                {"type": "pane.agent_status_changed", "pane_id": i} for i in sorted(panes)]}}) + "\n").encode())
            first = b""
            while not first.endswith(b"\n"):
                d = s.recv(1 << 16)
                if not d:
                    raise OSError("closed")
                first += d
            if b'"error"' in first.split(b"\n")[0]:
                raise OSError("no events")
            self.events = s
        except OSError:
            s.close()  # an older herdr: the ticks alone, until the panes change

    def close(self):
        if self.events:
            self.events.close()
        self.events = None

    def rest(self, panes, seconds):
        wait = seconds
        if panes != self.panes:
            self.subscribe(panes)
            wait = 0  # what turned while it was asking is seen now
        if not self.events:
            time.sleep(wait)
        elif select.select([self.events], [], [], wait)[0]:
            try:
                told = self.events.recv(1 << 16)
            except OSError:
                told = b""
            if not told:  # herdr ended it: asked for again, after a whole tick
                self.close()
                self.panes = None
            time.sleep(SETTLE if told else seconds)


def end_with_the_channel():
    """Ends the program as soon as nobody can read its output, with nothing to write too: sshd counts a session until then."""
    def wait():
        p = select.poll()
        p.register(1, 0)  # no events asked for: only an error or a hang-up is told
        p.poll()
        os._exit(0)
    threading.Thread(target=wait, daemon=True).start()


def one_reader(phone):
    """Ends the reader an earlier connection of this phone left running, and lets the next one end this. No file."""
    if not sys.platform.startswith("linux"):
        return False  # no such sockets there: the old one ends with its channel, or by its alarm
    name = "\0herdrdroid-panes-%d-%s" % (os.getuid(), phone)
    for _ in range(20):
        s = socket.socket(socket.AF_UNIX)
        try:
            s.bind(name)
        except OSError:
            s.close()
            with socket.socket(socket.AF_UNIX) as old:
                try:
                    old.settimeout(1)
                    old.connect(name)
                except OSError:
                    pass
            time.sleep(0.05)
            continue
        s.listen(1)

        def wait():
            s.accept()
            os._exit(0)
        threading.Thread(target=wait, daemon=True).start()
        return True
    return False


def stream(seconds, slow, known, out, clock=time.monotonic, pause=None, alive=lambda: True):
    """Yields nothing; [out] gets each message. [known] digests spare panes the phone already holds."""
    pause = pause or Turns().rest
    start = clock()
    end = start + seconds
    held = {}  # pane -> {who, status, looked, rows, mark, screen, sent}
    ready = False
    spoke = start
    while clock() < end and alive():
        now = clock()
        panes = call("pane.list", {})["panes"]
        here = {p["pane_id"] for p in panes}
        gone = [i for i in held if i not in here]
        if gone:
            for i in gone:
                del held[i]
            out({"gone": gone})
            spoke = now
        for p in sorted(panes, key=lambda p: ORDER.get(p.get("agent_status"), 4)):
            pane, status = p["pane_id"], p.get("agent_status") or ""
            who = (p.get("terminal_id") or "", session(p), p.get("agent") or "")
            was = held.get(pane)
            if was and was["who"] != who:
                was = None
            turned = was is None or was["status"] != status
            if not turned and now - was["looked"] < GAP.get(status, IDLE_GAP) * slow:
                continue
            waiting = status == "blocked"
            began = int((clock() - start) * 1000)
            try:
                rows = read(pane, "recent", WAITING_ROWS if waiting and turned else ROWS)
                # Rows of the deep read stay: the next short read is only its end.
                view = None if (p.get("scroll") or {}).get("offset_from_bottom") else read(pane, "visible", ROWS)
            except (LookupError, KeyError):
                continue  # closed since the list
            screen = {} if view is None else {"h": len(view)} if not view or rows[-len(view):] == view else {"v": view}
            mark = digest(rows)
            # The occupant is part of it: the phone's rows of another session are never taken for these.
            token = digest([mark, *who])
            head = {"n": began, "p": pane, "t": who[0], "a": who[1], "g": who[2], "s": status, "d": token}
            state = {"who": who, "status": status, "looked": now, "rows": rows, "mark": mark, "screen": screen, "sent": now}
            if was:
                same = was["mark"] == mark and was["screen"] == screen
                only_ticking = status == "working" and ticked(was["rows"], rows) and now - was["sent"] < EXACT_GAP
                if not turned and (same or only_ticking):
                    was["looked"] = now
                    continue
                first, keep, rest = change(was["rows"], rows)
            elif known.get(pane) == token:
                held[pane] = state
                out({**head, "same": True, **screen})
                spoke = now
                continue
            else:
                first, keep, rest = 0, 0, rows
            held[pane] = state
            out({**head, "f": first, "k": keep, "r": rest, **screen})
            spoke = now
        if not ready:
            ready = True
            out({"ready": len(held)})
        elif now - spoke >= SIGN_OF_LIFE * (slow if slow > SAVING else 1):
            out({"n": int((now - start) * 1000)})  # a closed channel ends this program here
            spoke = now
        pause(here, TICK * slow)


def main(argv):
    parent = os.getppid()

    def out(m):
        # Bytes: the shell's locale may have no letter for a row.
        sys.stdout.buffer.write((json.dumps(m, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8", "replace"))
        sys.stdout.buffer.flush()

    try:
        signal.alarm(int(float(argv[1])) + OVERTIME)
        end_with_the_channel()
        if len(argv) > 4:
            one_reader(argv[4])
        known = json.loads(argv[3]) if len(argv) > 3 else {}
        stream(float(argv[1]), max(1.0, float(argv[2])), known, out, alive=lambda: os.getppid() == parent)
    except BrokenPipeError:
        os.dup2(os.open(os.devnull, os.O_WRONLY), 1)
    except (OSError, LookupError, KeyError, ValueError):
        sys.exit(3)


if __name__ == "__main__" and "__panes__" in sys.argv:
    main(sys.argv[sys.argv.index("__panes__"):])
