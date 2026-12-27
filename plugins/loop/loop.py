#!/usr/bin/env python3
"""Long loops on one idle pane. The program types a prompt, never an answer.

One loop is one file in the plugin's state folder. A round types only when the pane is idle, its box is
empty, no question is open and the occupant is the same agent as at the start. A round never types into a
question or an approval. The prompt text is never written to a log or printed by a command.
"""
import fcntl
import hmac
import json
import os
from pathlib import Path
import pwd
import re
import stat
import subprocess
import sys
import tempfile
import time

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
LABEL = re.compile(r"[A-Za-z0-9._-]{1,64}")
BOX = re.compile(r"^\s*[❯›>]\s*(.*)$")
MIN_INTERVAL = 5
TICK = 60
MAX_REQUEST = 64_000
COMMANDS = ("start", "stop", "list", "info", "once", "run")
NO_STDOUT = ("list", "info", "once", "run")


class Failure(Exception):
    def __init__(self, code, message):
        self.response = {"ok": False, "error": {"code": code, "message": message}}


def labels(value):
    return isinstance(value, list) and all(isinstance(s, str) and LABEL.fullmatch(s) for s in value)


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
    """The pane list, by pane id, with the tab and label filled in."""
    data = json.loads(call("api", "snapshot"))
    result = data.get("result", data)
    snap = result.get("snapshot", result)
    tabs = {t["tab_id"]: t["label"] for t in snap["tabs"]}
    panes = {p["pane_id"]: p for p in snap.get("panes", [])}
    found = {}
    for a in snap["agents"]:
        pid = a["pane_id"]
        tab = tabs.get(a["tab_id"])
        label = panes.get(pid, {}).get("label") or tab
        if not PANE.fullmatch(pid) or not labels([a.get("agent"), tab, label]):
            continue
        found[pid] = dict(a, tab=tab, label=label)
    return found


def screen(pid):
    text = call("pane", "read", pid, "--source", "visible", "--format", "text")
    if text.startswith("{"):
        try:
            text = json.loads(text)["result"]["text"]
        except (KeyError, ValueError, TypeError):
            pass
    return text.strip()


def last_line(text):
    """The last line of the pane's own output: not the input box and not a rule."""
    for line in reversed(text.splitlines()):
        s = line.strip()
        if not s or BOX.match(line) or set(s) <= set("─━═╹▀-"):
            continue
        return s
    return ""


def box_empty(text):
    """The last input box on the screen holds no draft. No box at all is not ready."""
    found = None
    for line in text.splitlines():
        m = BOX.match(line)
        if m:
            found = m
    return found is not None and not found.group(1).strip()


def loop_path(pane):
    return LOOPS / (pane + ".json")


def write_loop(loop):
    write_json(loop_path(loop["pane"]), loop)


def read_loops():
    if not LOOPS.is_dir():
        return []
    out = []
    for path in sorted(LOOPS.glob("*.json")):
        loop = read_json(path)
        if isinstance(loop, dict) and isinstance(loop.get("pane"), str) and PANE.fullmatch(loop["pane"]):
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


def stored_token():
    try:
        return (STATE / "token").read_text(encoding="utf-8").strip()
    except OSError:
        return ""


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
    """True when another process holds the one lock."""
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


def private_lists():
    """(names, pane_ids) from the pane setup file. Unreadable is fatal for a round: nothing is typed."""
    return private_panes.read_private(CONFIG)


def do_round(loop, now):
    """One round of one loop. Returns what happened; the prompt is never in the answer."""
    pane = loop["pane"]
    if loop.get("rounds") and loop.get("rounds_done", 0) >= loop["rounds"]:
        remove_loop(pane)
        return "rounds"
    try:
        snap = snapshot()
    except (OSError, ValueError, subprocess.SubprocessError):
        return "unreadable list"
    p = snap.get(pane)
    if p is None:
        remove_loop(pane)
        return "pane closed"
    if p.get("agent") != loop.get("agent"):
        return "agent changed"
    try:
        names, pane_ids = private_lists()
    except private_panes.Unreadable:
        return "private unreadable"
    if private_panes.is_private(names, pane_ids, p.get("agent"), p.get("tab"), p.get("label"), pane):
        return "private"
    status = p.get("agent_status")
    if status == "blocked":
        return "question"
    if status not in ("idle", "done"):
        return "busy"
    try:
        text = screen(pane)
    except (OSError, ValueError, subprocess.SubprocessError):
        return "unreadable screen"
    if not box_empty(text):
        return "draft"
    if loop.get("phrase") and loop["phrase"] in last_line(text):
        remove_loop(pane)
        return "phrase"
    # The agent can change between the check and the typing. Look again right before the prompt.
    try:
        fresh = snapshot()
    except (OSError, ValueError, subprocess.SubprocessError):
        return "unreadable list"
    again = fresh.get(pane)
    if again is None or again.get("agent") != loop.get("agent"):
        return "agent changed"
    try:
        call("agent", "prompt", pane, loop["prompt"])
    except (OSError, ValueError, subprocess.SubprocessError):
        return "not typed"
    loop["rounds_done"] = loop.get("rounds_done", 0) + 1
    if loop.get("rounds") and loop["rounds_done"] >= loop["rounds"]:
        remove_loop(pane)
        return "rounds"
    loop["next_round"] = now + loop["interval"] * 60
    write_loop(loop)
    return "typed"


def due_rounds(now):
    """At most one round per loop, under the one lock. The caller holds the lock."""
    rounds = skipped = stopped = 0
    for loop in read_loops():
        if now < loop.get("next_round", 0):
            continue
        outcome = do_round(loop, now)
        if outcome == "typed":
            rounds += 1
        elif outcome in ("rounds", "phrase", "pane closed"):
            stopped += 1
        else:
            skipped += 1
    return {"rounds": rounds, "skipped": skipped, "stopped": stopped}


def start(data):
    token = data.get("token")
    if not isinstance(token, str) or not token or not hmac.compare_digest(token, stored_token()):
        raise Failure("token", "A start token is required.")
    pane = data.get("pane")
    if not isinstance(pane, str) or not PANE.fullmatch(pane):
        raise Failure("pane", "A valid pane id is required.")
    prompt = data.get("prompt")
    if not isinstance(prompt, str) or not prompt.strip():
        raise Failure("prompt", "A prompt is required.")
    if prompt.startswith("/"):
        raise Failure("prompt", "A slash command is not a loop prompt.")
    interval = data.get("interval", MIN_INTERVAL)
    if not isinstance(interval, int) or isinstance(interval, bool) or interval < MIN_INTERVAL:
        raise Failure("interval", f"The interval is at least {MIN_INTERVAL} minutes.")
    rounds = data.get("rounds")
    phrase = data.get("phrase")
    if rounds is None and not (isinstance(phrase, str) and phrase.strip()):
        raise Failure("stop", "Set rounds or a stop phrase.")
    if rounds is not None and (not isinstance(rounds, int) or isinstance(rounds, bool) or rounds < 1):
        raise Failure("rounds", "rounds is a positive whole number.")
    if phrase is not None and (not isinstance(phrase, str) or not phrase.strip()):
        raise Failure("phrase", "The stop phrase is blank.")
    try:
        snap = snapshot()
    except (OSError, ValueError, subprocess.SubprocessError):
        raise Failure("pane", "The pane list could not be read.")
    p = snap.get(pane)
    if p is None:
        raise Failure("pane", "There is no such pane.")
    try:
        names, pane_ids = private_lists()
    except private_panes.Unreadable:
        raise Failure("private", "The private pane list could not be read.")
    if private_panes.is_private(names, pane_ids, p.get("agent"), p.get("tab"), p.get("label"), pane):
        raise Failure("private", "That pane is private.")
    loop = dict(pane=pane, agent=p.get("agent") or "", prompt=prompt, interval=interval,
                rounds=rounds, phrase=phrase if isinstance(phrase, str) else None,
                rounds_done=0, next_round=time.time(), started=time.time())
    write_loop(loop)
    return {"loop": public(loop)}


def stop(data):
    pane = data.get("pane")
    if not isinstance(pane, str) or not PANE.fullmatch(pane):
        raise Failure("pane", "A valid pane id is required.")
    remove_loop(pane)
    return {"stopped": pane}


def list_command():
    return {"loops": [public(loop) for loop in read_loops()]}


def info():
    return {"version": VERSION, "plugin_id": PLUGIN_ID, "running": locked(),
            "loops": len(read_loops()), "state": str(STATE), "token": bool(stored_token())}


def once():
    fd = take_lock()
    if fd is None:
        return {"rounds": 0, "skipped": 0, "stopped": 0, "busy": True}
    try:
        return due_rounds(time.time())
    finally:
        os.close(fd)


def run():
    fd = take_lock()
    if fd is None:
        return info()
    try:
        while True:
            due_rounds(time.time())
            time.sleep(TICK)
    finally:
        os.close(fd)


def execute(command, data):
    STATE.mkdir(parents=True, mode=0o700, exist_ok=True)
    try:
        st = STATE.lstat()
        if not stat.S_ISDIR(st.st_mode) or st.st_uid != os.getuid():
            raise Failure("state", "The loop state folder is not a folder of this user.")
        STATE.chmod(0o700)
    except OSError:
        raise Failure("state", "The loop state folder could not be read.")
    LOOPS.mkdir(parents=True, mode=0o700, exist_ok=True)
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
        raw = b"" if command in NO_STDOUT else sys.stdin.buffer.read(MAX_REQUEST + 1)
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
