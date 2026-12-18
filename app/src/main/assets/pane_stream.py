"""Streams every pane's screen to the phone while the app is in front (2.2.20).

Run as: pane_stream.py __panes__ SECONDS SLOW KNOWN
  SECONDS  how long to run
  SLOW     1, or more to look less often (battery or data saver, a slow link)
  KNOWN    JSON {pane id: digest}: the rows the phone still holds from an earlier stream, not sent again

It asks herdr over its local socket, so one SSH command serves all panes and an unchanged pane costs no traffic. Each
line it prints is one JSON object:
  {"p": pane, "t": terminal id, "a": session, "s": status, "d": digest, "f": from, "k": keep, "r": [rows], "h": n, "v": [rows]}
The pane's rows are now the rows the phone holds, from row "f" on, "k" of them, then "r". The last "h" of them are the
visible screen; when the rows don't end with it (a dialog over the output), "v" is the visible screen instead. Neither
is there for a pane scrolled back at the computer. {"ready": n} follows the first look at every pane,
{"gone": [ids]} names closed panes, and {} is a sign of life. Read only: styled reads, which never move a full-screen
program (herdr scrolls the program itself for a plain read). Exits 3 when herdr's socket can't answer.
"""
import hashlib
import json
import os
import re
import socket
import sys
import time

ROWS = 200
WAITING_ROWS = 1000  # an agent that starts to wait is read deep once, for the whole question
TICK = 0.5
GAP = {"blocked": 1.0, "working": 2.0}  # seconds between two looks at a pane, by status
IDLE_GAP = 5.0
EXACT_GAP = 15.0  # a working pane whose only change is its clock or spinner is sent this often
SIGN_OF_LIFE = 10.0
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
    return (p.get("agent_session") or {}).get("value") or (p.get("tokens") or {}).get("bill_session") or ""


def stream(seconds, slow, known, out, clock=time.monotonic, sleep=time.sleep, alive=lambda: True):
    """Yields nothing; [out] gets each message. [known] digests spare panes the phone already holds."""
    end = clock() + seconds
    held = {}  # pane -> {rows, digest, quiet, looked, sent, status, view}
    ready = False
    spoke = clock()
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
            who = (p.get("terminal_id") or "", session(p))
            was = held.get(pane)
            if was and was["who"] != who:
                was = None
            turned = was is None or was["status"] != status
            if not turned and now - was["looked"] < GAP.get(status, IDLE_GAP) * slow:
                continue
            waiting = status == "blocked"
            try:
                rows = read(pane, "recent", WAITING_ROWS if waiting and turned else ROWS)
                # Rows of the deep read stay: the next short read is only its end.
                view = None if (p.get("scroll") or {}).get("offset_from_bottom") else read(pane, "visible", ROWS)
            except (LookupError, KeyError):
                continue  # closed since the list
            screen = {} if view is None else {"h": len(view)} if not view or rows[-len(view):] == view else {"v": view}
            mark = digest(rows)
            # The occupant is part of it: the phone's rows of another session are never taken for these.
            token = digest([mark, who[0], who[1]])
            quiet = digest([TICKING.sub("", r) for r in rows])
            state = {"who": who, "status": status, "looked": now, "rows": rows, "mark": mark, "quiet": quiet, "screen": screen, "sent": now}
            if was:
                same = was["mark"] == mark and was["screen"] == screen
                only_ticking = status == "working" and was["quiet"] == quiet and now - was["sent"] < EXACT_GAP
                if not turned and (same or only_ticking):
                    was["looked"] = now
                    continue
                first, keep, rest = change(was["rows"], rows)
            elif known.get(pane) == token:
                held[pane] = state
                out({"p": pane, "t": who[0], "a": who[1], "s": status, "d": token, "same": True, **screen})
                spoke = now
                continue
            else:
                first, keep, rest = 0, 0, rows
            held[pane] = state
            out({"p": pane, "t": who[0], "a": who[1], "s": status, "d": token, "f": first, "k": keep, "r": rest, **screen})
            spoke = now
        if not ready:
            ready = True
            out({"ready": len(held)})
        elif now - spoke >= SIGN_OF_LIFE:
            out({})  # a closed channel ends this program here
            spoke = now
        sleep(TICK * slow)


def main(argv):
    parent = os.getppid()

    def out(m):
        sys.stdout.write(json.dumps(m, ensure_ascii=False, separators=(",", ":")) + "\n")
        sys.stdout.flush()

    try:
        known = json.loads(argv[3]) if len(argv) > 3 else {}
        stream(float(argv[1]), max(1.0, float(argv[2])), known, out, alive=lambda: os.getppid() == parent)
    except BrokenPipeError:
        os.dup2(os.open(os.devnull, os.O_WRONLY), 1)
    except (OSError, LookupError, KeyError, ValueError):
        sys.exit(3)


if __name__ == "__main__" and "__panes__" in sys.argv:
    main(sys.argv[sys.argv.index("__panes__"):])
