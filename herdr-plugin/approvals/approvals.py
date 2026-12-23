#!/usr/bin/env python3
"""Batched answers for a server's approval queue, for HerdrDroid.

One JSON object on stdin, one JSON object on stdout, the same shape as the Board plugin. The
phone runs this file over the SSH session it already has.

This plugin decides nothing on its own word. Any program on the server can start a herdr plugin,
so a call that arrives here proves nothing about who made it. Every answer therefore needs a
one-time code, which goes to the server's own approval tool on standard input, and only that tool
checks it. Without a code nothing is sent to the tool. The plugin never prints a request, never
stores the code, and never tries a code twice.
"""

import glob
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time

INTERFACE = 1
PLUGIN_ID = "herdrdroid.approvals"
COMMANDS = ("info", "wait", "answer")
MAX_REQUEST = 64_000
MAX_ANSWERS = 50
MAX_WAIT_S = 50
TICK_S = 3
ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
DIGEST = re.compile(r"[0-9a-fA-F]{16,128}")
CODE = re.compile(r"[0-9]{6,8}")
TOOL = re.compile(r"[A-Za-z0-9._][A-Za-z0-9._-]*|/[A-Za-z0-9._/-]+")
CODE_REFUSED = 7
DEFAULTS = {"list": ["list", "--json"], "answer": ["answer", "-"]}


class Failure(Exception):
    def __init__(self, code, message):
        self.response = {"ok": False, "error": {"code": code, "message": message}}


def config_dir():
    if directory := os.environ.get("HERDR_PLUGIN_CONFIG_DIR"):
        return directory
    try:
        done = subprocess.run([os.environ.get("HERDR_BIN_PATH") or "herdr", "plugin", "config-dir", PLUGIN_ID],
                              stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=5)
    except (OSError, subprocess.SubprocessError):
        return ""
    return done.stdout.strip() if done.returncode == 0 else ""


def settings():
    """config.json: {"tool": path or name, "list": [arguments], "answer": [arguments]}, each optional."""
    directory = config_dir()
    path = os.path.join(directory, "config.json")
    if not os.path.isabs(directory) or not os.path.exists(path):
        return dict(DEFAULTS)
    try:
        with open(path, encoding="utf-8") as stream:
            value = json.load(stream)
        good = isinstance(value, dict) and isinstance(value.get("tool", ""), str) and all(
            isinstance(value.get(k, []), list) and all(isinstance(a, str) for a in value.get(k, [])) for k in DEFAULTS)
    except (OSError, ValueError):
        good = False
    if not good:
        raise Failure("config", "The plugin's config.json could not be read.")
    return {**DEFAULTS, **value}


def find_tool(config):
    """The configured tool, or the one the app finds too: user-ask-queue, ask-queue, or a program whose name ends in -ask-queue."""
    home = os.path.expanduser("~")
    folders = [home + "/.local/bin", home + "/bin"]
    if config.get("tool"):
        name = os.path.expanduser(config["tool"])
        return next(filter(None, (shutil.which(name, path=p) for p in (None, *folders))), None)
    names = [p for n in ("user-ask-queue", "ask-queue") for p in [shutil.which(n)] + [f"{d}/{n}" for d in folders]]
    names += [p for f in folders for p in sorted(glob.glob(glob.escape(f) + "/*-ask-queue"))]
    return next((p for p in names if p and os.path.isfile(p) and os.access(p, os.X_OK)), None)


def run(argv, text="", timeout=30):
    """(exit code, stdout, stderr); the exit code is None when it is not known how the call ended."""
    try:
        done = subprocess.run(argv, input=text, capture_output=True, text=True, errors="replace", timeout=timeout)
    except subprocess.TimeoutExpired:
        return None, "", ""
    except OSError:
        raise Failure("no_tool", "The approval tool could not be started.")
    return done.returncode, done.stdout, done.stderr


def mark_of(config, tool):
    """A fingerprint of the queue. It tells that something changed, and nothing about what."""
    status, out, _ = run([tool, *config["list"]])
    try:
        rows = json.loads(out)["items"] if status == 0 else None
        seen = sorted([str(r.get("id")), str(r.get("status")), str(r.get("digest"))] for r in rows)
    except (ValueError, KeyError, TypeError, AttributeError):
        raise Failure("unavailable", "The approval tool did not return its list.")
    return hashlib.sha256(json.dumps(seen).encode()).hexdigest()


def wait(data, config, tool, sleep=time.sleep):
    """Returns at once without a mark, else when the queue no longer matches it or the time is over."""
    before = data.get("mark")
    seconds = data.get("seconds", 0)
    if type(seconds) is not int or before is not None and not isinstance(before, str):
        raise Failure("bad_request", "A mark and a number of seconds are required.")
    end = time.monotonic() + min(max(seconds, 0), MAX_WAIT_S)
    now = mark_of(config, tool)
    while before and now == before and time.monotonic() + TICK_S <= end:
        sleep(TICK_S)
        now = mark_of(config, tool)
    return {"mark": now, "changed": bool(before) and now != before}


def plain(text, code):
    text = "".join(c if c.isprintable() else " " for c in text).replace(code, "[code]")
    return " ".join(text.split())[:300]


def answer(data, config, tool):
    code = data.get("code")
    code = code.replace(" ", "") if isinstance(code, str) else ""
    if not CODE.fullmatch(code):
        raise Failure("code_needed", "Nothing was decided. A code from your authenticator is needed.")
    rows = data.get("answers")
    if not isinstance(rows, list) or not 1 <= len(rows) <= MAX_ANSWERS:
        raise Failure("bad_request", "Nothing was decided. Between 1 and %d answers are needed." % MAX_ANSWERS)
    words = {True: [], False: []}
    ids = []
    for row in rows:
        ident, digest, yes = (row.get("id"), row.get("digest"), row.get("approve")) if isinstance(row, dict) else (None,) * 3
        if not (isinstance(ident, str) and ID.fullmatch(ident) and isinstance(digest, str) and DIGEST.fullmatch(digest)
                and isinstance(yes, bool)) or ident in ids:
            raise Failure("bad_request", "Nothing was decided. One of the answers could not be read.")
        ids.append(ident)
        words[yes].append(ident + ":" + digest[:64].lower())
    argv = [tool, *config["answer"]]
    for yes, name in ((True, "yes"), (False, "no")):
        if words[yes]:
            argv += [name, *words[yes]]
    # The code is read from standard input: arguments show in the process list and in logs.
    status, out, err = run(argv, code + "\n", timeout=30 + 45 * len(rows))
    if status == CODE_REFUSED:
        raise Failure("code_refused", "Nothing was decided. The code was not accepted. Wait for the next one and type that.")
    done = {m[1]: m[2] for m in re.finditer(r"^(\S+) (approved|denied): ", out, re.M)}
    refused = {m[2]: m[1] for m in re.finditer(r"^NOT answered: ((\S+) .*)$", err, re.M)}
    if status not in (0, None) and not done and not refused:
        raise Failure("tool", "The approval tool did not take the answers (exit %d). Look at the list before you try again." % status)
    results = []
    for ident in ids:
        if ident in done:
            results.append({"id": ident, "outcome": done[ident]})
        elif ident in refused:
            results.append({"id": ident, "outcome": "refused", "text": plain(refused[ident], code)})
        else:
            results.append({"id": ident, "outcome": "unknown"})
    return {"results": results}


def execute(command, data):
    config = settings()
    if named := data.get("tool"):
        if not isinstance(named, str) or not TOOL.fullmatch(named):
            raise Failure("bad_request", "Nothing was decided. The name of the approval tool is not valid.")
        config["tool"] = named
    tool = find_tool(config)
    if command == "info":
        return {"interface_version": INTERFACE, "plugin_id": PLUGIN_ID, "tool": tool is not None}
    if tool is None:
        raise Failure("no_tool", "There is no approval tool on this server, or the one that is set for it is not there.")
    return wait(data, config, tool) if command == "wait" else answer(data, config, tool)


def read_request():
    raw = sys.stdin.buffer.read(MAX_REQUEST + 1)
    try:
        value = json.loads(raw.decode("utf-8")) if raw.strip() else {}
    except ValueError:
        value = None
    if len(raw) > MAX_REQUEST or not isinstance(value, dict):
        raise Failure("bad_request", "A JSON request object is required.")
    return value


def main(argv=None):
    argv = list(sys.argv[1:] if argv is None else argv)
    try:
        if len(argv) != 1 or argv[0] not in COMMANDS:
            raise Failure("bad_request", "Unknown approvals command.")
        # herdr starts the info action without a request.
        print(json.dumps({"ok": True, **execute(argv[0], {} if argv[0] == "info" else read_request())}))
        return 0
    except Failure as exc:
        print(json.dumps(exc.response))
        return 2


if __name__ == "__main__":
    sys.exit(main())
