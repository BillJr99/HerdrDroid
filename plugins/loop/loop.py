#!/usr/bin/env python3
"""Long loops on one idle pane. The program types a prompt, never an answer.

One loop is one file in the plugin's state folder. A round types only when the pane is idle, its box is
empty, no question is open and the occupant is the same agent and terminal as at the start. A round never
types into a question or an approval. The prompt text is never written to a log or printed by a command.
"""
import contextlib
import fcntl
import hashlib
import hmac
import json
import os
from pathlib import Path
import pwd
import re
import secrets
import stat
import subprocess
import sys
import tempfile
import time
import unicodedata

sys.path.insert(0, str(Path(__file__).resolve().parent))
import private_panes

VERSION = "1.0.0"
PLUGIN_ID = "herdrdroid.loop"
HOME = Path(pwd.getpwuid(os.getuid()).pw_dir)
STATE = Path(os.environ.get("HERDR_PLUGIN_STATE_DIR") or (HOME / ".local/state/herdr/plugins" / PLUGIN_ID))
LOOPS = STATE / "loops"
CONFIG = HOME / ".config/herdr/agent-startup.json"
BINS = [HOME / ".local/bin", HOME / "bin"]
SYSTEM = [Path(d) for d in ("/usr/local/bin", "/opt/homebrew/bin", "/usr/bin", "/bin")]
PANE = re.compile(r"[A-Za-z0-9][A-Za-z0-9:._-]{0,95}")
BOX = re.compile(r"^\s*[❯›>]\s*(.*)$")
#: What may stand around the phrase on its line: a bullet, quotes, bold marks, a full stop.
TRIM = " \t●⏺•*_`\"'.!"
MIN_INTERVAL = 5
MAX_PHRASE_ROUNDS = 50
TICK = 60
MAX_REQUEST = 64_000
COMMANDS = ("start", "stop", "list", "info", "once", "run", "shutdown")
NO_STDIN = ("list", "info", "once", "run", "shutdown")


class Failure(Exception):
    def __init__(self, code, message):
        self.response = {"ok": False, "error": {"code": code, "message": message}}


def tool(*names):
    paths = [d / n for n in names for d in BINS + SYSTEM]
    return next((p for p in paths if p.is_file() and os.access(p, os.X_OK)), None)


def herdr_bin():
    """The server's herdr, or HERDR_BIN_PATH when the app or a test names one."""
    env = os.environ.get("HERDR_BIN_PATH")
    if env and os.path.isfile(env) and os.access(env, os.X_OK):
        return Path(env)
    found = tool("herdr")
    if found is None:
        raise Failure("herdr", "herdr was not found on this server.")
    return found


def environment():
    env = {"HOME": str(HOME), "PATH": os.pathsep.join(map(str, SYSTEM + BINS)), "LANG": "C.UTF-8"}
    for key in ("HERDR_SOCKET_PATH", "HERDR_BIN_PATH", "HERDR_ENV", "HERDR_SESSION", "XDG_RUNTIME_DIR", "FAKE_HERDR_HOME"):
        if key in os.environ:
            env[key] = os.environ[key]
    return env


def call(*args, timeout=10):
    return subprocess.run([str(herdr_bin()), *args], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, timeout=timeout, env=environment(), check=True).stdout.decode()


def read_json(path, missing=None):
    try:
        with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as f:
            if stat.S_ISREG(os.fstat(f.fileno()).st_mode):
                raw = f.read(1048577)
                if len(raw) <= 1048576:
                    obj = json.loads(raw)
                    if isinstance(obj, dict):
                        return obj
    except FileNotFoundError:
        return missing
    except (ValueError, OSError, RecursionError):
        pass
    return None


def write_json(path, data):
    path.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix="." + path.name + ".", dir=str(path.parent))
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(json.dumps(data, separators=(",", ":")).encode())
            f.flush()
            os.fchmod(f.fileno(), 0o600)
            os.fsync(f.fileno())
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def snapshot():
    """The pane list, by pane id. A tab label may hold a space; only the pane id is required."""
    data = json.loads(call("api", "snapshot"))
    result = data.get("result", data)
    snap = result.get("snapshot", result)
    tabs = {t["tab_id"]: t["label"] for t in snap["tabs"]}
    panes = {p["pane_id"]: p for p in snap.get("panes", [])}
    found = {}
    for a in snap["agents"]:
        pid = a["pane_id"]
        if not PANE.fullmatch(pid) or not isinstance(a.get("agent"), str) or not a["agent"].strip():
            continue
        tab = tabs.get(a["tab_id"]) or ""
        label = panes.get(pid, {}).get("label") or tab
        found[pid] = dict(a, tab=tab, label=label)
    return found


def occupant(p):
    """The agent, terminal and session the loop started for. Advice's event uses the terminal."""
    session = p.get("agent_session")
    sid = session.get("value") if isinstance(session, dict) else None
    return [str(p.get("agent") or ""), str(p.get("terminal_id") or ""), str(sid or "")]


def screen(pid):
    text = call("pane", "read", pid, "--source", "visible", "--format", "text")
    if text.startswith("{"):
        try:
            text = json.loads(text)["result"]["text"]
        except (KeyError, ValueError, TypeError):
            pass
    return text.strip()


def box_state(text):
    """None when the screen shows no input box at all, else "empty" or "draft"."""
    lines = text.splitlines()
    if re.search(r"Queued follow-up inputs|Enter to (select|confirm|approve|submit)|Esc to (cancel|deny|reject)", text, re.I):
        return None
    # A bare chevron can belong to a menu or to quoted output. Require the whole composer.
    def rule(line):
        return re.fullmatch(r"─{3,}", line.strip())

    for i in reversed(range(len(lines))):
        mark = BOX.match(lines[i])
        if not mark:
            continue
        if i == 0 or not rule(lines[i - 1]):
            return None
        if mark.group(1).strip():
            return "draft"
        for line in lines[i + 1:]:
            if rule(line):
                return "empty"
            if line.strip():
                return "draft"
        return None
    return None


def phrase_said(phrase, text):
    """The phrase stands on a line of its own in the agent's newest reply: above the input box, below your last prompt.
    A line of its own, because the prompt that asks for the phrase is on the screen too, and agents add lines such as
    the time they took after their reply."""
    lines = text.splitlines()
    marks = [i for i, line in enumerate(lines) if BOX.match(line)]
    if not marks:
        return False
    since = marks[-2] + 1 if len(marks) > 1 else 0
    return any(line.strip(TRIM) == phrase.strip(TRIM) for line in lines[since:marks[-1]])


def loop_path(pane):
    return LOOPS / (pane + ".json")


def write_loop(loop):
    write_json(loop_path(loop["pane"]), loop)


def read_loop(pane):
    return read_json(loop_path(pane))


def read_loops():
    if not LOOPS.is_dir():
        return []
    out = []
    for path in sorted(LOOPS.glob("*.json")):
        loop = read_json(path)
        if isinstance(loop, dict) and loop.get("pane") == path.stem and PANE.fullmatch(path.stem):
            out.append(loop)
    return out


def remove_loop(pane):
    try:
        os.unlink(loop_path(pane))
    except FileNotFoundError:
        pass


def public(loop):
    """The loop as the app lists it. The prompt is never in it."""
    return {k: v for k, v in loop.items() if k != "prompt"}


def stored_verifier():
    """Only a private, regular verifier file is accepted. Never store a reusable start token."""
    try:
        fd = os.open(STATE / "token", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "rb") as f:
            st = os.fstat(fd)
            if (stat.S_ISREG(st.st_mode) and st.st_uid == os.getuid() and st.st_nlink == 1
                    and stat.S_IMODE(st.st_mode) == 0o600):
                value = f.read(66).removesuffix(b"\n")
                if re.fullmatch(b"[0-9a-f]{64}", value):
                    return value
    except OSError:
        pass
    return b""


def take_lock():
    try:
        STATE.mkdir(parents=True, mode=0o700, exist_ok=True)
        fd = os.open(STATE / "lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    except OSError:
        return None
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return fd
    except OSError:
        os.close(fd)
        return None


def locked():
    """True when another process holds the one runner lock."""
    try:
        STATE.mkdir(parents=True, mode=0o700, exist_ok=True)
        fd = os.open(STATE / "lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    except OSError:
        return False
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return False
    except OSError:
        return True
    finally:
        os.close(fd)


@contextlib.contextmanager
def state_lock():
    """The short lock around every read-change-write of a loop file."""
    STATE.mkdir(parents=True, mode=0o700, exist_ok=True)
    fd = os.open(STATE / "state.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        yield
    finally:
        os.close(fd)


def private_lists():
    """(names, pane_ids) from the pane setup file. Unreadable is fatal for a round: nothing is typed."""
    return private_panes.read_private(CONFIG)


def ready(loop, p, text, names, pane_ids):
    """Why this round cannot type, or None when it can."""
    if p is None:
        return "pane closed"
    if not all(occupant(p)) or occupant(p) != loop.get("occupant"):
        return "agent changed"
    if private_panes.is_private(names, pane_ids, p.get("agent"), p.get("tab"), p.get("label"), p.get("pane_id")):
        return "private"
    status = p.get("agent_status")
    if status == "blocked":
        return "question"
    if status not in ("idle", "done"):
        return "busy"
    if text is None:
        return "unreadable screen"
    state = box_state(text)
    if state is None:
        return "no box"
    if state == "draft":
        return "draft"
    return None


def remember(loop, reason, now):
    loop["last"] = {"reason": reason, "at": now}
    try:
        write_loop(loop)
    except OSError:
        pass
    return reason


def do_round(loop, now):
    """One round of one loop. Returns what happened; the prompt is never in the answer."""
    pane = loop["pane"]
    with state_lock():
        current = read_loop(pane)
        if current is None or current.get("id") != loop.get("id"):
            return "stopped"
        loop = current
        if shutdown_requested():
            return "stopped"
        if loop["rounds_done"] >= loop["rounds"]:
            remove_loop(pane)
            return "rounds"
        if now < loop["next_round"]:
            return "not due"
        check_prompt(loop["prompt"])
        try:
            snap = snapshot()
            p = snap.get(pane)
            names, pane_ids = private_lists()
            text = screen(pane) if p is not None else None
        except private_panes.Unreadable:
            return remember(loop, "private list unreadable", now)
        except (OSError, ValueError, subprocess.SubprocessError):
            return remember(loop, "unreadable", now)
        reason = ready(loop, p, text, names, pane_ids)
        if reason:
            if reason == "pane closed":
                remove_loop(pane)
                return reason
            return remember(loop, reason, now)
        if loop.get("phrase") and phrase_said(loop["phrase"], text or ""):
            remove_loop(pane)
            return "phrase"
        # Right before typing, look again: all of it, not only the agent.
        try:
            snap = snapshot()
            p = snap.get(pane)
            names, pane_ids = private_lists()
            text = screen(pane) if p is not None else None
        except private_panes.Unreadable:
            return remember(loop, "private list unreadable", now)
        except (OSError, ValueError, subprocess.SubprocessError):
            return remember(loop, "unreadable", now)
        reason = ready(loop, p, text, names, pane_ids)
        if reason:
            if reason == "pane closed":
                remove_loop(pane)
                return reason
            return remember(loop, reason, now)
        if loop.get("phrase") and phrase_said(loop["phrase"], text or ""):
            remove_loop(pane)
            return "phrase"
        # Count the round before typing: an unclear send is still one round, never typed twice.
        loop["rounds_done"] = loop.get("rounds_done", 0) + 1
        loop["next_round"] = now + loop["interval"] * 60
        loop["last"] = {"reason": "not confirmed", "at": now}
        write_loop(loop)
        sent = False
        try:
            call("agent", "prompt", pane, loop["prompt"])
            sent = True
        except (OSError, ValueError, subprocess.SubprocessError):
            pass
        if sent:
            loop["last"] = {"reason": "sent", "at": now}
            write_loop(loop)
        if loop.get("rounds") and loop["rounds_done"] >= loop["rounds"]:
            remove_loop(pane)
            return "rounds"
        return "typed" if sent else "not confirmed"


def due_rounds(now):
    """At most one round per loop, under the one runner lock. One bad loop never stops the others."""
    rounds = skipped = stopped = 0
    for loop in read_loops():
        try:
            if now < loop.get("next_round", 0) and loop["rounds_done"] < loop["rounds"]:
                continue
            outcome = do_round(loop, now)
        except Exception:
            outcome = "error"
        if outcome in ("typed", "not confirmed"):
            rounds += 1
        elif outcome in ("rounds", "phrase", "pane closed", "stopped"):
            stopped += 1
        else:
            skipped += 1
    return {"rounds": rounds, "skipped": skipped, "stopped": stopped}


def check_prompt(prompt):
    if not isinstance(prompt, str) or not prompt.strip():
        raise Failure("prompt", "A prompt is required.")
    if any(line.lstrip().startswith(("/", "!", "#")) for line in prompt.splitlines()):
        raise Failure("prompt", "A command, a shell prompt and a memory prompt are not loop prompts.")
    if any(c != "\n" and unicodedata.category(c) in ("Cc", "Cs", "Zl", "Zp") for c in prompt):
        raise Failure("prompt", "The prompt holds a control character.")
    if len(prompt.encode("utf-8")) > MAX_REQUEST:
        raise Failure("prompt", "The prompt is too large.")


def start(data):
    token = data.get("token")
    if (not isinstance(token, str) or not re.fullmatch(r"[0-9a-f]{64}", token)
            or not hmac.compare_digest(hashlib.sha256(token.encode("ascii")).hexdigest().encode("ascii"), stored_verifier())):
        raise Failure("token", "A start token is required.")
    pane = data.get("pane")
    if not isinstance(pane, str) or not PANE.fullmatch(pane):
        raise Failure("pane", "A valid pane id is required.")
    check_prompt(data.get("prompt"))
    prompt = data["prompt"]
    interval = data.get("interval", MIN_INTERVAL)
    if not isinstance(interval, int) or isinstance(interval, bool) or interval < MIN_INTERVAL:
        raise Failure("interval", f"The interval is at least {MIN_INTERVAL} minutes.")
    rounds = data.get("rounds")
    phrase = data.get("phrase")
    if rounds is None and not (isinstance(phrase, str) and phrase.strip()):
        raise Failure("stop", "Set rounds or a stop phrase.")
    if rounds is not None and (not isinstance(rounds, int) or isinstance(rounds, bool) or rounds < 1):
        raise Failure("rounds", "rounds is a positive whole number.")
    if phrase is not None and (not isinstance(phrase, str) or not phrase.strip(TRIM) or "\n" in phrase):
        raise Failure("phrase", "The stop phrase is blank.")
    with state_lock():
        if shutdown_requested():
            raise Failure("stopped", "The loop worker has stopped. Start the plugin again.")
        if read_loop(pane) is not None and data.get("replace") is not True:
            raise Failure("exists", "That pane already has a loop.")
        try:
            snap = snapshot()
        except (OSError, ValueError, subprocess.SubprocessError):
            raise Failure("pane", "The pane list could not be read.")
        p = snap.get(pane)
        if p is None:
            raise Failure("pane", "There is no such pane.")
        if not all(occupant(p)):
            raise Failure("identity", "The pane needs a terminal and session id.")
        try:
            names, pane_ids = private_lists()
        except private_panes.Unreadable:
            raise Failure("private", "The private pane list could not be read.")
        if private_panes.is_private(names, pane_ids, p.get("agent"), p.get("tab"), p.get("label"), pane):
            raise Failure("private", "That pane is private.")
        try:
            text = screen(pane)
        except (OSError, ValueError, subprocess.SubprocessError):
            raise Failure("screen", "The pane could not be read.")
        if box_state(text) is None:
            raise Failure("agent", f"This program cannot read {p.get('agent') or 'that agent'}'s input box.")
        now = time.time()
        loop = dict(id=secrets.token_hex(8), pane=pane, agent=p.get("agent") or "",
                    occupant=occupant(p), prompt=prompt, interval=interval,
                    rounds=MAX_PHRASE_ROUNDS if rounds is None else rounds,
                    phrase=phrase if isinstance(phrase, str) else None,
                    rounds_done=0, next_round=now, started=now,
                    last={"reason": "started", "at": now})
        write_loop(loop)
        return {"loop": public(loop)}


def stop(data):
    pane = data.get("pane")
    if not isinstance(pane, str) or not PANE.fullmatch(pane):
        raise Failure("pane", "A valid pane id is required.")
    with state_lock():
        current = read_loop(pane)
        if "id" in data and (current is None or current.get("id") != data["id"]):
            raise Failure("changed", "That loop has ended or changed. Refresh the list.")
        remove_loop(pane)
    return {"stopped": pane}


def list_command():
    return {"loops": [public(loop) for loop in read_loops()]}


def info():
    return {"version": VERSION, "plugin_id": PLUGIN_ID, "running": locked(),
            "loops": len(read_loops()), "state": str(STATE), "token": bool(stored_verifier())}


def once():
    fd = take_lock()
    if fd is None:
        return {"rounds": 0, "skipped": 0, "stopped": 0, "busy": True}
    try:
        return due_rounds(time.time())
    finally:
        os.close(fd)


def shutdown_requested():
    return read_json(STATE / "shutdown.json", {}) != {}


def run():
    with state_lock():
        fd = take_lock()
        if fd is None:
            return info()
        try:
            write_json(STATE / "shutdown.json", {})
        except BaseException:
            os.close(fd)
            raise
    try:
        while not shutdown_requested():
            private_directory(LOOPS)
            due_rounds(time.time())
            for _ in range(TICK):
                time.sleep(1)
                if shutdown_requested():
                    break
        return {"running": False}
    finally:
        os.close(fd)


def shutdown():
    """Serialize with delivery, discard pending loops and wait for the runner to release its lock."""
    with state_lock():
        write_json(STATE / "shutdown.json", {"stopped": True})
        for path in LOOPS.glob("*.json"):
            if PANE.fullmatch(path.stem):
                remove_loop(path.stem)
    for _ in range(50):
        fd = take_lock()
        if fd is not None:
            os.close(fd)
            return {"running": False}
        time.sleep(0.1)
    raise Failure("busy", "The loop worker has not stopped yet.")


def private_directory(path):
    try:
        path.mkdir(parents=True, mode=0o700, exist_ok=True)
        fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            if os.fstat(fd).st_uid != os.getuid():
                raise Failure("state", "The loop state folder is not a folder of this user.")
            os.fchmod(fd, 0o700)
        finally:
            os.close(fd)
    except OSError:
        raise Failure("state", "The loop state folder could not be read.")


def execute(command, data):
    private_directory(STATE)
    private_directory(LOOPS)
    if command == "shutdown":
        return shutdown()
    if command == "start":
        return start(data)
    if command == "stop":
        return stop(data)
    if command == "list":
        return list_command()
    if command == "info":
        return info()
    if command == "once":
        return once()
    if command == "run":
        return run()
    raise Failure("bad_request", "Unknown loop command.")


def main():
    os.umask(0o077)
    try:
        command, = sys.argv[1:]
        if command not in COMMANDS:
            raise Failure("bad_request", "Unknown loop command.")
        raw = b"" if command in NO_STDIN else sys.stdin.buffer.read(MAX_REQUEST + 1)
        if len(raw) > MAX_REQUEST:
            raise Failure("bad_request", "The request is too large.")
        data = json.loads(raw or b"{}")
        if not isinstance(data, dict):
            raise Failure("bad_request", "A JSON request object is required.")
        result = execute(command, data)
        print(json.dumps({"ok": True, **result}))
        return 0
    except Failure as exc:
        print(json.dumps(exc.response))
        return 2
    except (ValueError, TypeError, OSError, RecursionError, subprocess.SubprocessError):
        print(json.dumps({"ok": False, "error": {"code": "failed",
                                                 "message": "The loop plugin could not complete that request."}}))
        return 2


if __name__ == "__main__":
    sys.exit(main())
