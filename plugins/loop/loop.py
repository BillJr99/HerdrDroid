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

sys.dont_write_bytecode = True
# Maintenance runs the bundled script on stdin, independent of any files in the installed folder.
if sys.argv[1:] != ["shutdown"]:
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    import private_panes

VERSION = "1.1.0"
PLUGIN_ID = "herdrdroid.loop"
HOME = Path(pwd.getpwuid(os.getuid()).pw_dir)
STATE = Path(os.environ.get("HERDR_PLUGIN_STATE_DIR") or (HOME / ".local/state/herdr/plugins" / PLUGIN_ID))
LOOPS = STATE / "loops"
CONFIG = HOME / ".config/herdr/agent-startup.json"
BINS = [HOME / ".local/bin", HOME / "bin"]
SYSTEM = [Path(d) for d in ("/usr/local/bin", "/opt/homebrew/bin", "/usr/bin", "/bin")]
PANE = re.compile(r"[A-Za-z0-9][A-Za-z0-9:._-]{0,95}")
BOX = re.compile(r"^\s*[❯›>]\s*(.*)$")
#: A board card id, the same shape the Board plugin accepts.
CARD_ID = re.compile(r"[a-z0-9][a-z0-9.-]{0,79}")
#: What may stand around the phrase on its line: a bullet, quotes, bold marks, a full stop.
TRIM = " \t●⏺•*_`\"'.!"
MIN_INTERVAL = 5
MAX_PHRASE_ROUNDS = 50
TICK = 60
MAX_REQUEST = 64_000
COMMANDS = ("start", "stop", "stop-all", "list", "info", "once", "run", "ensure", "worker", "shutdown")
NO_STDIN = ("list", "info", "once", "run", "ensure", "worker", "shutdown")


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
    text = call("pane", "read", pid, "--source", "visible", "--format", "ansi")
    if text.startswith("{"):
        try:
            text = json.loads(text)["result"]["text"]
        except (KeyError, ValueError, TypeError):
            pass
    return text.rstrip("\r\n")


SGR = re.compile(r"\x1b\[[0-9;]*m")
RULE = re.compile(r"[─━]{3,}")
DIALOG = re.compile(r"Enter to (select|confirm|approve|submit)|Esc to (cancel|deny|reject)|↑/↓ to navigate", re.I)
# Herdr.kt 3129
MUSE_HINTS = {
    "Type @ to search and insert workspace file paths",
    "Start a message with ! to run a shell command yourself",
    "Paste an image with Ctrl+V \u2014 file paths and URLs work too",
    "Press Alt+V to dictate instead of typing",
    "Tab queues or steers while a run is active",
    "Press ? on an empty composer to see keyboard shortcuts",
    "Press Ctrl+O to expand collapsed tool output",
    "/side asks a quick question without touching this thread",
    "/fork branches the conversation from the latest point",
    "/goal pins a session objective with a progress bar",
    "/resume reopens a past session (--last for the latest)",
    "Ask to 'use a workflow' to fan out parallel agents on big tasks",
    "Say 'use a workflow' to fan out agents on big tasks",
    "Ask to monitor a running build or log and get pinged on changes",
    "/agent opens the subagent command center",
    "/tasks shows workflows, subagents and terminals in one place",
    "/loop 10m <prompt> schedules a recurring prompt",
    "Ctrl+B sends the selected task to the background queue",
    "/skills browses ready-made skills for repeatable procedures",
    "/plugins marketplace installs new commands and skills",
    "/effort adjusts reasoning depth vs speed",
    "/usage shows this session's token usage",
    "/export saves the conversation to a text file",
}
CODEX_HINTS = {"Ask Codex to do anything", "Ask a follow-up question"}


def hint(raw, value, known, style):
    """Plain reads require an exact hint. Styled reads must also show its placeholder colour."""
    return value in known and ("\x1b" not in raw or
                               re.search(re.escape(style) + r"(?:\x1b\[48;[0-9;]+m)*" + re.escape(value), raw))


def ruled(rows, raw, agent):
    # Herdr.kt 3360, StuckDraft.kt 23 and AgentComposers.kt 124.
    marks = {"claude": "❯", "agy": ">", "muse": "❯", "vibe": ">", "copilot": "❯"}
    if agent == "copilot" and len(rows) >= 4 and "open sidebar" in rows[-1]:
        # AgentComposers.kt 108. Older Copilot uses a block border.
        if re.fullmatch("╻▄+", rows[-4]) and rows[-3].startswith("┃") and re.fullmatch("╹▀+", rows[-2]):
            return len(rows) - 4, "draft" if rows[-3][1:].strip() else "empty"
    bottom = next((i for i in reversed(range(len(rows))) if RULE.fullmatch(rows[i].strip())), -1)
    if bottom < 2:
        return None
    footer = " ".join(rows[bottom + 1:])
    if any(BOX.match(line) for line in rows[bottom + 1:]):
        return None
    if agent == "copilot" and "open sidebar" not in footer:
        return None
    if agent == "vibe" and not re.search(r"usage|ctx|← sessions", footer):
        return None
    border = r"[─━]{3,}"
    if agent in ("claude", "vibe"):
        border += r"(?: [^─━]{1,120} [─━]{1,4})?"
    top = next((i for i in range(bottom - 1, -1, -1) if re.fullmatch(border, rows[i].strip())), -1)
    if top < 0 or top + 1 >= bottom:
        return None
    line = rows[top + 1].strip()
    if not line.startswith(marks[agent]):
        return None
    value = line[1:].strip()
    if any(row.strip() for row in rows[top + 2:bottom]):
        return top, "draft"
    if agent == "claude" and hint(raw[top + 1], value, {'Try "refactor <filepath>"'}, "\x1b[2m"):
        value = ""
    if agent == "muse" and hint(raw[top + 1], value, MUSE_HINTS, "\x1b[38;2;103;108;116m"):
        value = ""
    return top, "draft" if value else "empty"


def codex_box(rows, raw):
    # Herdr.kt 3215 and 6013. Newer Codex uses blank shaded rows instead of rules.
    i = len(rows) - 4
    if i < 1 or not rows[i].startswith("› ") or "? for shortcuts" not in rows[-1]:
        return None
    if not (RULE.fullmatch(rows[i - 1]) and RULE.fullmatch(rows[i + 1]) or
            not rows[i - 1].strip() and not rows[i + 1].strip()):
        return None
    value = rows[i][1:].strip()
    empty = not value or hint(raw[i], value, CODEX_HINTS, "\x1b[2m")
    return i - 1, "empty" if empty else "draft"


def pi_box(rows, raw):
    # AgentComposers.kt 68. Spaces before the inverse cursor are a draft.
    bottom = next((i for i in reversed(range(len(rows))) if RULE.fullmatch(rows[i])), -1)
    if bottom < 2 or not 1 <= len(rows) - bottom - 1 <= 4:
        return None
    top = bottom - 2
    if not RULE.fullmatch(rows[top]) or abs(len(rows[top]) - len(rows[bottom])) > 2:
        return None
    if any(BOX.match(line) for line in rows[bottom + 1:]):
        return None
    empty = not rows[top + 1].strip() and re.match(r"^(?:\x1b\[0?m)*\x1b\[7m ", raw[top + 1])
    return top, "empty" if empty else "draft"


def omp_box(rows, raw):
    # AgentComposers.kt 160. The status band and the last editor row belong together.
    if len(rows) < 2 or not rows[-1].startswith("╰─") or not rows[-2].lstrip().startswith("π > "):
        return None
    if "⬢" not in rows[-2] and "▶─" not in rows[-2]:
        return None
    value = rows[-1][2:]
    tip = re.fullmatch(r"\s{2,}⇧⇥ to change thinking effort", value)
    empty = not value.strip() or tip and ("\x1b" not in raw[-1] or "\x1b[3m" in raw[-1])
    return len(rows) - 2, "empty" if empty else "draft"


def opencode_box(rows, raw):
    # Herdr.kt 5026 and 5168. Read only the editor columns, excluding the right sidebar.
    footer = len(rows) - 1
    if footer >= 0 and re.fullmatch(r"\d+\.\d+\.\d+", rows[footer].strip()):
        footer -= 1
        while footer >= 0 and not rows[footer]:
            footer -= 1
    if footer < 5 or "ctrl+p commands" not in rows[footer]:
        return None
    edge = re.match(r"^(\s*)╹▀+", rows[footer - 1])
    if not edge:
        return None
    top = footer - 5
    bar = len(edge[1])
    box = rows[top:footer - 1]
    if any(not row.startswith(edge[1] + "┃") for row in box) or not re.match(r"┃\s+(Build|Plan)\s+· ", box[3][bar:]):
        return None
    if top and rows[top - 1].startswith(edge[1] + "┃"):
        return None
    values = [row[bar + 1:edge.end()].strip() for row in box[:3]]
    hints = {'Ask anything… "Fix broken tests"', 'Ask anything… "Fix a TODO in the codebase"'}
    if hint(raw[top + 1], values[1], hints, "\x1b[38;2;128;128;128m"):
        values[1] = ""
    return top, "draft" if any(values) else "empty"


def kiro_box(rows, raw):
    # Herdr.kt 3173. The status line and return glyph frame the Kiro placeholder.
    if len(rows) < 4 or not RULE.fullmatch(rows[-4]) or " · " not in rows[-3] or rows[-2]:
        return None
    if not rows[-1].startswith("› "):
        return None
    empty = rows[-1] == "›  ask a question or describe a task ↵" and (
        "\x1b" not in raw[-1] or "\x1b[7m " in raw[-1])
    return len(rows) - 4, "empty" if empty else "draft"


def composer(text, agent):
    """Return plain rows, first box row and state only for a recognized, unobstructed editor."""
    raw = text.splitlines()
    rows = [SGR.sub("", row).rstrip() for row in raw]
    while rows and not rows[-1]:
        rows.pop()
        raw.pop()
    if not rows:
        return None
    if agent in ("claude", "agy", "muse", "vibe", "copilot"):
        found = ruled(rows, raw, agent)
    else:
        readers = {"codex": codex_box, "pi": pi_box, "omp": omp_box, "opencode": opencode_box, "kiro": kiro_box}
        reader = readers.get(agent)
        if not reader:
            return None
        found = reader(rows, raw)
    if found is None or any(DIALOG.search(line) for line in rows[found[0]:]):
        return None
    # Queued items can span many lines above the box, including a hidden picker.
    if any(row.strip() == "• Queued follow-up inputs" for row in rows):
        return None
    return rows, *found


def box_state(text, agent):
    box = composer(text, agent)
    return box[2] if box else None


def phrase_said(phrase, text, agent):
    box = composer(text, agent)
    if not box:
        return False
    rows, top, _ = box
    for line in reversed(rows[:top]):
        if BOX.match(line) or line.startswith("╰─") or agent == "opencode" and line.lstrip().startswith("┃"):
            break
        if line.strip(TRIM) == phrase.strip(TRIM):
            return True
    return False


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


def board_script():
    """The Board plugin beside this one, or None when it is not installed here."""
    path = Path(__file__).resolve().parent.parent / "board" / "board.py"
    return path if path.is_file() else None


def board_cards():
    """Every board card, or None when the Board plugin cannot be read. A read never raises."""
    script = board_script()
    if script is None:
        return None
    env = environment()
    env.pop("HERDR_PLUGIN_STATE_DIR", None)
    env.pop("HERDR_PLUGIN_CONFIG_DIR", None)
    try:
        result = subprocess.run([sys.executable, "-I", "-B", str(script), "list"],
                                input=json.dumps({"limit": 250}).encode(), stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL, timeout=20, env=env, check=True).stdout.decode()
        data = json.loads(result)
        if data.get("ok") is True and isinstance(data.get("cards"), list):
            return [card for card in data["cards"] if isinstance(card, dict)]
    except (OSError, ValueError, subprocess.SubprocessError):
        pass
    return None


def actionable(card, owner, by_id):
    """Why [card] cannot be resumed for [owner], or None when it can. A read never raises."""
    if card.get("status") != "doing" or str(card.get("owner") or "").strip().casefold() != owner:
        return True
    step = str(card.get("next") or "").strip()
    if not step or step.casefold() == "none" or card.get("waiting_on"):
        return True
    return any(str(dep) not in by_id or by_id[str(dep)].get("status") != "done"
               for dep in card.get("depends_on") or [])


def continue_prompt(card):
    """The resume line for [card], with its goal and next step as context."""
    ident = str(card.get("id") or "")
    title = str(card.get("title") or "").strip() or ident
    text = f"Continue card {ident} ({title})."
    goal = str(card.get("goal") or "").strip()
    if goal:
        text += f"\nGoal: {goal}"
    step = str(card.get("next") or "").strip()
    if step and step.casefold() != "none":
        text += f"\nNext step: {step}"
    return text


def goal_prompt(cards, owner, goal):
    """The card a goal loop resumes, as a prompt. None when there is none.

    With goal "board" the oldest actionable doing card for [owner] is chosen. With a card id,
    only that card is considered. A card is actionable when it is doing, owned by this pane, has
    a next step and no unresolved dependency. A card that is waiting, blocked or done is left
    for a person or another card.
    """
    wanted = str(owner or "").strip().casefold()
    if not wanted or not cards:
        return None
    by_id = {str(card.get("id") or ""): card for card in cards}
    if goal != "board":
        card = by_id.get(goal)
        return None if card is None or actionable(card, wanted, by_id) else continue_prompt(card)
    actionable_cards = [card for card in cards
                        if not actionable(card, wanted, by_id)]
    if not actionable_cards:
        return None
    actionable_cards.sort(key=lambda card: (str(card.get("updated") or ""), str(card.get("id") or "")))
    return continue_prompt(actionable_cards[0])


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
    """True when another process holds the one runner lock. It creates nothing: asking leaves no file."""
    try:
        fd = os.open(STATE / "lock", os.O_RDONLY | os.O_NOFOLLOW)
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
    state = box_state(text, p.get("agent"))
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
        if loop.get("phrase") and phrase_said(loop["phrase"], text or "", p["agent"]):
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
        if loop.get("phrase") and phrase_said(loop["phrase"], text or "", p["agent"]):
            remove_loop(pane)
            return "phrase"
        # A goal loop reads the board only once the pane is ready, so a busy pane never pays for it.
        if loop.get("goal"):
            cards = board_cards()
            if cards is None:
                return remember(loop, "board unreadable", now)
            prompt = goal_prompt(cards, loop.get("owner"), loop.get("goal"))
            if prompt is None:
                return remember(loop, "no card", now)
            try:
                check_prompt(prompt)
            except Failure:
                return remember(loop, "bad prompt", now)
            # The board read takes time; look once more so a late draft or question is never typed over.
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
            if loop.get("phrase") and phrase_said(loop["phrase"], text or "", p["agent"]):
                remove_loop(pane)
                return "phrase"
        else:
            check_prompt(loop["prompt"])
            prompt = loop["prompt"]
        # Count the round before typing: an unclear send is still one round, never typed twice.
        loop["rounds_done"] = loop.get("rounds_done", 0) + 1
        loop["next_round"] = now + loop["interval"] * 60
        loop["last"] = {"reason": "not confirmed", "at": now}
        write_loop(loop)
        sent = False
        try:
            call("agent", "prompt", pane, "--", prompt)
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
    goal = data.get("goal")
    owner = data.get("owner")
    if owner is not None and (not isinstance(owner, str) or len(owner.strip()) > 200):
        raise Failure("owner", "The owner is a pane label.")
    if goal is not None:
        if not isinstance(goal, str) or (goal != "board" and not CARD_ID.fullmatch(goal)):
            raise Failure("goal", "The goal is the board or one card id.")
        prompt = None
    else:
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
        existing = read_loop(pane)
        if data.get("replace") is True or "id" in data:
            if not existing or not data.get("id") or data["id"] != existing.get("id") or data.get("replace") is not True:
                raise Failure("changed", "The loop changed. Check the list before replacing it.")
        elif existing is not None:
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
        if data.get("occupant") != occupant(p):
            raise Failure("changed", "The session changed. Choose the pane again.")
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
        if box_state(text, p.get("agent")) is None:
            raise Failure("agent", f"This program cannot read {p.get('agent') or 'that agent'}'s input box.")
        now = time.time()
        loop = dict(id=secrets.token_hex(8), pane=pane, agent=p.get("agent") or "",
                    occupant=occupant(p), prompt=prompt, goal=goal if isinstance(goal, str) else None,
                    owner=(owner.strip() if isinstance(owner, str) else "") or p.get("label") or "",
                    interval=interval,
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
        if not data.get("id") or current is None or current.get("id") != data["id"]:
            raise Failure("changed", "That loop has ended or changed. Refresh the list.")
        remove_loop(pane)
    return {"stopped": pane}


def stop_all(data):
    """A changed list cancels the whole operation. The worker stays available."""
    with state_lock():
        ids = {row["pane"]: row.get("id") for row in read_loops()}
        if not all(ids.values()) or ids != data.get("ids"):
            raise Failure("changed", "The list changed. Check the loops before stopping them.")
        for pane in ids:
            remove_loop(pane)
    return {"stopped": len(ids)}


def list_command():
    # A failed inventory or privacy read must not prevent stopping existing loops.
    result = {"version": VERSION, "running": locked(), "loops": [public(row) for row in read_loops()]}
    try:
        panes = snapshot()
        names, ids = private_lists()
        result["targets"] = {
            pid: occupant(p) for pid, p in panes.items()
            if p["agent"] in ("claude", "agy", "muse", "vibe", "copilot", "codex", "pi", "omp", "opencode", "kiro")
            and all(occupant(p)) and not private_panes.is_private(names, ids, p["agent"], p["tab"], p["label"], pid)
        }
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError, private_panes.Unreadable):
        pass
    return result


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


def enabled_here():
    """Only the enabled installation selected by this herdr may launch a worker."""
    try:
        listing = json.loads(call("plugin", "list", "--json", timeout=4))
        rows = [p for p in listing["result"]["plugins"] if p.get("plugin_id") == PLUGIN_ID]
        return (len(rows) == 1 and rows[0].get("enabled") is True and rows[0].get("version") == VERSION
                and rows[0].get("plugin_root") == str(Path(__file__).resolve().parent))
    except (AttributeError, TypeError, KeyError, ValueError, OSError, subprocess.SubprocessError, Failure):
        return False


def ensure():
    if locked():
        return {"running": True}
    if not enabled_here():
        return {"running": False}
    child = subprocess.Popen([sys.executable, "-I", "-B", str(Path(__file__).resolve()), "worker"],
                             stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                             start_new_session=True, cwd=HOME)
    for _ in range(100):
        if locked():
            return {"running": True}
        if child.poll() is not None:
            break
        time.sleep(0.05)
    return {"running": locked()}


def run(managed=False):
    with state_lock():
        if managed and not enabled_here():
            return {"running": False}
        fd = take_lock()
        if fd is None:
            return info()
        try:
            write_json(STATE / "shutdown.json", {})
        except BaseException:
            os.close(fd)
            raise
    try:
        while not shutdown_requested() and (not managed or enabled_here()):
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
    for _ in range(50):
        fd = take_lock()
        if fd is not None:
            try:
                with state_lock():
                    for path in LOOPS.glob("*.json"):
                        if PANE.fullmatch(path.stem):
                            remove_loop(path.stem)
                return {"running": False}
            finally:
                os.close(fd)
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
    if command == "stop-all":
        return stop_all(data)
    if command == "stop":
        return stop(data)
    if command == "list":
        return list_command()
    if command == "info":
        return info()
    if command == "once":
        return once()
    if command == "ensure":
        return ensure()
    if command == "worker":
        return run(managed=True)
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
