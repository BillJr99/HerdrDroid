#!/usr/bin/env python3
"""Coordinator reads for HerdrDroid.

One JSON object on stdin, one JSON object on stdout, the same shape as the Board plugin.
The phone runs this file over the SSH session it already has. It does not type into a pane.

Reads come from the server's own tools when they are installed (health, queue, needs-you,
decisions). A missing tool is "unavailable", never a guess. Message text from the queue is
never copied into the reply.

Quiet mode writes typing.json under the plugin state directory. A nudge or kickoff tool
treats that file as a hold for 15 minutes from the first forced write, or while a typing
pulse is under 20 seconds old. Later writes do not move the forced start.
"""

import json
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

INTERFACE = 1
PLUGIN_ID = "herdrdroid.cogload"
HOLD_S = 20
FORCED_MAX_S = 900
MAX_REQUEST = 64_000
MAX_TOOL = 200_000
NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,80}$")
SECRET = re.compile(
    r"(?i)(api[_-]?key|secret|password|(?:access[_-])?token\s*[:=]|-----BEGIN|(?<![A-Za-z0-9])sk-|ghp_|github_pat_|xox[abposr]-)"
)
COMMANDS = (
    "startup", "info", "health", "queue", "cancel", "merge",
    "needs", "since", "decisions", "quiet", "gate",
)


HEALTH_BIN = "user-pane-health"
SEND_BIN = "user-pane-send.py"
KANBAN_BIN = "user-kanban.py"


class Failure(Exception):
    def __init__(self, code, message):
        self.response = {"ok": False, "error": {"code": code, "message": message}}


def plain(value, limit=240):
    text = "".join(ch if ch == "\n" or ord(ch) >= 32 else " " for ch in str(value))
    text = re.sub(r"\s+", " ", text).strip()
    if SECRET.search(text):
        return ""
    return text[:limit]


def as_bool(value):
    if isinstance(value, bool):
        return value
    if isinstance(value, str):
        low = value.strip().lower()
        if low.startswith("not "):
            return False
        return low in {"1", "true", "yes", "running", "hold"}
    return bool(value)


def as_num(value, limit=100):
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    if value < 0 or value > limit:
        return None
    return int(value) if float(value).is_integer() else round(float(value), 1)


def state_dir():
    raw = os.environ.get("HERDR_PLUGIN_STATE_DIR") or os.environ.get("COGLOAD_STATE")
    if raw:
        return Path(raw)
    return Path.home() / ".local" / "state" / "herdr" / "plugins" / PLUGIN_ID


def typing_path():
    return state_dir() / "typing.json"


def tool_path(env_key, filename):
    """The tool set for this server, else user-NAME, else a program with another prefix; ~/bin comes before the PATH."""
    override = os.environ.get(env_key)
    if override:
        return override
    home_bin = Path.home() / "bin"
    folders = [home_bin, *(Path(p) for p in os.environ.get("PATH", "").split(os.pathsep) if p)]
    for pattern in (filename, filename.replace("user-", "*-", 1)):
        for folder in folders:
            for path in sorted(folder.glob(pattern)):
                if path.is_file() and (folder == home_bin or os.access(path, os.X_OK)):
                    return str(path)
    return str(home_bin / filename)


def decisions_path():
    raw = os.environ.get("COGLOAD_DECISIONS")
    if raw:
        return Path(raw)
    return Path.home() / "agents" / "tasks" / "decisions.jsonl"


def run_tool(argv, timeout=20):
    try:
        done = subprocess.run(argv, capture_output=True, text=True, timeout=timeout)
    except (OSError, subprocess.SubprocessError):
        return 127, "", ""
    out = done.stdout or ""
    if len(out) > MAX_TOOL:
        out = out[:MAX_TOOL]
    return done.returncode, out, ""


def load_json(text):
    raw = (text or "").strip()
    if not raw:
        return None
    try:
        value = json.loads(raw)
    except json.JSONDecodeError:
        line = raw.splitlines()[-1].strip()
        try:
            value = json.loads(line)
        except json.JSONDecodeError:
            return None
    return value if isinstance(value, dict) else None


def json_lines(text):
    """One JSON value per line. None when any non-empty line is not JSON."""
    rows = []
    saw = False
    for line in (text or "").splitlines():
        line = line.strip()
        if not line:
            continue
        saw = True
        try:
            item = json.loads(line)
        except json.JSONDecodeError:
            return None
        if isinstance(item, list):
            if not all(isinstance(row, dict) for row in item):
                return None
            rows.extend(item)
        elif isinstance(item, dict):
            rows.append(item)
        else:
            return None
    return rows if saw else []


def card_payload(text):
    """Cards from a {cards:[]} object, a bare array, or JSON Lines. Empty text is no cards."""
    raw = (text or "").strip()
    if not raw:
        return [], {}
    try:
        value = json.loads(raw)
    except json.JSONDecodeError:
        rows = json_lines(raw)
        return None if rows is None else (rows, {})
    if isinstance(value, dict):
        rows = value.get("cards")
        if isinstance(rows, list):
            return rows, value
        if isinstance(value.get("id"), str):
            return [value], {}
        return None
    if isinstance(value, list):
        return value, {}
    return None


def pane_payload(text):
    """Health rows from a JSON array or an object with panes. None when the shape is neither."""
    raw = (text or "").strip()
    if not raw:
        return None
    try:
        value = json.loads(raw)
    except json.JSONDecodeError:
        return None
    if isinstance(value, list):
        return value
    if isinstance(value, dict):
        rows = value.get("panes")
        if rows is None:
            rows = value.get("rows")
        return rows if isinstance(rows, list) else None
    return None


def require_name(value, label):
    if not isinstance(value, str) or not NAME.fullmatch(value) or value.lower() == "copilot":
        raise Failure("bad_request", label + " is not a usable name.")
    return value


def first(obj, *keys):
    for key in keys:
        if key in obj and obj[key] not in (None, ""):
            return obj[key]
    return None


def health_row(obj):
    if not isinstance(obj, dict):
        return None
    tab = plain(first(obj, "tab", "pane", "label", "name") or "", 80)
    if not tab or not NAME.fullmatch(tab):
        return None
    skills = []
    raw_skills = obj.get("skills") or []
    if isinstance(raw_skills, list):
        for item in raw_skills[:8]:
            name = plain(item, 24)
            if name and re.fullmatch(r"[a-z][a-z0-9-]{0,23}", name):
                skills.append(name)
    age = first(obj, "quota_age", "quota_age_s")
    return {
        "tab": tab,
        "model": plain(first(obj, "model") or "", 80),
        "reasoning": plain(first(obj, "reasoning", "effort") or "", 40),
        "context_pct": as_num(first(obj, "context_pct", "ctx_pct", "context"), 1000),
        "quota_pct": as_num(first(obj, "quota_pct", "quota")),
        "quota_age": plain(age if age is not None else "", 40),
        "skills": skills,
        "queued": int(obj["queued"]) if isinstance(obj.get("queued"), int) and 0 <= obj["queued"] <= 999 else 0,
        "quota_hold": as_bool(first(obj, "quota_hold", "hold")),
        "stale": as_bool(obj.get("stale")),
    }


def queue_row(obj):
    if not isinstance(obj, dict):
        return None
    ident = plain(first(obj, "id") or "", 80)
    tab = plain(first(obj, "tab", "label") or "", 80)
    if not ident or not NAME.fullmatch(ident) or not tab or not NAME.fullmatch(tab):
        return None
    state = plain(first(obj, "state") or "pending", 24) or "pending"
    age = first(obj, "age", "age_s")
    return {
        "id": ident,
        "tab": tab,
        "state": state,
        "age": plain(age if age is not None else "", 24),
        "caller": plain(first(obj, "caller") or "", 80),
    }


def card_row(obj):
    if not isinstance(obj, dict):
        return None
    ident = plain(first(obj, "id") or "", 80)
    if not ident or not NAME.fullmatch(ident):
        return None
    row = {
        "id": ident,
        "title": plain(first(obj, "title") or "", 160),
        "status": plain(first(obj, "status") or "", 40),
        "owner": plain(first(obj, "owner") or "", 80),
        "next": plain(first(obj, "next") or "", 160),
        "why": plain(first(obj, "why") or "", 80),
    }
    reasons = obj.get("reasons")
    if isinstance(reasons, list):
        kept = []
        for item in reasons[:8]:
            text = plain(item, 40)
            if text and re.fullmatch(r"[a-z0-9-]{1,40}", text):
                kept.append(text)
        row["reasons"] = kept
    marker = plain(first(obj, "marker") or "", 40)
    if marker:
        row["marker"] = marker
    return row


def parse_queue_text(text):
    if "worker:" not in text and "state=" not in text:
        return None
    worker = False
    entries = []
    row = re.compile(
        r"^\s*(\S+)\s+id=(\S+)\s+age=(\S+)\s+state=(\S+)(?:\s+caller=(\S+))?"
    )
    for line in text.splitlines():
        if line.startswith("worker:"):
            low = line.lower()
            worker = "running" in low and "not running" not in low
            continue
        match = row.match(line)
        if not match:
            continue
        entries.append(queue_row({
            "tab": match.group(1), "id": match.group(2), "age": match.group(3),
            "state": match.group(4), "caller": match.group(5) or "",
        }))
    return {"worker": worker, "entries": [e for e in entries if e][:80]}


def tool_json(argv, runner, what):
    code, out, _err = runner(argv)
    if code == 127:
        raise Failure("unavailable", what + " is not on this server.")
    parsed = load_json(out)
    if parsed is None and code != 0:
        raise Failure("unavailable", what + " is not available on this server yet.")
    if parsed is None:
        return code, None, out
    if parsed.get("ok") is False:
        raise Failure("unavailable", what + " is not available on this server yet.")
    return code, parsed, out


def do_health(runner):
    code, out, _err = runner([tool_path("COGLOAD_HEALTH", HEALTH_BIN), "--json"])
    if code == 127:
        raise Failure("unavailable", "Pane health is not on this server.")
    rows = pane_payload(out)
    if rows is None:
        raise Failure("unavailable", "Pane health did not return a pane list.")
    return {"panes": [row for row in (health_row(item) for item in rows[:80]) if row]}


def cards_from(code, out, what):
    if code == 127:
        raise Failure("unavailable", what + " is not on this server.")
    parsed = card_payload(out)
    if parsed is None or (code != 0 and not (out or "").strip()):
        raise Failure("unavailable", what + " did not return a card list.")
    rows, meta = parsed
    cards = [row for row in (card_row(item) for item in rows[:80]) if row]
    return cards, meta if isinstance(meta, dict) else {}


def do_queue(data, runner):
    send = tool_path("COGLOAD_SEND", SEND_BIN)
    code, out, _err = runner([send, "--queue-status", "--json"])
    if code == 127:
        raise Failure("unavailable", "The send queue is not on this server.")
    parsed = load_json(out)
    if not isinstance(parsed, dict) or parsed.get("ok") is False:
        code2, out2, _err2 = runner([send, "--queue-status"])
        text = parse_queue_text(out2 if code2 == 0 else "")
        if text is None:
            raise Failure("unavailable", "The send queue is not available on this server yet.")
        parsed = text
    rows = parsed.get("entries") or parsed.get("pending") or parsed.get("items") or []
    if not isinstance(rows, list):
        rows = []
    entries = [row for row in (queue_row(item) for item in rows[:80]) if row]
    tab = data.get("tab")
    if tab not in (None, ""):
        tab = require_name(tab, "A tab")
        entries = [row for row in entries if row["tab"] == tab]
    worker = parsed.get("worker")
    if isinstance(worker, str):
        worker = as_bool(worker)
    return {"worker": bool(worker), "entries": entries}


def do_cancel(data, runner):
    ident = require_name(data.get("id"), "A queue id")
    code, _parsed, _out = tool_json(
        [tool_path("COGLOAD_SEND", SEND_BIN), "--cancel", ident], runner, "Cancel")
    if code != 0:
        raise Failure("unavailable", "Cancel is not available on this server yet.")
    return {"id": ident}


def do_merge(data, runner):
    tab = require_name(data.get("tab"), "A tab")
    code, _parsed, _out = tool_json(
        [tool_path("COGLOAD_SEND", SEND_BIN), "--merge", tab], runner, "Merge")
    if code != 0:
        raise Failure("unavailable", "Merge is not available on this server yet.")
    return {"tab": tab}


def do_needs(runner):
    kanban = tool_path("COGLOAD_KANBAN", KANBAN_BIN)
    code, out, _err = runner([kanban, "needs-user", "--json"])
    if code != 0:  # a board tool from before the command had this name
        code, out, _err = runner([kanban, "needs-bill", "--json"])
    cards, _meta = cards_from(code, out, "Needs you")
    return {"cards": cards}


def do_since(data, runner):
    kanban = tool_path("COGLOAD_KANBAN", KANBAN_BIN)
    code, out, _err = runner([kanban, "since", "--json"])
    cards, meta = cards_from(code, out, "Since you looked")
    marker = plain(meta.get("marker") or meta.get("since") or "", 40)
    if not marker:
        marks = [row["marker"] for row in cards if row.get("marker")]
        marker = marks[0] if marks else ""
    if data.get("mark") is True:
        marked, _mout, _merr = runner([kanban, "since", "--mark"])
        if marked != 0:
            raise Failure("unavailable", "Mark seen is not available on this server yet.")
    return {"marker": marker, "cards": cards}


DECISION_FIELDS = (("ts", 40), ("quote", 240), ("rule", 240), ("section", 80), ("card", 80))


def do_decisions(path):
    rows = []
    if path.is_file():
        try:
            raw = path.read_bytes()
        except OSError:
            raw = b""
        if len(raw) > 262144:
            raw = raw[-262144:].split(b"\n", 1)[-1]
        for line in raw.decode("utf-8", "replace").splitlines():
            line = line.strip()
            if not line:
                continue
            try:
                item = json.loads(line)
            except json.JSONDecodeError:
                continue
            if not isinstance(item, dict):
                continue
            row = {}
            secret = False
            for key, limit in DECISION_FIELDS:
                raw_value = item.get(key) or ""
                cleaned = plain(raw_value, limit)
                if str(raw_value).strip() and not cleaned:
                    secret = True
                    break
                row[key] = cleaned
            if secret or not any(row.values()):
                continue
            rows.append(row)
    return {"decisions": rows[-40:]}


def _stamp(value):
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    return int(value)


def read_hold(path, now):
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError, UnicodeError):
        return {"hold": False, "forced": False, "age_s": None}
    if not isinstance(data, dict):
        return {"hold": False, "forced": False, "age_s": None}
    forced = data.get("forced") is True
    typing = data.get("typing") is True
    at = _stamp(data.get("at"))
    started = _stamp(data.get("forced_at"))
    if forced and started is None:
        started = at
    age = None if at is None else max(0, int(now - at))
    forced_age = None if started is None else max(0, int(now - started))
    fresh = age is not None and age <= HOLD_S
    forced_fresh = forced and forced_age is not None and forced_age <= FORCED_MAX_S
    hold = forced_fresh or (typing and fresh)
    return {"hold": hold, "forced": forced, "age_s": age}


def write_hold(path, typing, forced, now):
    path.parent.mkdir(parents=True, exist_ok=True)
    previous = None
    try:
        previous = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError, UnicodeError):
        previous = None
    started = None
    if forced:
        if isinstance(previous, dict) and previous.get("forced") is True:
            started = _stamp(previous.get("forced_at"))
            if started is None:
                started = _stamp(previous.get("at"))
        if started is None:
            started = int(now)
    body = {"typing": bool(typing), "forced": bool(forced), "at": int(now)}
    if started is not None:
        body["forced_at"] = started
    tmp = path.with_suffix(".json.tmp")
    tmp.write_text(json.dumps(body), encoding="utf-8")
    os.replace(tmp, path)
    return read_hold(path, now)


def execute(command, data, now, runner, decisions, hold_file):
    if command in ("startup", "info"):
        return {"interface_version": INTERFACE, "plugin_id": PLUGIN_ID}
    if command == "health":
        return do_health(runner)
    if command == "queue":
        return do_queue(data, runner)
    if command == "cancel":
        return do_cancel(data, runner)
    if command == "merge":
        return do_merge(data, runner)
    if command == "needs":
        return do_needs(runner)
    if command == "since":
        return do_since(data, runner)
    if command == "decisions":
        return do_decisions(decisions)
    if command == "quiet":
        return write_hold(hold_file, data.get("typing") is True, data.get("forced") is True, now)
    if command == "gate":
        return read_hold(hold_file, now)
    raise Failure("bad_request", "Unknown coordinator command.")


def read_request():
    raw = sys.stdin.buffer.read(MAX_REQUEST + 1)
    if len(raw) > MAX_REQUEST:
        raise Failure("bad_request", "The request is too large.")
    if not raw.strip():
        return {}
    try:
        value = json.loads(raw.decode("utf-8"))
    except (UnicodeError, json.JSONDecodeError):
        raise Failure("bad_request", "A JSON request object is required.")
    if not isinstance(value, dict):
        raise Failure("bad_request", "A JSON request object is required.")
    return value


def main(argv=None):
    argv = list(sys.argv[1:] if argv is None else argv)
    command = argv[0] if argv else ""
    if command not in COMMANDS:
        print(json.dumps({"ok": False, "error": {"code": "bad_request", "message": "Unknown coordinator command."}}))
        return 2
    try:
        data = {} if command in ("startup", "gate") else read_request()
        now = time.time()
        payload = execute(command, data, now, run_tool, decisions_path(), typing_path())
        if command == "gate":
            print("hold" if payload.get("hold") else "clear")
            return 0 if payload.get("hold") else 1
        print(json.dumps({"ok": True, **payload}, ensure_ascii=False))
        return 0
    except Failure as exc:
        print(json.dumps(exc.response, ensure_ascii=False))
        return 2


if __name__ == "__main__":
    sys.exit(main())
