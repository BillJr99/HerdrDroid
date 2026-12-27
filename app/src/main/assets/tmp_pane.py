#!/usr/bin/env python3
"""HerdrDroid temporary panes: probe, open, close, status.

The app sends this file on stdin (`HERDR_BIN_PATH=... python3 -I -B - OP ARGS`). Every op prints one JSON line.
Success exits 0. Failure prints {"ok":false,"phase":...,"why":...} and exits non-zero:
2 bad arguments, 3 no launcher on this server, 4 lock busy, 5 refused or failed.

Registry: ~/agents/tasks/tmp-panes.tsv, tab separated, header `label tab owner card close_when` (five columns).
Rows other writers appended by hand (any column count) are kept byte for byte. A flock on
~/agents/tasks/tmp-panes.tsv.lock covers number choice, tab create and the row append. Every writer in this
script (append_row, remove_row) runs under that flock and re-reads the file after taking it, so script writers
cannot lose each other's rows.

Lock limit: the flock cannot cover a hand edit that does not take it. If someone appends to or edits
tmp-panes.tsv by hand (an editor, a shell >>) after this script has read it and before remove_row atomically
replaces it, that hand change can be discarded by the replacement. Operating rule: do not hand-append or
hand-edit tmp-panes.tsv while tmp_pane.py commands are running; leave row changes to the tool while panes are
in use.

Never-open agents: copilot and hermes are never opened. The pane setup file (~/.config/herdr/agent-startup.json)
may add more names in an optional "never_open" list of strings, for panes this server keeps private.
"""
import base64
import fcntl
import json
import os
import re
import shlex
import subprocess
import sys
import tempfile
import time
from pathlib import Path

HOME = Path.home()
TSV = HOME / "agents/tasks/tmp-panes.tsv"
LOCK = HOME / "agents/tasks/tmp-panes.tsv.lock"
CONFIG = HOME / ".config/herdr/agent-startup.json"
LAUNCHER = HOME / ".config/herdr/agent-startup.py"
HEADER = "label\ttab\towner\tcard\tclose_when\n"
CLOSE_WHEN = "HerdrDroid: close when its reply is done"
LABEL_RE = re.compile(r"^[a-z][a-z0-9-]*-tmp[0-9]+$")
MODEL_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,99}$")
OWNER_RE = re.compile(r"[A-Za-z0-9._-]{1,40}")  # always used with fullmatch, so a trailing LF is refused
CARD_RE = re.compile(r"[A-Za-z0-9._#:/-]{1,120}")  # always used with fullmatch, so a trailing LF is refused
WORKSPACE_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,40}$")
NEVER_OPEN = {"copilot", "hermes"}
EXTRA_BASE = {"hermes-telegram"}
MAX_LIVE = 6
LOCK_WAIT = 30  # seconds; the lock is held for a few herdr calls, normally well under a second
SHELLS = {"bash", "zsh", "sh", "dash", "fish"}
SHOW_TIMEOUT = 20  # replaced by parse_show_timeout() inside main(), so a bad value is a JSON error, not a traceback
READY_SECONDS = {"kiro": 90, "muse": 150}
HERDR = os.environ.get("HERDR_BIN_PATH") or "herdr"


class Fail(Exception):
    def __init__(self, phase, why, code=5, **extra):
        super().__init__(why)
        self.phase, self.why, self.code, self.extra = phase, why, code, extra


def parse_show_timeout():
    raw = os.environ.get("TMP_PANE_SHOW_TIMEOUT", "20")
    try:
        value = int(raw)
    except ValueError:
        raise Fail("config", "invalid TMP_PANE_SHOW_TIMEOUT", 5)
    if value <= 0:
        raise Fail("config", "invalid TMP_PANE_SHOW_TIMEOUT", 5)
    return value


def herdr(*args, timeout=15):
    r = subprocess.run([HERDR, *args], capture_output=True, text=True, timeout=timeout)
    out = r.stdout.strip()
    if r.returncode != 0:
        raise RuntimeError((r.stderr.strip() or out or f"herdr exit {r.returncode}")[:300])
    if not out:
        return {}
    data = json.loads(out)
    if isinstance(data, dict) and data.get("error"):
        raise RuntimeError(str(data["error"])[:300])
    return data.get("result", data) if isinstance(data, dict) else data


def live_tabs():
    return herdr("tab", "list").get("tabs", [])


def load_config():
    try:
        cfg = json.loads(CONFIG.read_text())
        if not isinstance(cfg.get("agents"), dict) or not LAUNCHER.is_file():
            raise ValueError("no agents")
        return cfg
    except (OSError, ValueError):
        raise Fail("probe", "no launcher", 3)


def never_open(cfg):
    """NEVER_OPEN plus the setup file's optional "never_open" list. Fail closed: when the
    key is present but is not a list of strings, refuse (the setup file is the only guard
    for server-private agents, so a malformed value must never widen what may open).
    A missing key is deliberate: the server declares no private
    agents, so the default set applies and only the probe warning surfaces it. No
    server-specific name is hardcoded, since a missing key means the server declared none."""
    if "never_open" not in cfg:
        return set(NEVER_OPEN)
    extra = cfg["never_open"]
    if not isinstance(extra, list) or not all(isinstance(n, str) for n in extra):
        raise Fail("validate", "the pane setup file's never_open list is malformed; refusing to open any temporary pane", 2)
    return NEVER_OPEN | set(extra)


def never_open_warning(cfg):
    if "never_open" not in cfg:
        return "the pane setup file sets no never_open list; only the built-in exclusions apply. Add never_open for agents this server keeps private."
    return None


# ---- registry ----

class Lock:
    def __enter__(self):
        LOCK.parent.mkdir(parents=True, exist_ok=True)
        self.fd = os.open(LOCK, os.O_RDWR | os.O_CREAT, 0o644)
        deadline = time.monotonic() + LOCK_WAIT
        while True:
            try:
                fcntl.flock(self.fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                return self
            except OSError:
                if time.monotonic() >= deadline:
                    os.close(self.fd)
                    raise Fail("lock", "busy, try again", 4)
                time.sleep(0.1)

    def __exit__(self, *exc):
        os.close(self.fd)  # closing drops the flock


def _fields(raw):
    """Fields of one raw line (bytes), tolerating CRLF and non-UTF-8 bytes."""
    return raw.rstrip(b"\r\n").decode("utf-8", "surrogateescape").split("\t")


def _lines():
    try:
        data = TSV.read_bytes()
    except FileNotFoundError:
        return []
    parts = data.split(b"\n")
    return [p + b"\n" for p in parts[:-1]] + ([parts[-1]] if parts[-1] else [])


def read_rows():
    """[(raw line bytes, fields)] for every non-header, non-blank line. Lines split on \\n only."""
    rows = []
    for line in _lines():
        f = _fields(line)
        if f[0] in ("", "label"):
            continue
        rows.append((line, f))
    return rows


def append_row(label, tab, owner, card):
    line = "\t".join([label, tab, owner, card, CLOSE_WHEN]) + "\n"
    TSV.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(TSV, os.O_WRONLY | os.O_APPEND | os.O_CREAT, 0o644)
    try:
        if os.fstat(fd).st_size == 0:
            os.write(fd, HEADER.encode())
        else:  # a hand edit may have left no final newline
            with open(TSV, "rb") as r:
                r.seek(-1, 2)
                if r.read(1) != b"\n":
                    os.write(fd, b"\n")
        os.write(fd, line.encode())
        os.fsync(fd)
    finally:
        os.close(fd)


def remove_row(label, tab):
    """Drop the row for label+tab. Every other line stays byte for byte; the file is replaced atomically."""
    lines = _lines()
    keep = [ln for ln in lines if _fields(ln)[:2] != [label, tab]]
    if len(keep) == len(lines):
        return
    fd, tmp = tempfile.mkstemp(prefix=".tmp-panes.", dir=str(TSV.parent))
    try:
        with os.fdopen(fd, "wb") as w:
            w.write(b"".join(keep))
            w.flush()
            os.fsync(w.fileno())
        os.chmod(tmp, TSV.stat().st_mode & 0o777)
        os.replace(tmp, TSV)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def tmp_view(tabs, rows):
    live = {t["tab_id"]: t.get("label") for t in tabs}
    out = []
    for _, f in rows:
        if not LABEL_RE.match(f[0]):
            continue
        tab = f[1] if len(f) > 1 else ""
        out.append({"label": f[0], "tab": tab, "owner": f[2] if len(f) > 2 else "-",
                    "card": f[3] if len(f) > 3 else "-", "live": live.get(tab) == f[0]})
    return out


# ---- ops ----

def launcher_show(agent, model):
    cmd = ["python3", str(LAUNCHER), "show", agent, "--fresh"] + (["--model", model] if model else [])
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=SHOW_TIMEOUT)
    return r.returncode == 0, r.stdout


def default_model(cmd_line):
    words = shlex.split(cmd_line)
    for i, w in enumerate(words[:-1]):
        if w in ("--model", "-m"):
            return words[i + 1]
    return None


def privacy_lists(cfg):
    never_open(cfg)
    names = cfg.get("never_open", [])
    panes = cfg.get("private_panes", [])
    if not isinstance(panes, list) or not all(isinstance(n, str) and n.strip() for n in names + panes):
        raise Fail("privacy", "invalid private pane list", 2)
    return {"private": names, "private_panes": panes}


def op_privacy(_args):
    """Read sharing rules even on a server without a temporary pane launcher."""
    try:
        cfg = json.loads(CONFIG.read_text())
    except FileNotFoundError:
        if os.path.lexists(CONFIG):
            raise Fail("privacy", "unusable pane setup file", 2)
        cfg = {}
    except (OSError, ValueError):
        raise Fail("privacy", "unusable pane setup file", 2)
    if not isinstance(cfg, dict) or cfg.get("private", False) is not False:
        raise Fail("privacy", "private server", 2)
    return {"ok": True, "agents": [], "tmp": [], **privacy_lists(cfg)}


def op_probe(_args):
    cfg = load_config()
    tabs = live_tabs()
    agents = []
    blocked = never_open(cfg)
    for name in cfg["agents"]:
        if name in blocked:
            continue
        try:
            ok, out = launcher_show(name, None)
            if not ok:
                continue
            lines = out.strip().splitlines()
            okm, outm = launcher_show(name, "probe-model-x")
            agents.append({"name": name,
                           "model_flag": okm and "probe-model-x" in (outm.strip().splitlines() or [""])[-1],
                           "default_model": default_model(lines[-1]) if lines else None})
        except (subprocess.SubprocessError, OSError, ValueError):
            agents.append({"name": name, "model_flag": None, "default_model": None, "unknown": True})
    ws = tabs[0]["workspace_id"] if tabs else None
    out = {"ok": True, "launcher": True, "agents": agents, "workspace": ws,
           "tmp": tmp_view(tabs, read_rows()),
           # None: the whole server is private, so the app can call no agent on it public.
           **(privacy_lists(cfg) if cfg.get("private", False) is False else {"private": None})}
    warning = never_open_warning(cfg)
    if warning is not None:
        out["warning"] = warning
    return out


def op_status(args):
    tabs = live_tabs()
    tmp = tmp_view(tabs, read_rows())
    if args.get("label"):
        tmp = [t for t in tmp if t["label"] == args["label"]]
    return {"ok": True, "tmp": tmp}


def parse_args(argv, allowed):
    out = {}
    i = 0
    while i < len(argv):
        k = argv[i]
        if not k.startswith("--") or k[2:] not in allowed or i + 1 >= len(argv):
            raise Fail("args", f"bad argument {k[:30]}", 2)
        out[k[2:]] = argv[i + 1]
        i += 2
    return out


def pane_info(pane):
    for p in herdr("pane", "list").get("panes", []):
        if p.get("pane_id") == pane:
            return p
    return None


def foreground(pane):
    info = herdr("pane", "process-info", "--pane", pane)["process_info"]
    return {p.get("name") for p in info.get("foreground_processes", [])}


def _tab_gone(tab):
    try:
        return tab not in {t.get("tab_id") for t in live_tabs()}
    except Exception:
        return False


def ensure_registry_writable():
    """Preflight: the registry must take an append before any tab is created, so a registration failure
    never leaves a pane that cannot be recorded. The caller must hold the lock."""
    try:
        TSV.parent.mkdir(parents=True, exist_ok=True)
        os.close(os.open(TSV, os.O_WRONLY | os.O_APPEND | os.O_CREAT, 0o644))
    except OSError as e:
        raise Fail("preflight", f"registry is not writable: {str(e)[:160]}", 5)


def cleanup_created(label, tab, written):
    """Close the tab this call created (by its exact tab id) and drop its row. The caller must hold the lock.
    The row is kept unless the close succeeded or the tab is confirmed gone; returns a note naming the tab id
    when the cleanup failed, else None. The return value goes into the error text so a live tab left behind
    is named, with its recovery row kept when one was written and the missing row reported when none was."""
    try:
        herdr("tab", "close", tab)
    except Exception as e:
        if not _tab_gone(tab):
            if written:
                return f"cleanup failed: could not close tab {tab} ({str(e)[:120]}); recovery row kept"
            return f"cleanup failed: could not close tab {tab} ({str(e)[:120]}); no recovery row was written for it"
    if written:
        try:
            remove_row(label, tab)
        except Exception as e:
            return f"cleanup failed: tab {tab} closed but its recovery row could not be removed ({str(e)[:120]})"
    return None


def rollback(label, tab):
    """Close a tab this call created seconds ago and drop its row, keeping the row if the close fails."""
    try:
        with Lock():
            return cleanup_created(label, tab, True)
    except Fail:
        return f"cleanup failed: could not lock to close tab {tab}; recovery row kept"


def op_open(args):
    agent, model = args.get("agent", ""), args.get("model")
    owner, card = args.get("owner", "-"), args.get("card", "-")
    cfg = load_config()
    if agent not in cfg["agents"] or agent in never_open(cfg) or agent in EXTRA_BASE:
        raise Fail("validate", f"agent {agent[:30]} is not allowed", 2)
    if model is not None and not MODEL_RE.match(model):
        raise Fail("validate", "model name has characters that are not allowed", 2)
    if not CARD_RE.fullmatch(card):
        raise Fail("validate", "card has characters that are not allowed", 2)
    if not OWNER_RE.fullmatch(owner):
        raise Fail("validate", "owner has characters that are not allowed", 2)
    if args.get("workspace") and not WORKSPACE_RE.match(args["workspace"]):
        raise Fail("validate", "workspace id is not valid", 2)
    ok, _ = launcher_show(agent, model)
    if not ok:
        raise Fail("preflight", "the launcher refused this agent or model", 5)

    with Lock():
        tabs = live_tabs()
        rows = read_rows()
        if sum(1 for t in tmp_view(tabs, rows) if t["live"]) >= MAX_LIVE:
            raise Fail("validate", f"{MAX_LIVE} temporary panes are already open", 5)
        used = {t.get("label") for t in tabs} | {f[0] for _, f in rows}
        n = 1
        while f"{agent}-tmp{n}" in used:
            n += 1
        label = f"{agent}-tmp{n}"
        base = next((t for t in tabs if t.get("label") == agent), None)
        ws = args.get("workspace") or (base or (tabs[0] if tabs else {})).get("workspace_id")
        if not ws:
            raise Fail("create", "no workspace to open the tab in", 5)
        ensure_registry_writable()  # before creating anything: no pane may exist that cannot be recorded
        cwd = Path(cfg.get("workspace_root", str(HOME / "agents"))).expanduser() / agent
        tab = pane = None
        written = False
        try:
            tab, pane = create_tab(ws, cwd, label)
            append_row(label, tab, owner, card)  # before launching, so a crash leaves a record
            written = True
            if len([t for t in live_tabs() if t.get("label") == label]) > 1:
                # a creator that does not take our lock raced us
                live = {t.get("label") for t in live_tabs()}
                m = n + 1
                while f"{agent}-tmp{m}" in used | live:
                    m += 1
                new = f"{agent}-tmp{m}"
                herdr("tab", "rename", tab, new)
                remove_row(label, tab)
                written = False
                append_row(new, tab, owner, card)
                written = True
                label = new
        except Exception as e:  # nothing may leave a tab we created without a row or an agent
            note = cleanup_created(label, tab, written) if tab else None
            raise Fail("create", str(e)[:200] + (f"; {note}" if note else ""), 5)

    # lock released: the shell wait and agent start do not need it
    try:
        deadline = time.monotonic() + 10
        while not (fg := foreground(pane)) or not fg <= SHELLS:
            if time.monotonic() > deadline:
                raise RuntimeError("the new shell never became idle")
            time.sleep(0.3)
        cmd = ["python3", str(LAUNCHER), "agent", agent, "--fresh"] + (["--model", model] if model else [])
        herdr("pane", "run", pane, shlex.join(cmd))
    except Exception as e:
        note = rollback(label, tab)
        raise Fail("launch", str(e)[:200] + (f"; {note}" if note else ""), 5)

    state = wait_ready(pane, READY_SECONDS.get(agent, 60))
    res = {"ok": state != "failed", "state": state, "label": label, "tab": tab, "pane": pane}
    if state == "failed":
        res.update(phase="ready", why="the agent stopped and the shell is back; tab and row kept")
    return res


def wait_ready(pane, seconds):
    """ready: an agent is detected and not working or blocked. failed: foreground is a shell again after
    the launcher started. starting: deadline passed."""
    start = time.monotonic()
    while time.monotonic() - start < seconds:
        time.sleep(1)
        try:
            p = pane_info(pane) or {}
            if p.get("agent") and p.get("agent_status") in ("idle", "done"):
                return "ready"
            if time.monotonic() - start > 4 and not p.get("agent") and foreground(pane) <= SHELLS:
                return "failed"
        except (RuntimeError, KeyError, ValueError, subprocess.SubprocessError):
            pass
    return "starting"


def op_close(args):
    tab, label = args.get("tab", ""), args.get("label", "")
    if not LABEL_RE.match(label):
        raise Fail("refused", "not a temporary pane label", 5)
    with Lock():
        rows = [f for _, f in read_rows() if f[0] == label]
        if not any(len(f) > 1 and f[1] == tab for f in rows):
            raise Fail("refused", "not registered; leave it to its owner", 5)
        live = {t["tab_id"]: t.get("label") for t in live_tabs()}
        if tab not in live:
            remove_row(label, tab)
            return {"ok": True, "state": "already closed", "label": label, "tab": tab}
        if live[tab] != label:
            raise Fail("refused", "the live tab label does not match", 5)
        try:
            herdr("tab", "close", tab)
        except RuntimeError as e:
            raise Fail("close", str(e), 5)
        if tab in {t["tab_id"] for t in live_tabs()}:
            raise Fail("close", "the tab is still open; row kept", 5)
        remove_row(label, tab)
    return {"ok": True, "state": "closed", "label": label, "tab": tab}


def create_tab(workspace, cwd, label):
    made = herdr("tab", "create", "--workspace", workspace, "--cwd", str(cwd), "--label", label, "--no-focus")
    tab = (made.get("tab") or {}).get("tab_id") or made.get("tab_id")
    pane = (made.get("root_pane") or {}).get("pane_id") or made.get("pane_id")
    if not tab or not pane:
        raise RuntimeError("tab create reply had no tab or pane id")
    return tab, pane


def command_tab():
    """One explicit command in a new, unfocused shell. Never start an agent or use the tmp registry."""
    data = json.load(sys.stdin)
    command, cwd, ws = data["command"], data["cwd"], data["workspace"]
    if (not command.strip() or len(command.encode("utf-16-le")) > 8000 or not os.path.isabs(cwd)
            or any((ord(c) < 32 and c not in "\n\t") or 127 <= ord(c) <= 159 for c in command)):
        raise Fail("validate", "invalid command or folder", 2)

    def check_source():
        source = herdr("pane", "get", data["source"])["pane"]
        if (source["pane_id"] != data["source"] or source["workspace_id"] != ws
                or (source.get("foreground_cwd") or source.get("cwd")) != cwd
                or source.get("terminal_id") != data.get("terminal")
                or source["tab_id"] != data["tab"]):
            raise Fail("refused", "source changed")

    try:
        check_source()
        tab, pane = create_tab(ws, cwd, "Command")
        if pane == data["source"] or tab == data["tab"]:
            raise Fail("refused", "no new pane")
        # A new shell runs helpers beside itself while it reads its startup files: wait until it stands alone.
        deadline = time.monotonic() + 10
        while not (fg := foreground(pane)) or (fg & SHELLS and not fg <= SHELLS):
            if time.monotonic() >= deadline:
                raise Fail("refused", "no shell")
            time.sleep(0.1)
        fresh = herdr("pane", "get", pane)["pane"]
        if (not fg <= SHELLS or fresh.get("agent") or fresh.get("focused") or fresh["pane_id"] != pane
                or fresh["tab_id"] != tab or fresh["workspace_id"] != ws
                or (fresh.get("foreground_cwd") or fresh.get("cwd")) != cwd):
            raise Fail("refused", "new terminal changed")
        check_source()
    except Exception as e:
        # Nothing was typed yet. A new tab stays open: someone may be using it by now.
        raise e if isinstance(e, Fail) else Fail("refused", "herdr failed before the command")
    # Only the destination shell interprets the script. A single terminal line preserves newlines and quotes.
    payload = base64.b64encode(command.encode()).decode()
    runner = "import base64,os,sys;os.execl('/bin/sh','sh','-c',base64.b64decode(sys.argv[1]))"
    herdr("pane", "run", pane, shlex.join(["python3", "-I", "-c", runner, payload]))
    return {"ok": True, "tab": tab, "pane": pane}


OPS = {
    "probe": (op_probe, ()),
    "privacy": (op_privacy, ()),
    "status": (op_status, ("label",)),
    "open": (op_open, ("agent", "model", "owner", "card", "workspace")),
    "close": (op_close, ("tab", "label")),
}


def main(argv):
    if argv == ["command"]:
        try:
            print(json.dumps(command_tab()))
            return 0
        except Fail as e:
            # Raised only before the new terminal got the command.
            print(json.dumps({"ok": False, "phase": "refused" if e.phase in ("refused", "validate") else "command"}))
            return 5
        except Exception:
            # Transport errors can contain the launch line. Never echo it or try a second time.
            print(json.dumps({"ok": False, "phase": "command"}))
            return 5
    try:
        global SHOW_TIMEOUT
        SHOW_TIMEOUT = parse_show_timeout()
        if not argv or argv[0] not in OPS:
            raise Fail("args", "usage: probe|privacy|open|close|status", 2)
        fn, allowed = OPS[argv[0]]
        res = fn(parse_args(argv[1:], allowed))
        print(json.dumps(res))
        return 0 if res.get("ok") else 5
    except Fail as e:
        print(json.dumps({"ok": False, "phase": e.phase, "why": e.why, **e.extra}))
        return e.code
    except Exception as e:  # always one JSON line, never a traceback
        print(json.dumps({"ok": False, "phase": "error", "why": str(e)[:200]}))
        return 5


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
