"""HerdrDroid transcript reader.

HerdrDroid sends this script over its SSH connection on every poll (python3 - <agent> <cwd> <cursor>)
and nothing is installed on the computer. It finds the session log the agent in a pane is writing,
reads what was added since the cursor, and prints one JSON object of display items:

  {"ok": true, "src": agent, "cur": {...}, "reset": bool, "more": bool, "title": str|null,
   "items": [...]}

Items (all carry "k", a key that is stable across polls, so a re-sent item replaces the old one;
"ts" is the record's time in epoch ms where the log has one, and "at" a time read from the agent's
other files (Grok's updates and rewind points, Kiro's turn ends), shown on the message only (2.1.4)):
  {"t": "user", "text"}            a message you sent
  {"t": "text", "text", "ends"?}   the agent's reply (Markdown); "ends" when Claude's log says its turn ended with it (2.3.0)
  {"t": "think", "text", "ms"}     reasoning, when the agent records it
  {"t": "tool", "id", "name", "title", "input", "diff"?, "patch"?, "out"?, "err"?, "state"}
  {"t": "result", "ref", "out", "err"}   a tool's output, matched to its call by id
  {"t": "note", "text"}            a quiet line: a slash command, a compaction, an interruption

Only reads. Every log is opened read-only, and the SQLite ones in read-only URI mode. The only
tables read are the message tables named below.
"""
import glob
import json
import os
import re
import select
import signal
import sqlite3
import stat
import sys
import threading
import time
import urllib.parse

HOME = os.path.expanduser("~")
TAIL_BYTES = 1_500_000       # how much of a long log the first read shows
DELTA_BYTES = 2 * TAIL_BYTES  # the most one read takes after its cursor; the next read goes on from there (1.3.0)
FIRST_ROWS = 400             # the same for the SQLite logs
OUT_CHARS = 6000             # a tool's output is cut here
IN_CHARS = 4000              # and its input here
# 2.2.15 (Bill: a long question "didn't render in chat view"): a question tool's input is the question itself, read
# back as JSON by the app; cut at IN_CHARS it no longer parses and the question vanishes from the chat. Kept whole
# up to this much (several thousand characters of question and option text with room to spare).
ASK_IN_CHARS = 64000
ASK_TOOLS = {"askuserquestion", "question", "ask_user", "ask_user_question", "request_user_input", "request_user_input_async"}


def end_with_the_channel():
    """Ends the program as soon as nobody can read its output, with nothing to write too: sshd counts a session until then.
    The main thread is interrupted, so a private copy it has open is removed; one that does not end in 2 s is ended anyway."""
    signal.signal(signal.SIGINT, lambda *_: sys.exit(0))  # ssh may start the program with interrupts ignored
    def wait():
        p = select.poll()
        p.register(1, 0)  # no events asked for: only an error or a hang-up is told
        p.poll()
        signal.pthread_kill(threading.main_thread().ident, signal.SIGINT)
        time.sleep(2)
        os._exit(0)
    threading.Thread(target=wait, daemon=True).start()


def done(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False))
    sys.exit(0)


def clip(v, n):
    if v is None:
        return None
    s = v if isinstance(v, str) else json.dumps(v, ensure_ascii=False, indent=1)
    return s if len(s) <= n else s[:n] + "\n… (%d more characters)" % (len(s) - n)


def text_of(content):
    """The plain text in a content field: a string, or a list of text blocks."""
    if content is None:
        return ""
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        parts = []
        for b in content:
            if isinstance(b, str):
                parts.append(b)
            elif isinstance(b, dict):
                if isinstance(b.get("text"), str):
                    parts.append(b["text"])
                elif b.get("type") in ("image", "input_image"):
                    parts.append("[image]")
                elif isinstance(b.get("content"), (str, list)):
                    parts.append(text_of(b["content"]))
        return "\n".join(p for p in parts if p)
    if isinstance(content, dict):
        for k in ("text", "output", "content", "stdout"):
            if isinstance(content.get(k), (str, list)):
                return text_of(content[k])
    return json.dumps(content, ensure_ascii=False)


def as_args(v):
    if isinstance(v, dict):
        return v
    if isinstance(v, str):
        try:
            p = json.loads(v)
            return p if isinstance(p, dict) else {"input": v}
        except Exception:
            return {"input": v}
    return {}


def base(p):
    return os.path.basename(str(p).rstrip("/")) or str(p)


def first_line(s, n=90):
    s = str(s).strip().splitlines()[0] if str(s).strip() else ""
    return s if len(s) <= n else s[: n - 1] + "…"


SHELL = {"bash", "shell", "exec_command", "run_shell_command", "terminal", "run_terminal_cmd", "execute",
         "local_shell", "container.exec", "run_command", "command"}
READ = {"read", "read_file", "view", "cat", "open_file", "readfile"}
WRITE = {"write", "write_file", "create_file", "writefile"}
EDIT = {"edit", "multiedit", "str_replace", "str_replace_editor", "edit_file", "replace", "apply_patch", "patch",
        "search_replace", "editfile", "notebookedit"}
SEARCH = {"grep", "search", "ripgrep", "rg", "search_files", "codebase_search", "grep_search", "file_search"}
FIND = {"glob", "find", "list", "ls", "list_dir", "list_directory", "find_files"}


def tool_item(key, call_id, name, args, out=None, err=None, state="run"):
    name = name or "tool"
    a = as_args(args)
    low = name.lower().split("__")[-1].split(".")[-1]
    path = a.get("file_path") or a.get("path") or a.get("target_file") or a.get("filePath") or a.get("filename")
    cmd = a.get("command") or a.get("cmd")
    if isinstance(cmd, list):
        cmd = " ".join(str(x) for x in cmd if x not in ("bash", "-lc", "-c")) if cmd else ""
    item = {"k": key, "t": "tool", "id": call_id, "name": name, "state": state}
    if low in SHELL or (cmd and low not in EDIT):
        item["title"] = "$ " + first_line(cmd or a.get("input") or "")
        item["kind"] = "shell"
    elif low in READ:
        item["title"] = "Read " + base(path or "")
        item["kind"] = "read"
    elif low in WRITE:
        item["title"] = "Write " + base(path or "")
        item["kind"] = "edit"
        if isinstance(a.get("content"), str):
            item["diff"] = {"path": path, "old": "", "new": clip(a["content"], IN_CHARS)}
    elif low in EDIT:
        item["kind"] = "edit"
        if low == "apply_patch" or "patch" in a or (isinstance(a.get("input"), str) and "*** Begin Patch" in a["input"]):
            patch = a.get("patch") or a.get("input") or ""
            files = re.findall(r"\*\*\* (?:Update|Add|Delete) File: (.+)", patch)
            item["title"] = "Edit " + (", ".join(base(f) for f in files[:3]) if files else "files")
            item["patch"] = clip(patch, IN_CHARS)
        elif isinstance(a.get("edits"), list):
            item["title"] = "Edit " + base(path or "")
            old = "\n".join(str(e.get("old_string") or e.get("oldText") or "") for e in a["edits"] if isinstance(e, dict))
            new = "\n".join(str(e.get("new_string") or e.get("newText") or "") for e in a["edits"] if isinstance(e, dict))
            item["diff"] = {"path": path, "old": clip(old, IN_CHARS), "new": clip(new, IN_CHARS)}
        else:
            item["title"] = "Edit " + base(path or "")
            old = a.get("old_string") or a.get("oldString") or a.get("old_str") or a.get("oldText")
            new = a.get("new_string") or a.get("newString") or a.get("new_str") or a.get("newText")
            if old is not None or new is not None:
                item["diff"] = {"path": path, "old": clip(old or "", IN_CHARS), "new": clip(new or "", IN_CHARS)}
    elif low in SEARCH:
        item["title"] = "Search " + first_line(a.get("pattern") or a.get("query") or a.get("regex") or "", 60)
        item["kind"] = "search"
    elif low in FIND:
        item["title"] = "Find " + first_line(a.get("pattern") or a.get("glob") or path or "", 60)
        item["kind"] = "search"
    elif "fetch" in low or a.get("url"):
        item["title"] = "Fetch " + (urllib.parse.urlparse(str(a.get("url") or "")).netloc or first_line(a.get("url") or "", 60))
        item["kind"] = "web"
    elif "websearch" in low or "web_search" in low:
        item["title"] = "Search the web: " + first_line(a.get("query") or "", 60)
        item["kind"] = "web"
    elif low in ("task", "agent", "delegate", "spawn_agent", "delegate_task"):
        item["title"] = "Agent: " + first_line(a.get("description") or a.get("prompt") or a.get("task") or "", 70)
        item["kind"] = "agent"
    elif "todo" in low or low in ("update_plan", "plan"):
        item["title"] = "Update the plan"
        item["kind"] = "plan"
    else:
        hint = a.get("description") or a.get("query") or a.get("pattern") or path or a.get("url") or a.get("name")
        item["title"] = name + (": " + first_line(hint, 60) if hint else "")
        item["kind"] = "other"
    # Files a tool hands to the user become attachments: Claude Code's SendUserFile (and other
    # send/share/upload tools) by their file arguments, and Hermes's send_message (or any tool)
    # by the MEDIA:/path tags in its arguments.
    got = []
    if re.search(r"send.*file|share|upload|attach|deliver", low):
        files = a.get("files") or a.get("paths") or a.get("attachments") or ([path] if path else [])
        if isinstance(files, str):
            files = [files]
        for f in files if isinstance(files, list) else []:
            fp = f.get("path") or f.get("file") if isinstance(f, dict) else f
            if isinstance(fp, str) and fp.strip():
                got.append(fp.strip())
    # MEDIA tags count only in a messaging tool (Hermes's send_message), never in an edit or a
    # command that merely contains the text "MEDIA:".
    if re.search(r"send|message|notify|reply|deliver", low) and low not in SHELL | EDIT | WRITE:
        for v in a.values():
            if isinstance(v, str) and "MEDIA:" in v:
                got += [m.rstrip(".,;:)]}\"'") for m in re.findall(r"MEDIA:((?:~/|/)[^\s\"'`<>]+)", v)]
    got = list(dict.fromkeys(g for g in got if g.startswith(("/", "~/")) and len(g) > 2))
    if got:
        item["attach"] = got[:10]
        item["title"] = "Sent " + ", ".join(base(f) for f in got[:3]) + (" and more" if len(got) > 3 else "")
        item["kind"] = "other"
    if path and item.get("kind") in ("edit", "read"):
        item["path"] = str(path)
        if item["kind"] == "edit" and re.search(r"\.(png|jpe?g|gif|webp|bmp)$", str(path), re.I):
            item["image"] = str(path)
    if "diff" not in item and "patch" not in item:
        item["input"] = clip(a if len(a) != 1 or "input" not in a else a["input"],
                             ASK_IN_CHARS if (low in ASK_TOOLS or (state == "run" and low in SHELL)) else IN_CHARS)
    if out is not None:
        item["out"] = clip(out, OUT_CHARS)
        item.update(cut_tests(out))
        item["err"] = bool(err)
        item["state"] = "err" if err else "ok"
    return item


# 2.3.1: lines a test program ends with. The app reads them (herdr/TurnProof.kt); this only picks the ones it may need.
TEST_LINE = re.compile(r"\d (passed|failed|passing|failing|errors?|total)\b|^(?:\W|\u2139)*(?:[A-Z]+\] *)?(Ran \d+ tests?|OK\b|FAILED\b|FAIL\b|ok\s|--- FAIL|test result:"
                       r"|(Tests|Test Suites|Test Files)\b|Tests run|Passed!|Failed!|pass \d|fail \d|\d+% tests|\d+ (examples?|tests?)\b)|BUILD (SUCC|FAIL)")
TEST_LINES = 100


def cut_tests(out):
    """The lines about tests in the part of a tool's output that [clip] leaves out: they stand at its end."""
    if not isinstance(out, str) or len(out) <= OUT_CHARS:
        return {}
    rest = re.sub(r"\x1b\[[0-9;]*m", "", out[out.rfind("\n", 0, OUT_CHARS) + 1:]).splitlines()
    return {"tests": "\n".join([s[:300] for s in rest if TEST_LINE.search(s)][-TEST_LINES:])}


def exit_in(text):
    """The exit status an agent wrote around a command's output, or None."""
    m = re.match(r"(?:(?:Chunk ID|Wall time):.*\n)*(?:Process exited with code|Exit code:?) (\d+)\s*(?:\n|$)", text) \
        or re.search(r"\n\s*Command exited with code (\d+)\s*$", text)
    return int(m.group(1)) if m else None


def result_item(key, ref, out, err=False, code=None):
    """[code]: the command's exit status, only where the agent's log gives it."""
    item = {"k": key, "t": "result", "ref": ref, "out": clip(out, OUT_CHARS), "err": bool(err), **cut_tests(out)}
    if code is None and isinstance(out, str):
        code = exit_in(out)
    if isinstance(code, int) and not isinstance(code, bool):
        item["exit"] = code
    return item


def image_of(b):
    """(mime, base64) for an image block in any agent's shape, or None."""
    if not isinstance(b, dict):
        return None
    t = b.get("type")
    if t == "image":
        src = b.get("source") if isinstance(b.get("source"), dict) else {}
        data = src.get("data") or b.get("data")
        mime = src.get("media_type") or b.get("mimeType") or b.get("mime_type") or "image/png"
        if isinstance(data, str) and data:
            return mime, data
    if t in ("input_image", "image_url"):
        url = b.get("image_url")
        url = url.get("url") if isinstance(url, dict) else url
        m = re.match(r"data:([\w/+.-]+);base64,(.*)", str(url or ""), re.S)
        if m:
            return m.group(1), m.group(2)
    return None


def image_item(key, path, off, idx, b):
    """A pointer to an image inside a log line. The picture is fetched only when shown."""
    got = image_of(b)
    if not got:
        return None
    return {"k": key, "t": "image", "src": {"file": path, "off": off, "idx": idx}, "mime": got[0],
            "kb": len(got[1]) * 3 // 4 // 1024}


# ---- JSONL logs ----------------------------------------------------------------------------------

def read_jsonl(path, cur):
    """New complete lines since the cursor, as (line offset, record) pairs. With "earlier" in the
    cursor, the 1.5 MB before that offset instead (Load earlier messages)."""
    size = os.path.getsize(path)
    if cur.get("file") == path and isinstance(cur.get("earlier"), int):
        end_at = min(cur["earlier"], size)
        start = max(0, end_at - min(TAIL_BYTES, cur.get("page") or TAIL_BYTES))
        with open(path, "rb") as f:
            f.seek(start)
            data = f.read(end_at - start)
        if start > 0:
            nl = data.find(b"\n")
            data = data[nl + 1:] if nl >= 0 else b""
            start += nl + 1 if nl >= 0 else 0
        recs, pos = [], 0
        for line in data.split(b"\n"):
            if line.strip():
                try:
                    recs.append((start + pos, json.loads(line)))
                except Exception:
                    pass
            pos += len(line) + 1
        return recs, {"file": path, "start": start, "earlier": True}, False, start > 0
    off = cur.get("off") if cur.get("file") == path else None
    reset = off is None or off > size
    if reset:
        off = max(0, size - TAIL_BYTES)
    with open(path, "rb") as f:
        f.seek(off)
        # At most DELTA_BYTES (1.3.0, from a code review: a cursor far behind a big log read the whole
        # gap into memory and into the phone). The cursor stops at the last whole line read.
        data = f.read(DELTA_BYTES)
    if not reset and len(data) == DELTA_BYTES and data.rfind(b"\n") < 0:
        # One line longer than a whole read (a huge tool output): step past it rather than stall on it.
        return [], {"file": path, "off": off + len(data)}, False, False
    more = False
    if reset and off > 0:
        more = True
        nl = data.find(b"\n")
        data = data[nl + 1:] if nl >= 0 else b""
        off += nl + 1 if nl >= 0 else 0
    end = data.rfind(b"\n")
    if end < 0:
        return [], {"file": path, "off": off}, reset, more
    recs = []
    pos = 0
    for line in data[: end + 1].split(b"\n")[:-1]:
        if line.strip():
            try:
                recs.append((off + pos, json.loads(line)))
            except Exception:
                pass
        pos += len(line) + 1
    ncur = {"file": path, "off": off + end + 1}
    if reset:
        ncur["start"] = off  # where this read began, for Load earlier messages
    return recs, ncur, reset, more


def newest(paths):
    paths = [p for p in paths if os.path.isfile(p)]
    return max(paths, key=mtime) if paths else None


PIN = {}  # set by main(): {"pin": file} or {"pin_sid": id, "db": path} to read a past session


def mtime(path):
    """A file's modification time; one removed while sorting counts as oldest (1.4.1, from a code review)."""
    try:
        return os.path.getmtime(path)
    except OSError:
        return 0


def pinned(default):
    """The pinned session's log when one was asked for (history view), otherwise the session the
    pane's terminal is in (2.2.0, [LIVE]), otherwise [default]."""
    p = PIN.get("pin")
    if p and os.path.isfile(p):
        return p
    p = LIVE.get("ref") if not LIVE.get("db") else None
    return p if p and os.path.isfile(p) else default


LIVE = {}  # set by main() (2.2.0): the session the pane's terminal is really in, from live_session()


def live_sid():
    """The live session's id in a SQLite store (OpenCode, Hermes), when it was found (2.2.0)."""
    return LIVE.get("sid") if LIVE.get("db") else None


SKIP_USER = ("<system-reminder>", "<environment_context>", "<user_instructions>", "<permissions", "# AGENTS.md",
             "<local-command-caveat>", "Caveat: ", "<task-notification>", "<turn_aborted>")


PASTED_TAG = re.compile(r"</?pasted_content\b[^>]*>")


def ts_of(r):
    """A record's time in epoch milliseconds (1.4.3: questions are placed in the chat by time), or None.
    Looks where the agents keep it: "timestamp" (Claude, Codex, Copilot, pi, omp, Grok's updates),
    "createdAt" (Vibe), "message.timestamp", "payload.timestamp", "data.meta.timestamp" (Kiro),
    "time.created" (OpenCode). ISO-8601 text or a number of seconds or milliseconds."""
    if not isinstance(r, dict):
        return None
    cands = [r.get("timestamp"), r.get("ts"), r.get("createdAt"), r.get("created_at"), r.get("time")]
    for sub in ("message", "payload", "data"):
        d = r.get(sub)
        if isinstance(d, dict):
            cands += [d.get("timestamp"), (d.get("meta") or {}).get("timestamp") if isinstance(d.get("meta"), dict) else None]
    for v in cands:
        if isinstance(v, dict):
            v = v.get("created")
        t = to_ms(v)
        if t:
            return t
    return None


def tz_minutes():
    """The computer's UTC offset now, in minutes (2.1.4): Grok draws its times in the computer's zone."""
    try:
        return int(time.localtime().tm_gmtoff // 60)
    except Exception:
        return 0


def to_ms(v):
    """Epoch milliseconds from ISO-8601 text or a number (seconds or milliseconds); None otherwise."""
    if isinstance(v, bool) or v is None:
        return None
    if isinstance(v, (int, float)):
        if v <= 0:
            return None
        return int(v * 1000) if v < 1e11 else int(v)
    if isinstance(v, str) and v[:4].isdigit():
        try:
            import datetime
            t = v.strip().replace("Z", "+00:00")
            d = datetime.datetime.fromisoformat(t)
            if d.tzinfo is None:
                d = d.replace(tzinfo=datetime.timezone.utc)
            return int(d.timestamp() * 1000)
        except Exception:
            try:
                return to_ms(float(v))
            except Exception:
                return None
    return None


def stamped(recs, items, key=None):
    """Yields each record; once its body has run, the items it added carry its time as "ts" (1.4.3)."""
    for rec in recs:
        n = len(items)
        yield rec
        t = ts_of(key(rec) if key else rec[1])
        if t:
            for it in items[n:]:
                it.setdefault("ts", t)


# 2.2.33: a "!" command that Claude Code moved to the background, by itself or with Ctrl+B. What the command printed
# until then stands before it.
BASH_MOVED = re.compile(r"^Command (?:did not complete within its \S+ timeout and was moved to the background \(ID: "
                        r"|was manually backgrounded by user with ID: )([\w-]+)", re.M)


# 2.2.33: the one-time code in an approval queue's answer line.
QUEUE_CODE = re.compile(r"(\sanswer\s+)[0-9]{3}\s?[0-9]{3}\b")


def user_items(key, text, out, via=None):
    # A pasted block arrives wrapped in <pasted_content id="..."> tags; show only what was pasted.
    text = PASTED_TAG.sub("", text or "").strip()
    # Grok logs what you typed as "<user_query>\n...\n</user_query>" (sometimes after other context).
    # Show, and match against what the phone sent, only the query itself (HerdrDroid 1.2.6: before,
    # every message to Grok looked undelivered and was offered for resending).
    q = re.search(r"<user_query>\s*(.*?)\s*</user_query>", text, re.S)
    if q:
        text = q.group(1).strip()
    if not text:
        return
    m = re.match(r"<command-name>(.*?)</command-name>", text, re.S)
    if m:
        args = re.search(r"<command-args>(.*?)</command-args>", text, re.S)
        out.append({"k": key, "t": "note", "text": (m.group(1).strip() + " " + (args.group(1).strip() if args else "")).strip()})
        return
    if text.startswith("<local-command-stdout>"):
        body = re.sub(r"</?local-command-stdout>", "", text).strip()
        if body:
            out.append({"k": key, "t": "note", "text": first_line(body, 200)})
        return
    # A shell command typed with "!" (Claude Code's bash mode): shown as you typed it, and its
    # output as a note.
    m = re.match(r"<bash-input>(.*?)</bash-input>", text, re.S)
    if m:
        out.append({"k": key, "t": "user", "text": "! " + QUEUE_CODE.sub(r"\1***", m.group(1).strip())})
        return
    # The same in Codex, which keeps the command and what it printed in one record.
    m = re.match(r"<user_shell_command>\s*<command>\s*(.*?)\s*</command>\s*<result>(.*?)</result>", text, re.S)
    if m:
        out.append({"k": key, "t": "user", "text": "! " + QUEUE_CODE.sub(r"\1***", m.group(1))})
        body = m.group(2).partition("Output:")[2].strip()
        out.append({"k": key + "o", "t": "note", "text": first_line(body, 200) if body else "(no output)"})
        return
    if text.startswith("<bash-stdout>") or text.startswith("<bash-stderr>"):
        body = (re.sub(r"</?bash-std(out|err)>", "\n", text)).strip()
        moved = BASH_MOVED.search(body)
        if moved:
            shown = first_line(body[:moved.start()].strip(), 200)
            out.append({"k": key, "t": "note", "text": "Moved to the background (ID %s) and still running.%s"
                        % (moved.group(1), " First output: " + shown if shown else "")})
            return
        out.append({"k": key, "t": "note", "text": first_line(body, 200) if body else "(no output)"})
        return
    if text.startswith("[Request interrupted"):
        out.append({"k": key, "t": "note", "text": "Interrupted"})
        return
    if text.startswith(SKIP_USER):
        return
    item = {"k": key, "t": "user", "text": text}
    if via:
        item["via"] = via
    out.append(item)


def background_ends(key, text, waiting, out):
    """2.2.33: the end of each "!" command in [waiting] (the IDs moved to the background), said once."""
    if not waiting or not (text or "").lstrip().startswith("<task-notification>"):
        return
    ends = {}
    task_notes(text, ends)
    for n, (tid, (status, code)) in enumerate(ends.items()):
        if tid not in waiting:
            continue
        waiting.remove(tid)
        how = "failed with exit code %d" % code if code else "finished" if status == "completed" \
            else "failed" if status == "failed" else "was stopped"
        out.append({"k": "%s.b%d" % (key, n), "t": "note", "text": "Background command (ID %s) %s." % (tid, how)})


def claude_user_text(key, text, waiting, out, via=None):
    """A user text of Claude's log, wherever it stands; it may move a "!" command to the background or end one ([waiting])."""
    text = text if isinstance(text, str) else ""
    user_items(key, text, out, via=via)
    moved = BASH_MOVED.search(text.replace("<bash-stdout>", "\n")) if text.startswith("<bash-stdout>") else None
    if moved:
        waiting.append(moved.group(1))
    background_ends(key, text, waiting, out)


def is_subagent_log(path):
    """A Claude subagent's log: .../.claude/projects/<project>/<session>/subagents/agent-<id>.jsonl."""
    parts = os.path.realpath(path).split(os.sep)
    return (len(parts) > 5 and parts[-2] == "subagents" and parts[-1].startswith("agent-") and parts[-1].endswith(".jsonl")
            and parts[-5] == "projects" and parts[-6] == ".claude")


def pending_claude_ask(path):
    """Read backwards on the host. Only the latest unanswered question crosses the link."""
    answered = set()
    with open(path, "rb") as f:
        size = end = f.seek(0, 2)
        limit = max(0, end - FIND_PAGES * TAIL_BYTES)
        partial = b""
        while end > limit:
            start = max(limit, end - 256 * 1024)
            f.seek(start)
            lines = (f.read(end - start) + partial).split(b"\n")
            if end == size and lines[-1]:
                return []  # The last write is incomplete. Retry on the next screen read.
            partial = lines.pop(0) if start else b""
            end = start
            for line in reversed(lines):
                if b'"AskUserQuestion"' not in line and b'"tool_result"' not in line:
                    continue
                r = json.loads(line)
                if r.get("isSidechain") or r.get("isMeta"):
                    continue
                content = (r.get("message") or {}).get("content")
                if not isinstance(content, list):
                    continue
                for block in reversed(content):
                    if not isinstance(block, dict):
                        continue
                    if r.get("type") == "user" and block.get("type") == "tool_result":
                        answered.add(block.get("tool_use_id"))
                    if (r.get("type") == "assistant" and block.get("type") == "tool_use"
                            and block.get("name") == "AskUserQuestion"):
                        key = block.get("id")
                        if not key or key in answered:
                            return []
                        return [tool_item(key, key, "AskUserQuestion", block.get("input"))]
    return []


def claude(cwd, cur):
    if cur.get("askOnly"):
        # An overlay may hide every option. Never guess from the newest file in the folder.
        path = LIVE.get("ref")
        return {"items": pending_claude_ask(path)} if path and not is_subagent_log(path) else None
    slug = re.sub(r"[^A-Za-z0-9]", "-", cwd)
    path = pinned(newest(glob.glob(os.path.join(HOME, ".claude", "projects", slug, "*.jsonl"))))
    if not path:
        return None
    recs, ncur, reset, more = read_jsonl(path, cur)
    items, title = [], None
    # 2.2.15: a subagent's own log (opened from the Work screen) is all sidechain records; only a main
    # session's log skips them. Before, a subagent's transcript read as empty.
    sub = is_subagent_log(path)
    # 2.2.33: "!" commands still running in the background, by ID. They ride in the cursor, since one can end hours later.
    kept = [] if reset or not isinstance(cur.get("bg"), list) else cur["bg"]
    waiting = [i for i in kept if isinstance(i, str)] if cur.get("file") == path else []
    for off, r in stamped(recs, items):
        if r.get("type") == "custom-title":
            title = r.get("customTitle") or title
            continue
        if (r.get("isSidechain") and not sub) or r.get("isMeta"):
            continue
        t = r.get("type")
        # A message sent while Claude was working (steering, or queued behind its turn) is not a
        # user record: Claude logs it as a queued_command attachment when it takes it in.
        att = r.get("attachment") if isinstance(r.get("attachment"), dict) else None
        if t == "attachment" and att and att.get("type") == "queued_command":
            claude_user_text("q%d" % off, att.get("prompt") if isinstance(att.get("prompt"), str) else text_of(att.get("prompt")), waiting, items, via="while working")
            continue
        m = r.get("message") if isinstance(r.get("message"), dict) else {}
        c = m.get("content")
        if t == "user":
            if isinstance(c, str):
                claude_user_text("c%d" % off, c, waiting, items)
            elif isinstance(c, list):
                for i, b in enumerate(c):
                    if not isinstance(b, dict):
                        continue
                    if b.get("type") == "tool_result":
                        said = text_of(b.get("content"))
                        # A command that ended well has no status in the text. One moved to the background has not ended.
                        ended = b.get("is_error") is False and not re.match(r"Command (running in|did not|was manually)", said)
                        items.append(result_item("c%d.%d" % (off, i), b.get("tool_use_id"), said, b.get("is_error"), 0 if ended else None))
                        if isinstance(b.get("content"), list):
                            for j, x in enumerate(b["content"]):
                                im = image_item("c%d.%d.%d" % (off, i, j), path, off, [i, j], x)
                                if im:
                                    items.append(im)
                    elif b.get("type") == "text":
                        claude_user_text("c%d.%d" % (off, i), b.get("text"), waiting, items)
                    elif b.get("type") == "image":
                        im = image_item("c%d.%d" % (off, i), path, off, [i], b)
                        if im:
                            im["user"] = True
                            items.append(im)
        elif t == "assistant" and isinstance(c, list):
            for i, b in enumerate(c):
                if not isinstance(b, dict):
                    continue
                k = "c%d.%d" % (off, i)
                if b.get("type") == "text" and b.get("text", "").strip():
                    it = {"k": k, "t": "text", "text": b["text"]}
                    # 2.3.0: a notice that starts the next turn is not shown, so the end of this one is said here.
                    if not sub and m.get("stop_reason") == "end_turn":
                        it["ends"] = True
                    items.append(it)
                elif b.get("type") == "thinking":
                    items.append({"k": k, "t": "think", "text": b.get("thinking") or "", "ms": r.get("thinkingDurationMs")})
                elif b.get("type") == "tool_use":
                    items.append(tool_item(k, b.get("id"), b.get("name"), b.get("input")))
        elif t == "system" and r.get("subtype") == "compact_boundary":
            items.append({"k": "c%d" % off, "t": "note", "text": "Conversation compacted"})
    if sub:
        # 2.2.15: a subagent's transcript is masked for secret-looking tokens before it leaves the computer,
        # structured edits included (an apply_patch body, a Write's content, an Edit's old and new text).
        for it in items:
            redact_item(it)
        if isinstance(title, str):
            title = redact_text(title)
    if waiting:
        ncur["bg"] = waiting[-20:]
    return {"cur": ncur, "reset": reset, "more": more, "items": items, "title": title}


def codex(cwd, cur):
    files = glob.glob(os.path.join(HOME, ".codex", "sessions", "*", "*", "*", "*.jsonl"))
    files.sort(key=mtime, reverse=True)
    path = None
    if cur.get("file") in files[:40]:
        files = [cur["file"]] + [f for f in files[:40] if f != cur["file"]]
    for f in files[:40]:
        try:
            with open(f, "rb") as fh:
                head = json.loads(fh.readline() or b"{}")
            if (head.get("payload") or {}).get("cwd") == cwd:
                path = f
                break
        except Exception:
            continue
    if path is None or (cur.get("file") and cur["file"] != path and mtime(cur["file"]) > mtime(path)):
        path = path or cur.get("file")
    path = pinned(path)
    if not path:
        return None
    recs, ncur, reset, more = read_jsonl(path, cur)
    items = []
    for off, r in stamped(recs, items):
        k = "x%d" % off
        if r.get("type") == "event_msg":
            # 2.2.32: a message Codex sends you while it goes on working is logged only as this event.
            it = (r.get("payload") or {}).get("item")
            if isinstance(it, dict) and it.get("type") == "AgentMessage" and it.get("delivery") == "async":
                txt = text_of(it.get("content"))
                if txt.strip():
                    items.append({"k": k, "t": "text", "text": txt})
        if r.get("type") != "response_item":
            continue
        p = r.get("payload") or {}
        pt = p.get("type")
        if pt == "message":
            role = p.get("role")
            txt = text_of(p.get("content"))
            if role == "user":
                user_items(k, txt, items)
                for i, b in enumerate(p.get("content") or []):
                    im = image_item("%s.%d" % (k, i), path, off, [i], b)
                    if im:
                        im["user"] = True
                        items.append(im)
            elif role == "assistant" and txt.strip():
                items.append({"k": k, "t": "text", "text": txt})
        elif pt == "reasoning":
            summ = text_of(p.get("summary"))
            if summ.strip():
                items.append({"k": k, "t": "think", "text": summ})
        elif pt in ("function_call", "custom_tool_call", "local_shell_call"):
            args = p.get("arguments") if pt == "function_call" else (p.get("input") if pt == "custom_tool_call" else p.get("action"))
            items.append(tool_item(k, p.get("call_id") or p.get("id"), p.get("name") or "shell", args))
        elif pt in ("function_call_output", "custom_tool_call_output", "local_shell_call_output"):
            o = p.get("output")
            err, code = False, None
            if isinstance(o, str):
                try:
                    j = json.loads(o)
                    if isinstance(j, dict):
                        code = (j.get("metadata") or {}).get("exit_code")
                        err = (code or 0) != 0
                        o = j.get("output", o)
                except Exception:
                    pass
            items.append(result_item(k, p.get("call_id"), text_of(o), err, code))
    return {"cur": ncur, "reset": reset, "more": more, "items": items, "title": None}


def pi(cwd, cur, root=(".pi", "agent")):
    """pi, and Oh My Pi (root ~/.omp/agent), which keeps pi's session format.

    pi names a session folder "--home-user-projects-pi--". Oh My Pi names a folder inside the home
    directory relative to it ("-agents-omp" for ~/agents/omp) and others the pi way.
    """
    names = pi_folder_names(cwd)
    files = []
    for d in names:
        files += glob.glob(os.path.join(HOME, *root, "sessions", d, "*.jsonl"))
    new = LIVE.get("unwritten")
    if new and files:
        # The log comes with the first reply. The newest in the folder until then may be another pane's.
        return {"cur": {"unwritten": new}, "reset": cur.get("unwritten") != new, "more": False, "items": [], "title": None}
    path = pinned(newest(files))
    if not path:
        return None
    recs, ncur, reset, more = read_jsonl(path, cur)
    items = []
    for off, r in stamped(recs, items):
        if r.get("type") != "message":
            continue
        m = r.get("message") or {}
        role = m.get("role")
        c = m.get("content")
        if role == "user":
            user_items("p%d" % off, text_of(c), items)
            for i, b in enumerate(c if isinstance(c, list) else []):
                im = image_item("p%d.%d" % (off, i), path, off, [i], b)
                if im:
                    im["user"] = True
                    items.append(im)
        elif role == "assistant" and isinstance(c, list):
            for i, b in enumerate(c):
                if not isinstance(b, dict):
                    continue
                k = "p%d.%d" % (off, i)
                if b.get("type") == "text" and (b.get("text") or "").strip():
                    items.append({"k": k, "t": "text", "text": b["text"]})
                elif b.get("type") == "thinking" and (b.get("thinking") or "").strip():
                    items.append({"k": k, "t": "think", "text": b["thinking"]})
                elif b.get("type") == "toolCall":
                    items.append(tool_item(k, b.get("id"), b.get("name"), b.get("arguments")))
        elif role == "toolResult":
            items.append(result_item("p%d" % off, m.get("toolCallId"), text_of(c), m.get("isError")))
            for i, b in enumerate(c if isinstance(c, list) else []):
                im = image_item("p%d.%d" % (off, i), path, off, [i], b)
                if im:
                    items.append(im)
    return {"cur": ncur, "reset": reset, "more": more, "items": items, "title": None}


GROK_UPDATES_BULK = 256 * 1024 * 1024  # how much of Grok's updates.jsonl a read from the start looks through (2.1.4)
GROK_UPDATES_LIVE = 8 * 1024 * 1024    # and a read that only adds the newest messages


def tnorm(s):
    """A message's text for matching it across Grok's files (2.1.4): no spaces or Markdown marks, 48 characters."""
    return re.sub(r"[\s`*_#>~\[\]()|\\-]", "", s or "")[:48]


def grok_prompt_times(sdir):
    """Grok's rewind points (2.1.4): the time each prompt was sent, by its prompt_index, in epoch ms."""
    out = {}
    try:
        with open(os.path.join(sdir, "rewind_points.jsonl"), "rb") as fh:
            for line in fh:
                try:
                    r = json.loads(line)
                except Exception:
                    continue
                if isinstance(r, dict) and isinstance(r.get("prompt_index"), int):
                    t = to_ms(r.get("created_at"))
                    if t:
                        out[r["prompt_index"]] = t
    except OSError:
        pass
    return out


def grok_updates(sdir, limit):
    """What Grok streamed to its screen, from the last [limit] bytes of updates.jsonl (2.1.4): each tool
    call's time by its id, and each message (one run of user, reply or thought chunks) as
    (epoch ms, normalized text) in order, by kind. Lines are filtered as bytes first: the file runs to
    tens of megabytes and most of it is tool output."""
    tools, msgs = {}, {"user": [], "text": [], "think": []}
    kinds = {"user_message_chunk": "user", "agent_message_chunk": "text", "agent_thought_chunk": "think"}
    path = os.path.join(sdir, "updates.jsonl")
    try:
        size = os.path.getsize(path)
        with open(path, "rb") as fh:
            start = max(0, size - limit)
            fh.seek(start)
            if start:
                fh.readline()
            run = None
            for line in fh:
                if b'_chunk"' not in line and b'"tool_call"' not in line:
                    run = None
                    continue
                try:
                    r = json.loads(line)
                    params = r.get("params") or {}
                    u = params.get("update") or {}
                except Exception:
                    run = None
                    continue
                meta = params.get("_meta") if isinstance(params.get("_meta"), dict) else {}
                t = to_ms(meta.get("agentTimestampMs")) or (int(r["timestamp_us"] // 1000) if isinstance(r.get("timestamp_us"), int) else None) or to_ms(r.get("timestamp"))
                su = u.get("sessionUpdate")
                if su == "tool_call":
                    run = None
                    if t and u.get("toolCallId"):
                        tools.setdefault(u["toolCallId"], t)
                    continue
                kind = kinds.get(su)
                if not kind or not t:
                    run = None
                    continue
                c = u.get("content")
                txt = c.get("text", "") if isinstance(c, dict) else (c if isinstance(c, str) else "")
                if run is not None and run[0] == kind:
                    run[1][1] += txt
                else:
                    run = (kind, [t, txt])
                    msgs[kind].append(run[1])
    except OSError:
        pass
    return tools, {k: [(m[0], tnorm(m[1])) for m in v] for k, v in msgs.items()}


def grok_stamp(sdir, items, bulk):
    """Gives Grok's items the time Grok showed them (2.1.4, Bill: "grok isn't showing timestamps"): its
    chat history has none, but updates.jsonl has every tool call (by id) and every message as it was
    streamed. Matched from the newest back, each message no later than the item below it, so a short
    reply such as "done" takes its own turn's time and not an older one's."""
    def missing():
        return any("at" not in it and it.get("t") in ("user", "text", "think", "tool") for it in items)
    if not missing():
        return
    # A read that adds the newest messages looks at the end of the file first, and further back only
    # when that didn't cover them (the app was away while Grok worked).
    for limit_bytes in ([GROK_UPDATES_BULK] if bulk else [GROK_UPDATES_LIVE, GROK_UPDATES_BULK]):
        grok_match(sdir, items, limit_bytes)
        if not missing():
            break
    grok_same_record(items)


def grok_match(sdir, items, limit_bytes):
    tools, msgs = grok_updates(sdir, limit_bytes)
    if tools or any(msgs.values()):
        ptr = {k: len(v) for k, v in msgs.items()}
        limit = float("inf")
        for it in reversed(items):
            kind = it.get("t")
            if kind == "tool" and "at" not in it:
                t = tools.get(it.get("id"))
                if t:
                    it["at"] = t
            if "at" in it:
                limit = min(limit, it["at"])
                continue
            if kind not in msgs:
                continue
            n = tnorm(it.get("text"))
            if len(n) < 2:
                continue
            lst = msgs[kind]
            i = ptr[kind] - 1
            while i >= 0:
                t, m = lst[i]
                if t <= limit + 1000 and m and (m.startswith(n[:24]) or n.startswith(m[:24])):
                    break
                i -= 1
            if i >= 0:
                it["at"] = lst[i][0]
                ptr[kind] = i
                limit = min(limit, lst[i][0])


def grok_same_record(items):
    """An item with no time of its own takes the time of another part of the same record (an image
    sent with a prompt, a reply's tool call)."""
    rec_at = {}
    for it in items:
        if "at" in it:
            rec_at.setdefault(str(it.get("k", "")).split(".")[0], it["at"])
    for it in items:
        if "at" not in it:
            t = rec_at.get(str(it.get("k", "")).split(".")[0])
            if t:
                it["at"] = t


def grok(cwd, cur):
    d = os.path.join(HOME, ".grok", "sessions", urllib.parse.quote(cwd, safe=""))
    path = pinned(newest(glob.glob(os.path.join(d, "*", "chat_history.jsonl"))))
    if not path:
        return None
    recs, ncur, reset, more = read_jsonl(path, cur)
    items = []
    sdir = os.path.dirname(path)
    prompts = grok_prompt_times(sdir) if any(isinstance(r.get("prompt_index"), int) for _, r in recs) else {}
    for off, r in stamped(recs, items):
        t = r.get("type")
        k = "g%d" % off
        if t == "user" and not r.get("synthetic_reason"):
            n = len(items)
            user_items(k, text_of(r.get("content")), items)
            if prompts.get(r.get("prompt_index")):
                for it in items[n:]:
                    it["at"] = prompts[r["prompt_index"]]
            for i, b in enumerate(r.get("content") if isinstance(r.get("content"), list) else []):
                im = image_item("%s.%d" % (k, i), path, off, [i], b)
                if im:
                    im["user"] = True
                    items.append(im)
        elif t == "assistant":
            txt = text_of(r.get("content"))
            if txt.strip():
                items.append({"k": k, "t": "text", "text": txt})
            for i, tc in enumerate(r.get("tool_calls") or []):
                items.append(tool_item("%s.%d" % (k, i), tc.get("id"), tc.get("name"), tc.get("arguments")))
        elif t == "tool_result":
            items.append(result_item(k, r.get("tool_call_id"), text_of(r.get("content"))))
        elif t == "reasoning":
            summ = text_of(r.get("summary"))
            if summ.strip():
                items.append({"k": k, "t": "think", "text": summ})
    if items:
        grok_stamp(sdir, items, bulk=reset or ncur.get("earlier") is True)
    return {"cur": ncur, "reset": reset, "more": more, "items": items, "title": None}


def copilot(cwd, cur):
    # Newest first, stopping at the first session for this folder (1.4.0, from a code review: every
    # read, follow ticks included, opened the first line of every events.jsonl there was).
    best = None
    files = glob.glob(os.path.join(HOME, ".copilot", "session-state", "*", "events.jsonl"))
    for f in sorted(files, key=mtime, reverse=True):
        try:
            with open(f, "rb") as fh:
                head = json.loads(fh.readline() or b"{}")
            if ((head.get("data") or {}).get("context") or {}).get("cwd") == cwd:
                best = f
                break
        except Exception:
            continue
    best = pinned(best)
    if not best:
        return None
    recs, ncur, reset, more = read_jsonl(best, cur)
    items = []
    for off, r in stamped(recs, items):
        t = r.get("type") or ""
        d = r.get("data") or {}
        k = "o%d" % off
        if t == "user.message":
            user_items(k, text_of(d.get("content") or d.get("text")), items)
        elif t == "assistant.message":
            txt = text_of(d.get("content") or d.get("text"))
            if txt.strip():
                items.append({"k": k, "t": "text", "text": txt})
            for i, tr in enumerate(d.get("toolRequests") or []):
                items.append(tool_item("%s.%d" % (k, i), tr.get("toolCallId"), tr.get("name"), tr.get("arguments")))
        elif t in ("assistant.reasoning", "assistant.thinking"):
            txt = text_of(d.get("content") or d.get("text"))
            if txt.strip():
                items.append({"k": k, "t": "think", "text": txt})
        elif t == "tool.execution_start" and d.get("toolCallId"):
            items.append(tool_item(k, d.get("toolCallId"), d.get("toolName") or d.get("name"), d.get("arguments")))
        elif t == "tool.execution_complete":
            res = d.get("result")
            items.append(result_item(k, d.get("toolCallId"), text_of(res), d.get("success") is False))
    # No messages in the window read (1.4.0, from a code review): still return the cursor, so the
    # next read goes on from here instead of reading the same tail again.
    return {"cur": ncur, "reset": reset, "more": more, "items": items, "title": None}


# ---- SQLite logs ---------------------------------------------------------------------------------

def ro(path):
    return sqlite3.connect("file:%s?mode=ro" % urllib.parse.quote(path), uri=True, timeout=3)


def has_column(c, name):
    """True when the sessions table has [name]. Older Hermes databases omit archived."""
    return any(row[1] == name for row in c.execute("pragma table_info('sessions')"))


def archived_sql(c):
    """The archived predicate, or nothing when that column is not there."""
    return " and coalesce(archived, 0) = 0" if has_column(c, "archived") else ""


def opencode(cwd, cur):
    dbs = [os.path.join(HOME, ".local", "share", "opencode", "opencode.db")]
    dbs += glob.glob(os.path.join(HOME, ".local", "*", "data", "opencode", "opencode.db"))
    best = None
    for db in dbs:
        if not os.path.isfile(db):
            continue
        try:
            c = ro(db)
            row = c.execute(
                "select id, title, time_updated from session_v2 where directory = ? and parent_id is null "
                "and time_archived is null order by time_updated desc limit 1", (cwd,)).fetchone()
            c.close()
        except Exception:
            continue
        if row and (best is None or row[2] > best[3]):
            best = (db, row[0], row[1], row[2])
    if PIN.get("pin_sid") and PIN.get("db"):
        best = (PIN["db"], PIN["pin_sid"], None, 0)
    elif live_sid() and os.path.isfile(LIVE["db"]):
        best = (LIVE["db"], live_sid(), None, 0)
    if not best:
        return None
    db, sid, title, _ = best
    reset = cur.get("db") != db or cur.get("sid") != sid
    c = ro(db)
    more = False
    if reset:
        top = c.execute("select max(seq) from session_message where session_id = ?", (sid,)).fetchone()[0] or 0
        start = max(0, top - FIRST_ROWS)
        more = start > 0
    else:
        start = cur.get("seq", 0)
    rows = c.execute("select id, type, seq, data, time_created from session_message where session_id = ? and seq >= ? order by seq",
                     (sid, start)).fetchall()
    blobs = {}
    try:
        for mid, h, mime, size in c.execute(
                "select r.message_id, r.hash, b.mime, b.bytes from blob_ref r join blob b on b.hash = r.hash "
                "where r.session_id = ? order by r.seq", (sid,)):
            blobs.setdefault(mid, []).append((h, mime, size))
    except Exception:
        pass
    # 2.2.13 (Bill: OpenCode's question "doesn't render in chat view"): OpenCode 2.4.3 keeps an assistant
    # message's text, reasoning and tool calls (the question tool among them) as rows of session_part, in
    # order, and leaves the message's own "content" empty. Read them for the messages read here.
    parts = {}
    try:
        ids = [r[0] for r in rows if r[1] == "assistant"]
        for i in range(0, len(ids), 500):
            chunk = ids[i:i + 500]
            for mid, part in c.execute(
                    "select message_id, data from session_part where session_id = ? and message_id in (%s) "
                    "order by message_id, ordinal" % ",".join("?" * len(chunk)), [sid] + chunk):
                try:
                    parts.setdefault(mid, []).append(json.loads(part))
                except Exception:
                    pass
    except Exception:
        pass
    c.close()
    items = []
    last = start
    for mid, typ, seq, data, created in stamped(rows, items, key=lambda row: {"time": row[4]}):
        last = max(last, seq)
        try:
            d = json.loads(data)
        except Exception:
            continue
        if typ == "user":
            user_items("oc%s" % mid, d.get("text") or text_of(d.get("content")), items)
            for i, f in enumerate(d.get("files") or []):
                fp = f.get("path") or f.get("filename") if isinstance(f, dict) else f
                if isinstance(fp, str) and fp.startswith("/"):
                    items.append({"k": "oc%s.f%d" % (mid, i), "t": "image", "path": fp,
                                  "mime": (f.get("mime") if isinstance(f, dict) else None) or "application/octet-stream",
                                  "name": os.path.basename(fp), "user": True})
        elif typ == "assistant":
            for i, b in enumerate(d.get("content") or parts.get(mid) or []):
                k = "oc%s.%d" % (mid, i)
                bt = b.get("type")
                if bt == "text" and (b.get("text") or "").strip():
                    items.append({"k": k, "t": "text", "text": b["text"]})
                elif bt == "reasoning" and (b.get("text") or "").strip():
                    items.append({"k": k, "t": "think", "text": b["text"]})
                elif bt == "tool":
                    st = b.get("state") or {}
                    status = st.get("status")
                    out = text_of(st.get("content")) if st.get("content") is not None else None
                    err = status == "error" or bool(st.get("error"))
                    if err and out is None:
                        out = text_of(st.get("error"))
                    items.append(tool_item(k, b.get("id"), b.get("name"), st.get("input"),
                                           out if status in ("completed", "error") or out else None, err,
                                           "run" if status in (None, "pending", "running") else "ok"))
        for h, mime, size in blobs.get(mid, []):
            items.append({"k": "ob%s" % h, "t": "image", "src": {"db": db, "hash": h}, "mime": mime or "application/octet-stream",
                          "kb": int(size or 0) // 1024, "user": typ == "user"})
    # The last message is re-read every poll: OpenCode updates a streaming reply in place.
    return {"cur": {"db": db, "sid": sid, "seq": last}, "reset": reset, "more": more, "items": items, "title": title}


def hermes(cwd, cur):
    db = os.path.join(HOME, ".hermes", "state.db")
    if not os.path.isfile(db):
        return None
    c = ro(db)
    # The pane's own conversation: one started in its folder first. A session with no folder (Hermes's
    # "Bot Chat", or one from its app) is taken only when none was started there, so the pane never
    # shows another conversation just because that one was busier lately.
    row = c.execute(
        "select id, title from sessions where source in ('cli', 'tui', 'local')" + archived_sql(c) +
        " and coalesce(hidden, 0) = 0 and (cwd = ? or cwd is null) "
        "order by (cwd = ?) desc, coalesce(last_activity_at, started_at) desc limit 1", (cwd, cwd)).fetchone()
    if PIN.get("pin_sid"):
        row = (PIN["pin_sid"], None)
    elif live_sid():
        row = (live_sid(), None)
    if not row:
        c.close()
        return None
    sid, title = row
    reset = cur.get("sid") != sid
    more = False
    if reset:
        top = c.execute("select max(id) from messages where session_id = ?", (sid,)).fetchone()[0] or 0
        ids = c.execute("select id from messages where session_id = ? order by id desc limit 1 offset ?",
                        (sid, FIRST_ROWS)).fetchone()
        start = ids[0] if ids else 0
        more = ids is not None
    else:
        start = cur.get("id", 0)
    rows = c.execute(
        "select id, role, content, tool_calls, tool_call_id, reasoning, display_kind, timestamp from messages "
        "where session_id = ? and id >= ? and coalesce(active, 1) = 1 order by id", (sid, start)).fetchall()
    c.close()
    items = []
    last = start
    for mid, role, content, tool_calls, tool_call_id, reasoning, display_kind, when in stamped(rows, items, key=lambda row: {"timestamp": row[7]}):
        last = max(last, mid)
        if display_kind == "hidden":
            continue
        k = "h%d" % mid
        if role == "user":
            user_items(k, text_of(content), items)
        elif role == "assistant":
            if reasoning and str(reasoning).strip():
                items.append({"k": k + "r", "t": "think", "text": str(reasoning)})
            txt = text_of(content)
            if txt.strip():
                items.append({"k": k, "t": "text", "text": txt})
            try:
                calls = json.loads(tool_calls) if tool_calls else []
            except Exception:
                calls = []
            for i, tc in enumerate(calls or []):
                fn = tc.get("function") or {}
                items.append(tool_item("%s.%d" % (k, i), tc.get("id"), fn.get("name") or tc.get("name"),
                                       fn.get("arguments") or tc.get("arguments")))
        elif role == "tool":
            items.append(result_item(k, tool_call_id, text_of(content)))
    return {"cur": {"sid": sid, "id": last}, "reset": reset, "more": more, "items": items, "title": title}


def vibe_sessions(cwd):
    """Mistral Vibe's sessions started in [cwd], newest first, as their meta.json paths."""
    out = []
    for meta in glob.glob(os.path.join(HOME, ".vibe", "logs", "session", "unified", "*", "meta.json")):
        try:
            with open(meta) as fh:
                m = json.load(fh)
        except Exception:
            continue
        if (m.get("environment") or {}).get("working_directory") == cwd or m.get("origin_directory") == cwd:
            out.append(meta)
    return sorted(out, key=mtime, reverse=True)


def vibe_entries(meta):
    """The conversation Vibe shows for one session: the projection named by its current snapshot
    (CURRENT -> generations/<n>/manifest.json -> projection_state chunks). Returns (generation, entries)."""
    d = os.path.dirname(meta)
    with open(os.path.join(d, "CURRENT")) as fh:
        gen = json.load(fh)["generation"]
    with open(os.path.join(d, "generations", gen, "manifest.json")) as fh:
        man = json.load(fh)
    entries = []
    for c in (man.get("projection_state") or {}).get("chunks") or []:
        with open(os.path.join(d, "chunks", c + ".json")) as fh:
            part = json.load(fh)
        if isinstance(part, list):
            entries.extend(part)
    return gen, entries


def vibe_items(entries, start):
    items = []
    for e in stamped(entries[start:], items, key=lambda e: e):
        k = "v" + str(e.get("id"))
        t = e.get("type")
        if t == "message" and e.get("role") == "user":
            user_items(k, text_of(e.get("content")), items)
        elif t == "message" and e.get("role") == "assistant":
            txt = text_of(e.get("content"))
            if txt.strip():
                items.append({"k": k, "t": "text", "text": txt})
        elif t == "reasoning":
            if str(e.get("text") or "").strip():
                items.append({"k": k, "t": "think", "text": str(e["text"])})
        elif t == "effect" and (e.get("detail") or {}).get("kind") == "tool":
            det, st = e.get("detail") or {}, e.get("state") or {}
            res = (st.get("output") or {})
            sc = res.get("structured_content") if isinstance(res.get("structured_content"), dict) else {}
            out = None
            if st.get("status") == "completed":
                out = sc.get("stdout") if "stdout" in sc else (st.get("outputText") or text_of(res.get("content")) or "")
                if sc.get("stderr"):
                    out = (out or "") + ("\n" if out else "") + sc["stderr"]
            err = res.get("type") not in (None, "success") or (sc.get("returncode") not in (None, 0))
            items.append(tool_item(k, e.get("id"), det.get("toolName"), det.get("input"), out=out, err=err))
    return items


def vibe_gen(meta):
    """The snapshot generation without reading any chunk: one small CURRENT file."""
    with open(os.path.join(os.path.dirname(meta), "CURRENT")) as fh:
        return json.load(fh)["generation"]


def vibe(cwd, cur):
    sessions = vibe_sessions(cwd)
    meta = pinned(sessions[0] if sessions else None)
    if not meta:
        return None
    reset = cur.get("file") != meta
    if not reset:
        try:
            gen = vibe_gen(meta)
        except Exception:
            return None
        if cur.get("gen") == gen:
            return {"cur": cur, "reset": False, "more": False, "items": [], "title": None}
    try:
        gen, entries = vibe_entries(meta)
    except Exception:
        return None
    if not reset and cur.get("gen") == gen:
        return {"cur": cur, "reset": False, "more": False, "items": [], "title": None}
    start = 0 if reset else min(cur.get("n", 0), len(entries))
    more = False
    if reset and len(entries) > FIRST_ROWS:
        start, more = len(entries) - FIRST_ROWS, True
    # A snapshot can rewrite earlier entries (a tool finishing); re-send from the first one that changed.
    if not reset and start and cur.get("last") and (start > len(entries) or str(entries[start - 1].get("id")) != cur["last"]):
        start = 0
        reset = True
    items = vibe_items(entries, start)
    last = str(entries[-1].get("id")) if entries else None
    return {"cur": {"file": meta, "gen": gen, "n": len(entries), "last": last}, "reset": reset, "more": more,
            "items": items, "title": None}


def omp(cwd, cur):
    return pi(cwd, cur, root=(".omp", "agent"))


def kiro_text(content):
    """A Kiro tool result's text: its content is a string, or a list of {"kind", "data"} blocks whose
    text blocks hold the text in "data" (1.4.1, from a code review); other shapes as text_of reads them."""
    if isinstance(content, list) and any(isinstance(b, dict) and "kind" in b for b in content):
        parts = []
        for b in content:
            if isinstance(b, dict) and b.get("kind") == "text" and isinstance(b.get("data"), str):
                parts.append(b["data"])
            elif isinstance(b, dict) and b.get("kind") == "json":
                parts.append(json.dumps(b.get("data"), ensure_ascii=False))
        return "\n".join(parts)
    return text_of(content)


def kiro(cwd, cur):
    """Kiro CLI (1.4.1): ~/.kiro/sessions/cli/<id>.json names the session's folder; <id>.jsonl holds
    its records, each {"version", "kind", "data": {"message_id", "content": [...], ...}}: kind Prompt
    (your message, content of kind "text"), AssistantMessage (content of kind "text", "thinking"
    {"text"} or "toolUse" {"toolUseId", "name", "input"}) and ToolResults (content of kind
    "toolResult" {"toolUseId", "content", "status"})."""
    d = os.path.join(HOME, ".kiro", "sessions", "cli")
    best = None
    # The session whose log was written last (1.4.1, from a code review: sorting by the .json
    # switched a pane to another session in the same folder whose .json happened to be newer).
    logs = glob.glob(os.path.join(d, "*.jsonl"))
    for f in sorted(logs, key=mtime, reverse=True):
        try:
            if json.load(open(f[:-6] + ".json")).get("cwd") == cwd:
                best = f
                break
        except Exception:
            continue
    best = pinned(best)
    if not best:
        return None
    recs, ncur, reset, more = read_jsonl(best, cur)
    items = []
    meta = {}
    try:
        meta = json.load(open(best[:-6] + ".json"))
    except Exception:
        pass
    ends = kiro_turn_ends(meta) if recs else {}
    for off, r in stamped(recs, items):
        kind = r.get("kind")
        data = r.get("data") or {}
        n = len(items)
        for i, c in enumerate(data.get("content") or []):
            k = "k%d.%d" % (off, i)
            ck, cd = c.get("kind"), c.get("data")
            if kind == "Prompt" and ck == "text" and isinstance(cd, str):
                user_items(k, cd, items)
            elif kind == "AssistantMessage" and ck == "text" and isinstance(cd, str) and cd.strip():
                items.append({"k": k, "t": "text", "text": cd})
            elif ck == "thinking" and isinstance(cd, dict) and str(cd.get("text") or "").strip():
                items.append({"k": k, "t": "think", "text": str(cd["text"])})
            elif ck == "toolUse" and isinstance(cd, dict):
                items.append(tool_item(k, cd.get("toolUseId"), cd.get("name"), cd.get("input")))
            elif ck == "toolResult" and isinstance(cd, dict):
                items.append(result_item(k, cd.get("toolUseId"), kiro_text(cd.get("content")),
                                         str(cd.get("status") or "").lower() not in ("", "success", "ok")))
        t = ends.get(data.get("message_id"))
        if t:
            for it in items[n:]:
                it.setdefault("at", t)
    title = (meta.get("title") or None) if isinstance(meta, dict) else None
    return {"cur": ncur, "reset": reset, "more": more, "items": items, "title": title}


def kiro_turn_ends(meta):
    """Kiro's turn records in <id>.json (2.1.4): only a prompt carries a time in the log, but each turn
    lists its message ids and when it ended, which is when its last message (the reply) was written.
    Returns that reply's message id -> epoch ms."""
    out = {}
    try:
        turns = meta["session_state"]["conversation_metadata"]["user_turn_metadatas"]
    except Exception:
        return out
    for t in turns if isinstance(turns, list) else []:
        if not isinstance(t, dict):
            continue
        ids = t.get("message_ids")
        at = to_ms(t.get("end_timestamp"))
        if isinstance(ids, list) and len(ids) >= 2 and isinstance(ids[-1], str) and at:
            out[ids[-1]] = at
    return out


MUSE = (".local", "share", "muse")


def muse_sessions(cwd):
    """Muse Code's sessions for this folder, newest first, as (log path, updated in microseconds,
    title), from its own index (~/.local/share/muse/session-index.db, read only), 1.4.5."""
    out = []
    db = os.path.join(HOME, *MUSE, "session-index.db")
    if not os.path.isfile(db):
        return out
    try:
        c = ro(db)
        for path, upd, title in c.execute(
                "select session_log_path, updated_at_us, title from sessions where workspace_root = ? "
                "and coalesce(msp_kind, 'root') = 'root' order by updated_at_us desc limit 100", (cwd,)):
            if path and os.path.isfile(path):
                out.append((path, int(upd or 0), title))
        c.close()
    except Exception:
        pass
    return out


def muse_live(path):
    """True when a running Muse holds this session (1.4.5). Muse holds a kernel flock on the session
    folder's .session.lock while it is open; the "pid=" line in it is only a hint and can outlive
    its process (from Grok's review). The lock is looked up in /proc/locks by device and inode, so
    nothing here ever takes or tests the lock itself. Without /proc/locks, the pid must be alive
    and be a Muse program."""
    lock = os.path.join(os.path.dirname(path), ".session.lock")
    try:
        st = os.stat(lock)
    except OSError:
        return False
    want = "%02x:%02x:%d" % (os.major(st.st_dev), os.minor(st.st_dev), st.st_ino)
    try:
        with open("/proc/locks") as fh:
            return any(len(f) > 5 and f[1] == "FLOCK" and f[5] == want for f in (l.split() for l in fh))
    except OSError:
        pass
    try:
        with open(lock) as fh:
            m = re.search(r"pid=(\d+)", fh.read(200))
        with open("/proc/%d/cmdline" % int(m.group(1)), "rb") as fh:
            return b"muse" in fh.read()
    except Exception:
        return False


# ---- Antigravity CLI (agy) ------------------------------------------------------------------------
# 2.2.13 (Bill approved reading agy's chat history for its chat view; card hd2213-agy-question). ONLY these
# files are read: ~/.gemini/antigravity-cli/conversation_summaries.db (which conversation belongs to the folder),
# conversations/<id>.db (its steps). Never history.jsonl, the sign-in token, settings or ~/.gemini/config.
# Every open goes through [AgyDb] (codex review 08b1cae6): no path pins, no links, no file outside the store.
AGY_DIR = (".gemini", "antigravity-cli")
AGY_USER, AGY_MODEL, AGY_RESULT = 14, 15, 132


def pb_varint(b, i):
    shift = out = 0
    while True:
        c = b[i]
        i += 1
        out |= (c & 0x7f) << shift
        shift += 7
        if c < 0x80:
            return out, i


def pb_fields(b):
    """A protobuf message's fields as (number, wire type, value): varints as ints, the rest as bytes. [] if malformed."""
    out, i = [], 0
    try:
        while i < len(b):
            key, i = pb_varint(b, i)
            num, wire = key >> 3, key & 7
            if wire == 0:
                v, i = pb_varint(b, i)
            elif wire == 1:
                v, i = b[i:i + 8], i + 8
            elif wire == 5:
                v, i = b[i:i + 4], i + 4
            elif wire == 2:
                n, i = pb_varint(b, i)
                v, i = b[i:i + n], i + n
            else:
                return []
            out.append((num, wire, v))
    except IndexError:
        return []
    return out


def pb_get(b, path):
    """Every value at [path] (a list of field numbers) under message [b]."""
    cur = [b]
    for num in path:
        cur = [v for m in cur if isinstance(m, (bytes, bytearray)) for (n, _, v) in pb_fields(m) if n == num]
    return cur


def pb_text(b, path):
    """The first text at [path], or None."""
    for v in pb_get(b, path):
        if isinstance(v, (bytes, bytearray)):
            try:
                return v.decode("utf-8")
            except UnicodeDecodeError:
                continue
    return None


def agy_parent(name):
    """Return an owned parent descriptor and basename for an approved database, or (None, None)."""
    parts = name.split("/")
    if parts != ["conversation_summaries.db"] and not (
        len(parts) == 2 and parts[0] == "conversations" and parts[1].endswith(".db")
        and SAFE_ID.fullmatch(parts[1][:-3])
    ):
        return None, None
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    fd = None
    try:
        fd = os.open("/", flags)
        root = os.path.abspath(os.path.join(HOME, *AGY_DIR))
        for part in root.strip("/").split("/") + parts[:-1]:
            child = os.open(part, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        return fd, parts[-1]
    except OSError:
        if fd is not None:
            os.close(fd)
        return None, None


def agy_exists(name):
    parent, leaf = agy_parent(name)
    if parent is None:
        return False
    try:
        return stat.S_ISREG(os.stat(leaf, dir_fd=parent, follow_symlinks=False).st_mode)
    except OSError:
        return False
    finally:
        os.close(parent)


def agy_copy(parent, src, dst, *, nonempty=False):
    """Copy the regular file [src] to [dst] through a no-follow descriptor whose identity matches the checked file.
    False when it is gone, a link, or was replaced between the check and the open."""
    try:
        before = os.stat(src, dir_fd=parent, follow_symlinks=False)
        if not stat.S_ISREG(before.st_mode) or (nonempty and not before.st_size):
            return False
        fd = os.open(src, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
    except OSError:
        return False
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode) or (st.st_dev, st.st_ino) != (before.st_dev, before.st_ino):
            return False
        with os.fdopen(os.dup(fd), "rb") as fin, open(dst, "wb") as fout:
            while True:
                chunk = fin.read(1 << 20)
                if not chunk:
                    break
                fout.write(chunk)
        return True
    finally:
        os.close(fd)


def agy_sweep():
    """Removes this user's private copies that a killed read left behind: over an hour old, and not locked by a reader."""
    import fcntl
    import shutil
    from tempfile import gettempdir
    try:
        left = [e for e in os.scandir(gettempdir()) if e.name.startswith("hd-agy-")]
    except OSError:
        return
    for e in left:
        try:
            st = e.stat(follow_symlinks=False)
            if not stat.S_ISDIR(st.st_mode) or st.st_uid != os.getuid() or time.time() - st.st_mtime < 3600:
                continue
            fd = os.open(e.path, os.O_RDONLY | os.O_NOFOLLOW)
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                shutil.rmtree(e.path, ignore_errors=True)
            finally:
                os.close(fd)
        except OSError:
            pass


class AgyDb:
    """Snapshot an approved database and its WAL; SQLite opens only the private copy."""

    swept = False

    def __init__(self, name):
        self.name = name
        self.snapshot = None
        self.lock = None
        self.conn = None

    def __enter__(self):
        import fcntl
        from tempfile import TemporaryDirectory
        parent, leaf = agy_parent(self.name)
        if parent is None:
            return None
        try:
            # [end_with_the_channel]'s interrupt waits while the folder is made or removed: in the middle, it would be left.
            signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGINT})
            try:
                if not AgyDb.swept:
                    AgyDb.swept = True
                    agy_sweep()
                self.snapshot = TemporaryDirectory(prefix="hd-agy-")
            finally:
                signal.pthread_sigmask(signal.SIG_UNBLOCK, {signal.SIGINT})
            self.lock = os.open(self.snapshot.name, os.O_RDONLY)
            fcntl.flock(self.lock, fcntl.LOCK_EX)  # in use: see agy_sweep
            copy = os.path.join(self.snapshot.name, "c.db")
            if not agy_copy(parent, leaf, copy):
                self.__exit__()
                return None
            # gemini-secret-narrow: read the approved database's WAL read-only, never create or write it.
            agy_copy(parent, leaf + "-wal", copy + "-wal", nonempty=True)
            self.conn = sqlite3.connect(copy, timeout=3)
            return self.conn
        except BaseException:
            self.__exit__()
            raise
        finally:
            os.close(parent)

    def __exit__(self, *exc):
        try:
            signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGINT})
            if self.conn is not None:
                self.conn.close()
                self.conn = None
        finally:
            if self.snapshot is not None:
                self.snapshot.cleanup()
                self.snapshot = None
            if self.lock is not None:
                os.close(self.lock)
                self.lock = None
            signal.pthread_sigmask(signal.SIG_UNBLOCK, {signal.SIGINT})


def agy_conversation(cwd):
    """The agy conversation id for [cwd]: the pinned id in the history view (an id only, never a path), herdr's
    session id ([LIVE]) when it names a conversation, else the newest conversation whose workspace is [cwd] in
    conversation_summaries.db."""
    pin = PIN.get("pin_sid") or PIN.get("pin")
    if pin:
        # 2.2.13 (codex review 08b1cae6): a pin is a conversation id, checked like any other; a path is refused.
        return pin if isinstance(pin, str) and SAFE_ID.fullmatch(pin) and agy_exists("conversations/%s.db" % pin) else None
    sid = LIVE.get("sid")
    if sid and SAFE_ID.fullmatch(sid) and agy_exists("conversations/%s.db" % sid):
        return sid
    try:
        with AgyDb("conversation_summaries.db") as c:
            if c is None:
                return None
            rows = c.execute("select conversation_id, workspace_uris from conversation_summaries "
                             "order by last_modified_time desc limit 200").fetchall()
    except Exception:
        return None
    want = "file://" + urllib.parse.quote(cwd)
    for cid, uris in rows:
        try:
            folders = json.loads(uris or "[]")
        except Exception:
            continue
        if (want in folders or ("file://" + cwd) in folders) and SAFE_ID.fullmatch(cid or "") and agy_exists("conversations/%s.db" % cid):
            return cid
    return None


def agy(cwd, cur):
    """Antigravity CLI 1.5 (2.2.13): conversations/<id>.db, table steps (idx, step_type, metadata, step_payload),
    protobuf. Your message: step 14, text at 19.2. The model's turn: step 15, its text at 20.1, its thinking at 20.3
    and each tool call at 20.7 (1 id, 2 name, 3 arguments JSON). A tool's result: step 132, the call at 5.4.1 and its
    output at 140.2.1. Each step's time is metadata 1 (seconds, nanoseconds). ask_question's arguments carry
    {"questions":[{"question", "options":[...], "is_multi_select"}]} and its output the answers ("A1: ...").
    Only [AgyDb] opens agy's files; the cursor holds the conversation id ("agy"), not a path."""
    cid = agy_conversation(cwd)
    if not cid:
        return None
    reset = cur.get("agy") != cid
    start = 0 if reset else int(cur.get("idx", 0))
    more = False
    with AgyDb("conversations/%s.db" % cid) as c:
        if c is None:
            return None
        if reset:
            top = c.execute("select max(idx) from steps").fetchone()[0] or 0
            start = max(0, top - FIRST_ROWS)
            more = start > 0
        rows = c.execute("select idx, step_type, metadata, step_payload from steps where idx >= ? order by idx", (start,)).fetchall()
    items, last = [], start
    for idx, typ, meta, pl in rows:
        last = max(last, idx)
        pl = bytes(pl or b"")
        k = "ag%d" % idx
        n = len(items)
        if typ == AGY_USER:
            user_items(k, pb_text(pl, [19, 2]) or pb_text(pl, [19, 3, 1]) or "", items)
        elif typ == AGY_MODEL:
            think = pb_text(pl, [20, 3])
            if think and think.strip():
                items.append({"k": k + ".t", "t": "think", "text": think})
            text = pb_text(pl, [20, 1])
            if text and text.strip():
                items.append({"k": k + ".x", "t": "text", "text": text})
            for i, call in enumerate(pb_get(pl, [20, 7])):
                name = pb_text(call, [2]) or "tool"
                args = pb_text(call, [3])
                try:
                    args = json.loads(args) if args else {}
                except Exception:
                    args = {"input": args}
                if name == "ask_question":
                    name = "AskUserQuestion"
                    args = agy_question_args(args)
                items.append(tool_item("%s.c%d" % (k, i), pb_text(call, [1]), name, args))
        elif typ == AGY_RESULT:
            out = pb_text(pl, [140, 2, 1])
            ref = pb_text(pl, [5, 4, 1])
            if out is not None and ref:
                if pb_text(pl, [5, 4, 2]) == "ask_question":
                    out = agy_answers(pb_text(pl, [5, 4, 3]), out)
                items.append(result_item(k + ".r", ref, out, False))
        t = pb_get(bytes(meta or b""), [1])
        secs = [v for (num, _, v) in pb_fields(t[0]) if num == 1] if t else []
        if secs and isinstance(secs[0], int):
            for it in items[n:]:
                it.setdefault("ts", secs[0] * 1000)
    return {"cur": {"agy": cid, "idx": last}, "reset": reset, "more": more, "items": items, "title": None}


def agy_question_args(args):
    """Split each agy option into its label and description for AskUserQuestion."""
    out = []
    for q in (args.get("questions") or []) if isinstance(args, dict) else []:
        if not isinstance(q, dict):
            continue
        opts = []
        for o in q.get("options") or []:
            label, _, desc = str(o).partition(" \u2014 ")
            opts.append({"label": label.strip(), "description": desc.strip()})
        out.append({"question": q.get("question") or "", "header": "", "options": opts,
                    "multiSelect": bool(q.get("is_multi_select"))})
    return {"questions": out}


def agy_answers(args, out):
    """Convert agy's numbered answer lines to AskUserQuestion's question-to-label pairs."""
    try:
        qs = [q.get("question") or "" for q in json.loads(args or "{}").get("questions") or []]
    except Exception:
        return out
    pairs = []
    for line in (out or "").splitlines():
        m = re.match(r"^A(\d+):\s*(.*)$", line)
        if m and 0 < int(m.group(1)) <= len(qs):
            label = m.group(2).partition(" \u2014 ")[0].strip()
            pairs.append('"%s"="%s"' % (qs[int(m.group(1)) - 1].replace('"', "'"), label.replace('"', "'")))
    return "User has answered your questions: " + ", ".join(pairs) if pairs else out


def muse(cwd, cur):
    """Muse Code 1.4.20 (1.4.5): ~/.local/share/muse/sessions/<y>/<m>/<d>/<id>/session.jsonl, one
    event per line: {"payload_type", "payload", "recorded_at" (microseconds), ...}. The chat is in
    payload_type "runtime.session" with payload kind "run": event kind "started" (your prompt),
    "assistant_message_committed" (text), "reasoning_summary_delta" (text), "assistant_tool_calls_committed"
    (tool_calls: name, call_id, args as JSON text), "tool_result_batch_committed" (results: tool_call_id,
    text; "tool failed: ..." for an error) and "terminal" (how the turn ended). The session open in the
    pane is the one whose .session.lock names a live process; otherwise the newest for the folder
    (a headless `muse exec` in the same folder makes a session too)."""
    found = muse_sessions(cwd)
    live = [f for f in found if muse_live(f[0])]
    pick = (live or found or [None])[0]
    path = pinned(pick[0] if pick else None)
    if not path:
        return None
    title = next((f[2] for f in found if f[0] == path), None)
    recs, ncur, reset, more = read_jsonl(path, cur)
    items = []
    think_of = {}
    for off, r in recs:
        if r.get("payload_type") != "runtime.session":
            continue
        p = r.get("payload") if isinstance(r.get("payload"), dict) else {}
        e = p.get("event") if isinstance(p.get("event"), dict) else None
        if p.get("kind") != "run" or not e:
            continue
        n = len(items)
        k = "m%d" % off
        ek = e.get("kind")
        if ek == "started" and isinstance(e.get("prompt"), str):
            user_items(k, e["prompt"], items)
        elif ek == "assistant_message_committed" and str(e.get("text") or "").strip():
            items.append({"k": k, "t": "text", "text": e["text"]})
        elif ek in ("reasoning_summary_delta", "reasoning_committed") and str(e.get("text") or "").strip():
            mid = e.get("message_id")
            if ek == "reasoning_committed" and mid in think_of:
                continue
            prev = think_of.get(mid)
            if prev is not None and items and items[-1] is prev:
                prev["text"] += "\n" + e["text"]
                continue
            it = {"k": k, "t": "think", "text": e["text"]}
            think_of[mid] = it
            items.append(it)
        elif ek == "assistant_tool_calls_committed":
            for i, c in enumerate(e.get("tool_calls") or []):
                if isinstance(c, dict):
                    items.append(tool_item("%s.%d" % (k, i), c.get("call_id") or c.get("id"), c.get("name"), c.get("args")))
        elif ek == "tool_result_batch_committed":
            for i, res in enumerate(e.get("results") or []):
                if isinstance(res, dict):
                    txt = str(res.get("text") or "")
                    err, code = txt.startswith("tool failed"), None
                    # A shell result is JSON text: {"command", "exit_code", "output", ...}.
                    if txt.startswith("{"):
                        try:
                            j = json.loads(txt)
                            if isinstance(j, dict) and "output" in j:
                                code = j.get("exit_code")
                                err = err or (code or 0) != 0
                                txt = str(j.get("output") or "")
                        except Exception:
                            pass
                    items.append(result_item("%s.%d" % (k, i), res.get("tool_call_id"), txt, err, code))
        elif ek == "terminal" and e.get("terminal") not in (None, "completed"):
            items.append({"k": k, "t": "note", "text": "Turn ended: %s" % first_line(str(e.get("reason") or e.get("terminal")), 160)})
        t = r.get("recorded_at")
        if isinstance(t, (int, float)) and t > 0:
            for it in items[n:]:
                it.setdefault("ts", int(t // 1000))
    return {"cur": ncur, "reset": reset, "more": more, "items": items, "title": title}


# ---- Junie CLI (junie) ------------------------------------------------------------------------
# 2.2.17 (card hd2217-junie-chat): Junie 26.12.1's own session store. Only <home>/sessions/ is read
# (index.jsonl and each session's transcript.md); the sign-in, token and credential files under the
# home folder are never opened. JUNIE_HOME overrides the default ~/.junie.

def junie_home():
    return os.environ.get("JUNIE_HOME") or os.path.join(HOME, ".junie")


def junie_sid_ok(sid):
    """A sessionId is one directory name. Reject a path separator, a dot segment or ".." before it
    is joined into the sessions path, so index.jsonl cannot make the reader open a transcript outside
    <home>/sessions (L1, hd2218-lows-1). ".." anywhere is over-broad (a legitimate id with two dots in a
    row is rejected), but that fails closed."""
    return (isinstance(sid, str) and sid not in ("", ".", "..") and "\x00" not in sid and "/" not in sid
            and "\\" not in sid and ".." not in sid and os.path.basename(sid) == sid)


def junie_first_user(path):
    """The first ## User prompt in a Junie transcript.md (the history list's fallback title).

    Lines stream: the file is never read whole, and reading stops at the first prompt body."""
    try:
        fh = open(path, encoding="utf-8", errors="replace")
    except OSError:
        return None
    with fh:
        in_user = False
        for line in fh:
            if re.match(r"^##\s+User\s*$", line):
                in_user = True
                continue
            if not in_user:
                continue
            if re.match(r"^#{1,4}\s+", line):
                in_user = False
                continue
            t = line.strip()
            if t:
                return first_line(redact_text(t), 120)
    return None


def junie_title(sid, row):
    """Mask the title shared by chat, history and Markdown export, including the first prompt fallback."""
    task = row.get("taskName")
    task = redact_text(task.strip()) if isinstance(task, str) and task.strip() else None
    if not junie_sid_ok(sid):
        return task
    d = os.path.join(junie_home(), "sessions", sid)
    try:
        with open(os.path.join(d, "session_metadata.json"), encoding="utf-8") as fh:
            t = json.load(fh).get("explicitTitle")
        if isinstance(t, str) and t.strip():
            return redact_text(t.strip())
    except Exception:
        pass
    return task or junie_first_user(os.path.join(d, "transcript.md"))


def _is_junie_argv(argv):
    if not argv:
        return False
    head = [os.path.basename(a).lower() for a in argv[:2] if isinstance(a, str)]
    return any(h == "junie" or h.startswith("junie-") for h in head)


def junie_project_from_argv(argv, cwd):
    """Extract Junie's --project folder from a process argv, resolved against [cwd]."""
    if not _is_junie_argv(argv):
        return None
    val = None
    for i in range(1, len(argv)):
        arg = argv[i]
        if not isinstance(arg, str):
            continue
        if arg == "--project" and i + 1 < len(argv) and isinstance(argv[i + 1], str):
            val = argv[i + 1]
        elif arg.startswith("--project="):
            val = arg.split("=", 1)[1]
    if not val or not val.strip():
        return None
    raw = os.path.expanduser(val.strip())
    resolved = raw if os.path.isabs(raw) else os.path.join(cwd or "/", raw)
    return os.path.normpath(resolved).rstrip("/") or "/"


def _junie_project_cache_path():
    return os.path.join(HOME, ".cache", "herdrdroid", "junie-projects.json")


def _junie_project_cache_load():
    try:
        with open(_junie_project_cache_path(), encoding="utf-8") as fh:
            raw = json.load(fh)
    except (OSError, ValueError):
        return {}
    if not isinstance(raw, dict):
        return {}
    out = {}
    for k, v in raw.items():
        if isinstance(k, str) and isinstance(v, list):
            dirs = [d.rstrip("/") or "/" for d in v if isinstance(d, str) and d.strip()]
            if dirs:
                out[k] = dirs
    return out


def _junie_project_cache_save(norm, dirs):
    data = _junie_project_cache_load()
    if dirs:
        if data.get(norm) == dirs:
            return
        data[norm] = dirs
    else:
        if norm not in data:
            return
        data.pop(norm, None)
    path = _junie_project_cache_path()
    tmp = "%s.tmp.%d" % (path, os.getpid())
    try:
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(tmp, "w", encoding="utf-8") as fh:
            json.dump(data, fh, sort_keys=True)
        os.replace(tmp, path)
    except OSError:
        try:
            os.unlink(tmp)
        except OSError:
            pass


def _junie_proc_entries(cwd, pids=None):
    """Read arguments only for processes in the pane or, without pane IDs, its folder."""
    out = []
    if pids is None:
        try:
            cand = [int(n) for n in os.listdir("/proc") if n.isdigit()]
        except OSError:
            return out
    else:
        cand = sorted(pids)
    for pid in cand:
        try:
            pcwd = os.readlink("/proc/%d/cwd" % pid)
            if pids is None and pcwd != cwd:
                continue
            with open("/proc/%d/cmdline" % pid, "rb") as fh:
                raw = fh.read()
            if not raw or b"junie" not in raw.lower():
                continue
            argv = [p.decode("utf-8", "replace") for p in raw.split(b"\x00") if p]
            out.append((pcwd, argv))
        except OSError:
            continue
    return out


def junie_project_dirs(cwd, pids=None):
    """Prefer explicit Junie projects; remember the last one for idle launcher panes."""
    norm = (cwd or "/").rstrip("/") or "/"
    targets = set()
    saw_live = False
    for pcwd, argv in _junie_proc_entries(norm, pids=pids):
        pnorm = (pcwd or "/").rstrip("/") or "/"
        if pids is None and pnorm != norm:
            continue
        if _is_junie_argv(argv):
            saw_live = True
        proj = junie_project_from_argv(argv, pnorm)
        if proj:
            targets.add(proj)
    if targets:
        _junie_project_cache_save(norm, sorted(targets))
        return targets
    if saw_live:
        _junie_project_cache_save(norm, None)
        return {norm}
    cached = _junie_project_cache_load().get(norm)
    return set(cached) if cached else {norm}


def junie_sessions(cwd, pids=None):
    """Junie's sessions for this folder (or its live --project lane folder), newest first, as
    (transcript path, updated ms, title), from <home>/sessions/index.jsonl. A line that does not
    parse, has no sessionId, or is for another projectDir is skipped."""
    out = []
    targets = junie_project_dirs(cwd, pids=pids)
    idx = os.path.join(junie_home(), "sessions", "index.jsonl")
    try:
        with open(idx, encoding="utf-8") as fh:
            for line in fh:
                try:
                    o = json.loads(line)
                except ValueError:
                    continue
                if not isinstance(o, dict):
                    continue
                pdir = o.get("projectDir")
                if not isinstance(pdir, str) or (pdir.rstrip("/") or "/") not in targets:
                    continue
                sid = o.get("sessionId")
                if not junie_sid_ok(sid):
                    continue
                path = os.path.join(junie_home(), "sessions", sid, "transcript.md")
                if not os.path.isfile(path):
                    continue
                upd = o.get("updatedAt")
                out.append((path, int(upd) if isinstance(upd, (int, float)) else 0, junie_title(sid, o)))
    except OSError:
        pass
    out.sort(key=lambda r: r[1], reverse=True)
    return out


JUNIE_H2 = re.compile(r"^##\s+(.*?)\s*$")
JUNIE_H3 = re.compile(r"^###\s+(.*?)\s*$")
JUNIE_H4 = re.compile(r"^####\s+(.*?)\s*$")
JUNIE_DIFF_OPEN = re.compile(r"^```diff\s*$")
JUNIE_FENCE = re.compile(r"^```\s*$")


def junie_diff(lines):
    """A fenced unified diff as the app's DiffData lines: the - lines old, the + lines new."""
    old, new = [], []
    for l in lines:
        if l.startswith("--- ") or l.startswith("+++ "):
            continue
        if l.startswith("-"):
            old.append(l[1:])
        elif l.startswith("+"):
            new.append(l[1:])
    return old, new


def junie_read_text(path, cur):
    """New whole lines of a text file since the cursor, as (byte offset, line) pairs. The last line
    is read only once it ends in a newline, so a half-written section is skipped, not failed."""
    size = os.path.getsize(path)
    off = cur.get("off") if cur.get("file") == path else None
    reset = off is None or off > size
    if reset:
        off = max(0, size - TAIL_BYTES)
    with open(path, "rb") as f:
        f.seek(off)
        data = f.read(DELTA_BYTES)
    if not reset and len(data) == DELTA_BYTES and data.rfind(b"\n") < 0:
        return [], {"file": path, "off": off + len(data)}, reset, False
    more = False
    if reset and off > 0:
        more = True
        nl = data.find(b"\n")
        data = data[nl + 1:] if nl >= 0 else b""
        off += nl + 1 if nl >= 0 else 0
    end = data.rfind(b"\n")
    if end < 0:
        return [], {"file": path, "off": off}, reset, more
    recs = []
    pos = 0
    for line in data[: end + 1].split(b"\n")[:-1]:
        recs.append((off + pos, line.decode("utf-8", "replace")))
        pos += len(line) + 1
    ncur = {"file": path, "off": off + end + 1}
    if reset:
        ncur["start"] = off
    return recs, ncur, reset, more


def junie_message(body, kind="text"):
    """A section's text and its ### tool steps, in order. A #### path and its ```diff fence
    belong to the tool step before them. [kind] is the text item's type ("text" or "think")."""
    items = []
    text = []
    tool = None

    def flush_text():
        if text:
            t = "\n".join(l for _, l in text).strip()
            if t:
                items.append({"k": "j%d" % text[0][0], "t": kind, "text": t})
            del text[:]

    def flush_tool():
        nonlocal tool
        if tool:
            items.append(tool)
            tool = None

    j = 0
    while j < len(body):
        off, line = body[j]
        m3 = JUNIE_H3.match(line)
        if m3:
            flush_text()
            flush_tool()
            tool = {"k": "j%d" % off, "t": "tool", "id": None, "name": "junie", "title": m3.group(1),
                    "kind": "other", "input": "", "diff": None, "patch": None, "out": None,
                    "state": "ok", "path": None}
            j += 1
            continue
        m4 = JUNIE_H4.match(line)
        if m4 and tool is not None:
            path = m4.group(1).strip()
            k = j + 1
            while k < len(body) and not JUNIE_DIFF_OPEN.match(body[k][1]):
                k += 1
            if k < len(body):
                e = k + 1
                dlines = []
                while e < len(body) and not JUNIE_FENCE.match(body[e][1]):
                    dlines.append(body[e][1])
                    e += 1
                old, new = junie_diff(dlines)
                tool["path"] = path
                tool["diff"] = {"path": path, "old": "\n".join(old), "new": "\n".join(new)}
                j = e + 1
                continue
            j += 1
            continue
        if tool is not None:
            tool["input"] = (tool["input"] + "\n" + line).strip()
        else:
            text.append((off, line))
        j += 1
    flush_text()
    flush_tool()
    return items


def junie_items(recs):
    """Junie transcript.md lines as display items, in order. A ### heading is a tool step, except
    inside ## Task result where it belongs to the result text."""
    items = []
    i = 0
    n = len(recs)
    while i < n:
        off, line = recs[i]
        m2 = JUNIE_H2.match(line)
        if not m2:
            i += 1
            continue
        title = m2.group(1)
        i += 1
        body = []
        while i < n and not JUNIE_H2.match(recs[i][1]):
            body.append(recs[i])
            i += 1
        text = "\n".join(l for _, l in body).strip()
        if title in ("User", "User response"):
            if text:
                items.append({"k": "j%d" % off, "t": "user", "text": text})
        elif title == "User (not sent)":
            pass
        elif title == "Thinking":
            items.extend(junie_message(body, "think"))
        elif title == "Task result":
            if text:
                items.append({"k": "j%d" % off, "t": "text", "text": text})
        elif title == "Model switch":
            items.append({"k": "j%d" % off, "t": "note", "text": first_line(text, 200)})
        elif title == "Error":
            items.append({"k": "j%d" % off, "t": "note", "text": "Error: " + first_line(text, 200)})
        else:
            items.extend(junie_message(body))
    return items


def junie_subagents(path):
    """The subagent transcripts folded into a session's items (Muse folds its subagents the same
    way). Read whole on the first read only, so a poll does not repeat them."""
    out = []
    for f in sorted(glob.glob(os.path.join(os.path.dirname(path), "subagents", "*-transcript.md"))):
        try:
            with open(f, encoding="utf-8", errors="replace") as fh:
                lines = fh.read().splitlines()
        except OSError:
            continue
        for it in junie_items(list(enumerate(lines))):
            it["k"] = "s%d-%s" % (len(out), it["k"])
            redact_item(it)
            out.append(it)
    return out


def junie(cwd, cur):
    """Junie 26.12.1: <home>/sessions/<id>/transcript.md, a rendered Markdown history. The chat
    follows the newest session for the folder (Junie has no runtime record)."""
    found = junie_sessions(cwd)
    pick = pinned(found[0][0] if found else None)
    if not pick:
        return None
    title = next((f[2] for f in found if f[0] == pick), None)
    recs, ncur, reset, more = junie_read_text(pick, cur)
    # Redact the main transcript too, not just the folded subagent items: a ## User or ## Assistant
    # line can carry a secret (release audit L2's parenthetical).
    items = [redact_item(it) for it in junie_items(recs)]
    if reset:
        items.extend(junie_subagents(pick))
    return {"cur": ncur, "reset": reset, "more": more, "items": items, "title": title}


# ---- Freehand (freehand-ai) ------------------------------------------------------------------------
# 2.2.17 (card hd2217-freehand-chat): Freehand 0.1.5 keeps a session under $FREEHAND_HOME/sessions/<sid>/
# (default ~/.freehand): session.json says its folder and optional title, log/journal.jsonl holds one
# event per line (kind, ts in seconds), and log/outputs/ holds a tool's full output. A running turn
# holds an exclusive flock on <sid>/.state/session.lock.

def freehand_home():
    """$FREEHAND_HOME, else ~/.freehand (0.1.5, auth.home())."""
    return os.environ.get("FREEHAND_HOME") or os.path.join(HOME, ".freehand")


def freehand_sessions(cwd):
    """Freehand's sessions for this folder, newest first, as (journal path, updated, title, sid)."""
    root = os.path.join(freehand_home(), "sessions")
    try:
        names = os.listdir(root)
    except OSError:
        return []
    out = []
    for sid in names:
        d = os.path.join(root, sid)
        meta = os.path.join(d, "session.json")
        if not os.path.isfile(meta):
            continue
        try:
            with open(meta) as fh:
                m = json.load(fh)
        except Exception:
            continue
        if not isinstance(m, dict) or m.get("cwd") != cwd:
            continue
        log = os.path.join(d, "log", "journal.jsonl")
        if os.path.isfile(log):
            out.append((log, mtime(log), m.get("title") or None, sid))
    out.sort(key=lambda s: s[1], reverse=True)
    return out


def freehand_live(path):
    """True when a running Freehand turn holds this session (0.1.5): an exclusive flock on
    <sid>/.state/session.lock. Tested without keeping it (LOCK_EX|LOCK_NB, released at once)."""
    lock = os.path.join(os.path.dirname(os.path.dirname(path)), ".state", "session.lock")
    try:
        import fcntl
    except ImportError:
        return False
    try:
        with open(lock, "r") as fh:
            try:
                fcntl.flock(fh, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError:
                return True
            fcntl.flock(fh, fcntl.LOCK_UN)
    except OSError:
        return False
    return False


def freehand_user_text(text):
    """A prompt as written: without the project context Freehand put before the first one (0.1.5)."""
    if text.startswith("<context>"):
        text = text.split("</context>", 1)[1] if "</context>" in text else ""
    return text.strip()


def freehand_title(path):
    """The first thing you said in a Freehand journal, for the history list."""
    try:
        with open(path, "rb") as fh:
            for n, line in enumerate(fh):
                if n > 400:
                    break
                try:
                    r = json.loads(line)
                except Exception:
                    continue
                if r.get("kind") == "user" and not r.get("context_only"):
                    t = freehand_user_text(str(r.get("text") or "")).strip()
                    if t:
                        return first_line(t, 120)
    except Exception:
        pass
    return None


def freehand_output(journal, r):
    """Read one regular Freehand output file without following links or loading the whole file."""
    out = str(r.get("output") or "")
    session = os.path.dirname(os.path.dirname(journal))
    leaf = os.path.basename(out)
    relative = os.path.join("log", "outputs", leaf)
    if not leaf or leaf in (".", "..") or out not in (relative, os.path.join(session, relative)):
        return ""
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    parent = None
    try:
        parent = os.open(session, flags)
        for part in ("log", "outputs"):
            child = os.open(part, flags, dir_fd=parent)
            os.close(parent)
            parent = child
        fd = os.open(leaf, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
        try:
            if not stat.S_ISREG(os.fstat(fd).st_mode):
                return ""
            with os.fdopen(fd, encoding="utf-8", errors="replace", closefd=False) as fh:
                text = fh.read(OUT_CHARS + 512)
        finally:
            os.close(fd)
    except (OSError, ValueError):
        return ""
    finally:
        if parent is not None:
            os.close(parent)
    lines = text.split("\n", 1)
    return lines[1] if len(lines) == 2 and lines[0].startswith("$ ") else text


def freehand(cwd, cur):
    """Freehand 0.1.5: one event per journal line, kind user/assistant/reasoning/tool_call/
    tool_result/finish/interrupt/compaction/rewind/transcript_edit. The session open in the pane is
    the one whose .state/session.lock is held; otherwise the newest for the folder."""
    found = freehand_sessions(cwd)
    live = [f for f in found if freehand_live(f[0])]
    pick = (live or found or [None])[0]
    path = pinned(pick[0] if pick else None)
    if not path:
        return None
    title = next((f[2] for f in found if f[0] == path), None) or freehand_title(path)
    recs, ncur, reset, more = read_jsonl(path, cur)
    items = []
    pending = cur.get("ftool") if not reset and isinstance(cur.get("ftool"), str) else None
    for off, r in stamped(recs, items):
        k = "f%d" % off
        kind = r.get("kind")
        if kind == "user":
            if not r.get("context_only"):
                user_items(k, freehand_user_text(str(r.get("text") or "")), items)
        elif kind == "assistant":
            if str(r.get("text") or "").strip():
                items.append({"k": k, "t": "text", "text": str(r["text"])})
        elif kind == "reasoning":
            if str(r.get("text") or "").strip():
                items.append({"k": k, "t": "think", "text": str(r["text"])})
        elif kind == "tool_call":
            name = str(r.get("tool") or "")
            args = as_args(r.get("args"))
            if name == "finish":
                items.append({"k": k, "t": "note", "text": str(args.get("summary") or "")})
            else:
                items.append(tool_item(k, k, name, args))
                pending = k
        elif kind == "tool_result":
            err = (r.get("exit_code") or 0) != 0 or bool(r.get("killed"))
            items.append(result_item(k, pending, freehand_output(path, r), err, None if r.get("killed") else r.get("exit_code")))
            pending = None
        elif kind == "finish":
            items.append({"k": k, "t": "note", "text": str(r.get("summary") or "")})
        elif kind == "interrupt":
            items.append({"k": k, "t": "note", "text": "Interrupted"})
        elif kind in ("compaction", "compaction_failed"):
            items.append({"k": k, "t": "note", "text": "Context compacted"})
        elif kind == "rewind":
            items.append({"k": k, "t": "note", "text": "Rewound %s" % first_line(str(r.get("users") or ""), 60)})
        elif kind == "transcript_edit":
            items.append({"k": k, "t": "note", "text": "Transcript edited"})
        elif kind == "refusal":
            items.append({"k": k, "t": "note", "text": "Refused"})
    if pending:
        ncur["ftool"] = pending
    return {"cur": ncur, "reset": reset, "more": more, "items": items, "title": title}


SAFE_ID = re.compile(r"[A-Za-z0-9_.:-]{1,128}")


def live_session(agent, cwd, pane, hsid):
    """The session the agent in [pane] is really in (2.2.0, Bill: "the pane should match the actual
    terminal session in use"), as {"ref"|"sid"+"db", "how"}, or None to keep the newest-in-folder rule.

    The agent's own record of its live process comes first, so a session switched at the computer or
    from the app is followed at once, whatever herdr last heard: Claude's ~/.claude/sessions/<pid>.json,
    Grok's active_sessions.json, Copilot's inuse.<pid>.lock, Vibe's active/<id>.lock.json, Muse's
    runtime session file and Codex's open rollout file. Otherwise herdr's agent_session id ([hsid]),
    which the agent's own herdr integration reported, names it. Only files are read; nothing is written.
    """
    pids = set()
    procs = []
    if pane:
        try:
            procs, pids = pane_procs(pane)
        except Exception:
            pids = set()
    slug = re.sub(r"[^A-Za-z0-9]", "-", cwd)
    own = None
    try:
        if agent == "claude":
            for pid in sorted(pids):
                f = os.path.join(HOME, ".claude", "sessions", "%d.json" % pid)
                if os.path.isfile(f):
                    with open(f) as fh:
                        sid = json.load(fh).get("sessionId")
                    if isinstance(sid, str) and SAFE_ID.fullmatch(sid):
                        own = {"ref": os.path.join(HOME, ".claude", "projects", slug, sid + ".jsonl"), "sid": sid, "how": "claude-pid"}
                        break
        elif agent == "grok":
            with open(os.path.join(HOME, ".grok", "active_sessions.json")) as fh:
                rows = json.load(fh)
            for r in rows if isinstance(rows, list) else []:
                sid = r.get("session_id")
                if r.get("pid") in pids and isinstance(sid, str) and SAFE_ID.fullmatch(sid):
                    own = {"ref": os.path.join(HOME, ".grok", "sessions", urllib.parse.quote(cwd, safe=""), sid, "chat_history.jsonl"),
                           "sid": sid, "how": "grok-active"}
                    break
        elif agent == "copilot":
            for pid in sorted(pids):
                for lock in glob.glob(os.path.join(HOME, ".copilot", "session-state", "*", "inuse.%d.lock" % pid)):
                    d = os.path.dirname(lock)
                    own = {"ref": os.path.join(d, "events.jsonl"), "sid": os.path.basename(d), "how": "copilot-lock"}
                    break
                if own:
                    break
        elif agent == "vibe":
            for lock in glob.glob(os.path.join(HOME, ".vibe", "logs", "session", "active", "*.lock.json")):
                with open(lock) as fh:
                    r = json.load(fh)
                sid = r.get("session_id")
                if r.get("process_id") in pids and isinstance(sid, str) and SAFE_ID.fullmatch(sid):
                    own = {"ref": os.path.join(HOME, ".vibe", "logs", "session", "unified", sid, "meta.json"), "sid": sid, "how": "vibe-lock"}
                    break
        elif agent == "muse":
            for f in glob.glob(os.path.join(HOME, *MUSE, "runtime", "muse", "sessions", "*.json")):
                with open(f) as fh:
                    r = json.load(fh)
                hint = str(r.get("process_generation_hint") or "")
                m = re.match(r"pid=(\d+)", hint)
                sid = r.get("session_id")
                if m and int(m.group(1)) in pids and isinstance(sid, str):
                    c = ro(os.path.join(HOME, *MUSE, "session-index.db"))
                    row = c.execute("select session_log_path from sessions where session_id = ?", (sid,)).fetchone()
                    c.close()
                    if row and row[0]:
                        own = {"ref": row[0], "sid": sid, "how": "muse-runtime"}
                    break
        elif agent == "junie":
            # Junie has no runtime record: the chat follows the newest session for the pane's folder
            # or its live --project lane folder.
            sess = junie_sessions(cwd, pids=pids)
            if sess:
                path, _upd, _title = sess[0]
                own = {"ref": path, "sid": os.path.basename(os.path.dirname(path)), "how": "junie-newest"}
        elif agent == "freehand":
            # 2.2.17: the session a running turn holds the lock on, whatever herdr last heard.
            for log, upd, title, sid in freehand_sessions(cwd):
                if freehand_live(log):
                    own = {"ref": log, "sid": sid, "how": "freehand-lock"}
                    break
        elif agent == "codex":
            root = os.path.realpath(os.path.join(HOME, ".codex", "sessions")) + os.sep
            logs = [f for f in open_files_of(pids) if f.startswith(root) and os.path.basename(f).startswith("rollout-") and f.endswith(".jsonl")]
            if hsid:
                mine = [f for f in logs if f.endswith("-%s.jsonl" % hsid)]
                logs = mine or logs
            if len(logs) == 1:
                own = {"ref": logs[0], "sid": "-".join(os.path.basename(logs[0])[:-6].split("-")[-5:]), "how": "codex-open"}
        elif agent in ("pi", "omp"):
            # hd236 B4/B6: herdr's path can name a session this pane's process outlived (a restart in
            # the same pane), and several pi panes share one folder (~/agents/pi). Keep herdr's path
            # unless it really is stale: it began before this pane's process and was not written since.
            # Otherwise take a log only when exactly one began after the process started, never a
            # guess between two, so an older pane cannot follow a newer pane's chat.
            root = (".pi", "agent") if agent == "pi" else (".omp", "agent")
            logs = []
            for d in pi_folder_names(cwd):
                logs += glob.glob(os.path.join(HOME, *root, "sessions", d, "*.jsonl"))
            started = pane_process_start(procs)
            if started:
                named = newest([f for f in logs if hsid and log_sid(f) == hsid]) if hsid else None
                def began_after(f):
                    return (log_head(f)[1] or 0) >= started * 1000 - STALE_SESSION_MS
                if named and (began_after(named) or mtime(named) >= started):
                    own = {"ref": named, "sid": log_sid(named), "how": "pi-live"}
                else:
                    live = [f for f in logs if began_after(f)]
                    if len(live) == 1:
                        pick = live[0]
                        own = {"ref": pick, "sid": log_sid(pick), "how": "pi-live"}
    except Exception:
        own = None
    if own and own.get("ref") and (own.get("db") or os.path.isfile(own["ref"])):
        return own
    if not hsid or not SAFE_ID.fullmatch(hsid):
        return None
    ref = None
    if agent == "claude":
        ref = os.path.join(HOME, ".claude", "projects", slug, hsid + ".jsonl")
    elif agent == "codex":
        ref = newest(glob.glob(os.path.join(HOME, ".codex", "sessions", "*", "*", "*", "rollout-*-%s.jsonl" % hsid)))
    elif agent in ("pi", "omp"):
        root = (".pi", "agent") if agent == "pi" else (".omp", "agent")
        ref = newest(glob.glob(os.path.join(HOME, *root, "sessions", "*", "*_%s.jsonl" % hsid)))
    elif agent == "grok":
        ref = os.path.join(HOME, ".grok", "sessions", urllib.parse.quote(cwd, safe=""), hsid, "chat_history.jsonl")
    elif agent == "copilot":
        ref = os.path.join(HOME, ".copilot", "session-state", hsid, "events.jsonl")
    elif agent == "opencode":
        dbs = [os.path.join(HOME, ".local", "share", "opencode", "opencode.db")] + glob.glob(os.path.join(HOME, ".local", "*", "data", "opencode", "opencode.db"))
        for db in dbs:
            if not os.path.isfile(db):
                continue
            try:
                c = ro(db)
                row = c.execute("select id from session_v2 where id = ? and parent_id is null", (hsid,)).fetchone()
                c.close()
            except Exception:
                row = None
            if row:
                return {"sid": hsid, "db": db, "how": "herdr"}
        return None
    elif agent == "hermes":
        db = os.path.join(HOME, ".hermes", "state.db")
        try:
            c = ro(db)
            row = c.execute("select id from sessions where id = ?", (hsid,)).fetchone()
            c.close()
        except Exception:
            row = None
        return {"sid": hsid, "db": db, "how": "herdr"} if row else None
    elif agent == "agy":
        # 2.2.13: herdr's agy session id is the conversation's id (conversations/<id>.db); agy() reads it.
        return {"sid": hsid, "how": "herdr"} if agy_exists("conversations/%s.db" % hsid) else None
    if ref and os.path.isfile(ref):
        return {"ref": ref, "sid": hsid, "how": "herdr"}
    return None


# How [live_session] found the session: from the agent's own record of its process (these are exact),
# or from herdr's agent_session.
OWN_RECORD = ("claude-pid", "grok-active", "copilot-lock", "vibe-lock", "muse-runtime", "codex-open", "pi-live")


def live_report(found, hsid):
    """What the app is told about the live session: its id, how it was found, and whether herdr's
    agent_session names another one (shown as "herdr out of date"; the chat follows the terminal)."""
    if not found:
        return None
    out = {"sid": found.get("sid"), "how": found.get("how")}
    if found.get("ref"):
        out["ref"] = found["ref"]
    if found.get("db"):
        out["db"] = found["db"]
    out["herdr_stale"] = bool(hsid) and found.get("how") in OWN_RECORD and found.get("sid") != hsid
    if out["herdr_stale"]:
        out["herdr"] = hsid  # the session herdr was behind with: the app trusts the report for that one only
    return out


CHAINED = ("claude", "codex", "pi", "omp")  # agents whose logs are one JSONL file per session, named by its id
JOIN_MIN = 100_000  # with less room than this left in a first read, the earlier session waits for Load earlier


def log_head(path):
    """A session log's first record and the time of its first record that has one (epoch ms)."""
    head = None
    with open(path, "rb") as f:
        for _ in range(50):
            try:
                r = json.loads(f.readline() or b"{}")
            except Exception:
                continue
            head = r if head is None else head
            t = ts_of(r)
            if t:
                return head, t
    return head or {}, None


def pi_session(path):
    """The session record of a pi or Oh My Pi log: its first record, or its second after a title."""
    try:
        with open(path, "rb") as f:
            for _ in range(5):
                r = json.loads(f.readline() or b"{}")
                if r.get("type") == "session":
                    return r
    except Exception:
        pass
    return {}


def pi_folder_names(cwd):
    """The session folder names pi (and Oh My Pi) gives [cwd]: the whole path, or the part under $HOME."""
    names = ["--" + cwd.strip("/").replace("/", "-") + "--"]
    if cwd.startswith(HOME + "/"):
        names.append("-" + cwd[len(HOME) + 1:].replace("/", "-"))
    return names


# A session that began less than this long before the pane's process still counts as its own: a
# clock step or a slow start must not make a live log look older than the process that writes it.
STALE_SESSION_MS = 30_000


def pane_process_start(procs):
    """When the pane's oldest process started (epoch seconds), or None when it has none."""
    ages = [r.get("age") for r in procs if isinstance(r.get("age"), int)]
    return time.time() - max(ages) if ages else None


def earlier_log(agent, cwd, path, chain):
    """The log of the session this pane was in just before the one in [path] (2.2.32), or None.

    [chain] is the ids the app saw herdr name for this very pane, so another pane's session in the same
    folder is never a candidate. Its log must also be from the same folder, be a main session and not a
    subagent's, and have ended before this one began; a fork already holds the history it was made from.
    Where herdr names no session, pi's and Oh My Pi's newest log in the folder is read: it may be another
    pane's, so nothing goes above a log this pane was not in.
    """
    named = agent in ("pi", "omp")
    if named and (log_sid(path) not in chain or pi_session(path).get("parentSession")):
        return None
    try:
        head, began = log_head(path)
    except OSError:
        return None
    if not began or (agent == "codex" and (head.get("payload") or {}).get("forked_from_id")):
        return None
    best = None
    for sid in chain:
        ref = (live_session(agent, cwd, None, sid) or {}).get("ref")
        if not ref or ref == path:
            continue
        try:
            head, first = log_head(ref)
        except OSError:
            continue
        p = head.get("payload") or {}
        if agent == "codex" and (p.get("id") != sid or p.get("cwd") != cwd or p.get("parent_thread_id") or not isinstance(p.get("source", ""), str)):
            continue
        if named and [pi_session(ref).get(k) for k in ("id", "cwd")] != [sid, cwd]:
            continue
        ended = mtime(ref)
        # A log may get its last record moments after the next session starts (/new).
        if first and first < began and ended * 1000 <= began + 10_000 and (best is None or ended > best[0]):
            best = (ended, ref)
    return best[1] if best else None


def log_sid(path):
    return re.split(r"[_/]", path[:-6])[-1][-36:]


def join_earlier(agent, cwd, res, chain, live):
    """Continues a chat above its session's first message with the pane's session before it (2.2.32).

    A read from the start that reaches the session's beginning brings the end of the earlier one with it,
    in the same 1.5 MB; a Load earlier read that reaches it points at the earlier log, for the next one.
    Either way a divider stands between them. "from" and "start" say where the shown part begins. The keys
    of an earlier session's items carry its id, since each log's keys are offsets that start over.
    """
    cur = res.get("cur") or {}
    path = cur.get("file")
    page = cur.get("earlier") is True
    if agent not in CHAINED or not path or not (page or res.get("reset")):
        return
    if page and live and path != live:
        for it in res["items"]:
            it["k"] = "%s:%s" % (log_sid(path), it["k"])
    if res.get("more") or not chain:
        return
    older = earlier_log(agent, cwd, path, chain)
    if not older:
        return
    size = os.path.getsize(older)
    began = log_head(path)[1]
    clock = lambda s: time.strftime("%b %d, %H:%M", time.localtime(s))
    res["items"].insert(0, {"k": "new:" + log_sid(path), "t": "note", "ts": began,
                            "text": "Earlier session ended %s\nNew session started %s" % (clock(mtime(older)), clock(began / 1000))})
    res["more"] = True
    cur.update({"from": older, "start": size})
    room = TAIL_BYTES - os.path.getsize(path)
    if page or room < JOIN_MIN:
        return
    was = PIN.get("pin")
    PIN["pin"] = older
    try:
        got = READERS[agent](cwd, {"file": older, "earlier": size, "page": room})
    finally:
        PIN.pop("pin") if was is None else PIN.update(pin=was)
    if got and got["items"]:
        join_earlier(agent, cwd, got, chain, path)
        res["items"][:0] = got["items"]
        res["more"] = got["more"]
        cur.update({"from": got["cur"].get("from") or older, "start": got["cur"]["start"]})


def with_earlier(agent, cwd, res, chain, live):
    """[join_earlier], never at the cost of the chat itself."""
    try:
        if res and res.get("ok") is not False:
            join_earlier(agent, cwd, res, chain, live)
    except Exception:
        pass
    return res


def reader_kind(agent):
    """2.2.7: a named launch of OpenCode ("opencode-<name>") reads as OpenCode; its log is found the same way."""
    a = (agent or "").lower()
    return "opencode" if a.startswith("opencode-") else a


READERS = {"claude": claude, "codex": codex, "pi": pi, "omp": omp, "grok": grok, "copilot": copilot,
           "opencode": opencode, "hermes": hermes, "vibe": vibe, "kiro": kiro, "muse": muse, "agy": agy,
           "freehand": freehand, "junie": junie}


def fetch_image(path, off, idx):
    """Print one image from a log line as {"mime", "data"} (base64). Used when the app shows it."""
    with open(path, "rb") as f:
        f.seek(int(off))
        r = json.loads(f.readline())
    for key in ("message", "payload"):
        if isinstance(r.get(key), dict) and "content" in r[key]:
            node = r[key]["content"]
            break
    else:
        node = r.get("content")
    for n, i in enumerate(idx):
        node = node[int(i)]
        if n < len(idx) - 1:
            node = node.get("content")
    got = image_of(node)
    if not got:
        done({"ok": False, "why": "no image there"})
    done({"ok": True, "mime": got[0], "data": got[1]})


def first_user_text(path):
    """The first thing you said in a JSONL session log, for the history list."""
    try:
        with open(path, "rb") as f:
            for n, line in enumerate(f):
                if n > 400:
                    break
                try:
                    r = json.loads(line)
                except Exception:
                    continue
                cands = []
                m = r.get("message") if isinstance(r.get("message"), dict) else None
                p = r.get("payload") if isinstance(r.get("payload"), dict) else None
                if m and m.get("role") == "user" and r.get("type") in (None, "user", "message") and not r.get("isMeta"):
                    cands.append(text_of(m.get("content")))
                elif p and p.get("type") == "message" and p.get("role") == "user":
                    cands.append(text_of(p.get("content")))
                elif r.get("type") == "user" and not r.get("synthetic_reason"):
                    cands.append(text_of(r.get("content")))
                elif r.get("type") == "user.message":
                    cands.append(text_of((r.get("data") or {}).get("content")))
                for t in cands:
                    t = (t or "").strip()
                    if t and not t.startswith(SKIP_USER) and not t.startswith("<"):
                        return first_line(t, 120)
    except Exception:
        pass
    return None


def list_sessions(agent, cwd):
    """Past sessions for this agent and folder, newest first: [{ref, db?, when, title, kb}]."""
    out = []

    def files(fs):
        for f in fs:
            if os.path.islink(f):
                continue
            d = os.path.dirname(f)
            linked = False
            while d.startswith(HOME + os.sep):
                if os.path.islink(d):
                    linked = True
                    break
                d = os.path.dirname(d)
            if linked:
                continue
            try:
                st = os.stat(f)
            except Exception:
                continue
            out.append({"ref": f, "when": int(st.st_mtime), "kb": st.st_size // 1024, "title": None})

    if agent == "claude":
        files(glob.glob(os.path.join(HOME, ".claude", "projects", re.sub(r"[^A-Za-z0-9]", "-", cwd), "*.jsonl")))
    elif agent in ("pi", "omp"):
        root = (".pi", "agent") if agent == "pi" else (".omp", "agent")
        names = ["--" + cwd.strip("/").replace("/", "-") + "--"]
        if cwd.startswith(HOME + "/"):
            names.append("-" + cwd[len(HOME) + 1:].replace("/", "-"))
        for d in names:
            files(glob.glob(os.path.join(HOME, *root, "sessions", d, "*.jsonl")))
    elif agent == "grok":
        files(glob.glob(os.path.join(HOME, ".grok", "sessions", urllib.parse.quote(cwd, safe=""), "*", "chat_history.jsonl")))
    elif agent == "codex":
        fs = sorted(glob.glob(os.path.join(HOME, ".codex", "sessions", "*", "*", "*", "*.jsonl")), key=mtime, reverse=True)[:300]
        mine = []
        for f in fs:
            try:
                with open(f, "rb") as fh:
                    if (json.loads(fh.readline() or b"{}").get("payload") or {}).get("cwd") == cwd:
                        mine.append(f)
            except Exception:
                pass
        files(mine)
    elif agent == "copilot":
        mine = []
        for f in glob.glob(os.path.join(HOME, ".copilot", "session-state", "*", "events.jsonl")):
            try:
                with open(f, "rb") as fh:
                    if ((json.loads(fh.readline() or b"{}").get("data") or {}).get("context") or {}).get("cwd") == cwd:
                        mine.append(f)
            except Exception:
                pass
        files(mine)
    elif agent == "opencode":
        dbs = [os.path.join(HOME, ".local", "share", "opencode", "opencode.db")] + glob.glob(os.path.join(HOME, ".local", "*", "data", "opencode", "opencode.db"))
        for db in dbs:
            if not os.path.isfile(db):
                continue
            try:
                c = ro(db)
                for sid, title, upd in c.execute("select id, title, time_updated from session_v2 where directory = ? and parent_id is null "
                                                 "order by time_updated desc limit 60", (cwd,)):
                    out.append({"ref": sid, "db": db, "when": int((upd or 0) / 1000) if (upd or 0) > 10**11 else int(upd or 0), "title": title, "kb": 0})
                c.close()
            except Exception:
                pass
    elif agent == "vibe":
        for meta in vibe_sessions(cwd)[:60]:
            try:
                _, ents = vibe_entries(meta)
            except Exception:
                continue
            first = next((text_of(e.get("content")) for e in ents if e.get("type") == "message" and e.get("role") == "user"), "")
            out.append({"ref": meta, "when": int(os.path.getmtime(meta)), "kb": 0, "title": first_line(first or "(empty)", 90)})
    elif agent == "hermes":
        db = os.path.join(HOME, ".hermes", "state.db")
        if os.path.isfile(db):
            c = ro(db)
            # A session with no folder is a gateway or app chat. The terminal menu leaves it out
            # (Gateway conversations is separate). The chat reader above still falls back to one.
            arch = archived_sql(c)
            for sid, title, when, n in c.execute(
                    "select id, title, coalesce(last_activity_at, started_at), message_count from sessions "
                    "where source in ('cli', 'tui', 'local') and cwd = ? "
                    "and coalesce(hidden, 0) = 0" + arch +
                    " order by coalesce(last_activity_at, started_at) desc limit 60", (cwd,)):
                out.append({"ref": sid, "db": db, "when": int(when or 0), "title": title, "kb": 0, "messages": n})
            c.close()
    elif agent == "kiro":
        # 2.2.0: Kiro's sessions for the Sessions card, from each <id>.json beside its <id>.jsonl log.
        for meta in glob.glob(os.path.join(HOME, ".kiro", "sessions", "cli", "*.json")):
            try:
                with open(meta) as fh:
                    m = json.load(fh)
            except Exception:
                continue
            log = meta[:-5] + ".jsonl"
            if m.get("cwd") != cwd or not os.path.isfile(log):
                continue
            out.append({"ref": log, "when": int(mtime(log)), "kb": os.path.getsize(log) // 1024,
                        "title": first_line(m.get("title") or "", 90) or None})
    elif agent == "muse":
        for path, upd, title in muse_sessions(cwd)[:60]:
            try:
                kb = os.path.getsize(path) // 1024
            except OSError:
                kb = 0
            out.append({"ref": path, "when": int(upd // 1_000_000), "kb": kb, "title": title})
    elif agent == "junie":
        for path, upd, title in junie_sessions(cwd)[:60]:
            try:
                kb = os.path.getsize(path) // 1024
            except OSError:
                kb = 0
            out.append({"ref": path, "when": int(upd), "kb": kb, "title": title})
    elif agent == "freehand":
        for log, upd, title, sid in freehand_sessions(cwd)[:60]:
            try:
                kb = os.path.getsize(log) // 1024
            except OSError:
                kb = 0
            out.append({"ref": log, "when": int(upd), "kb": kb, "title": title or freehand_title(log)})
    out.sort(key=lambda s: s["when"], reverse=True)
    out = out[:60]
    for s in out:
        if not s.get("title") and "db" not in s:
            s["title"] = first_user_text(s["ref"])
    return out


def fetch_blob(db, h):
    """Print one OpenCode blob as {"mime", "data"} (base64)."""
    import base64
    c = ro(db)
    row = c.execute("select mime, data from blob where hash = ?", (h,)).fetchone()
    c.close()
    if not row:
        done({"ok": False, "why": "no such blob"})
    data = row[1] if isinstance(row[1], (bytes, bytearray)) else str(row[1]).encode()
    done({"ok": True, "mime": row[0], "data": base64.b64encode(data).decode()})



# ---- Work under a pane: processes, Claude's subagents and background tasks -------------------

SECRET_ARG = re.compile(r"(?i)(token|secret|passw(or)?d|passwd|passphrase|(?<![a-z])pass(?![a-z])|(?<![a-z])pwd(?![a-z])|api[_-]?key|apikey|auth|bearer|credential|private[_-]?key|cookie|session[_-]?key)")
LONG_RANDOM = re.compile(r"(?<![/\w.-])[A-Za-z0-9_\-+=]{32,}")


def mask_args(args, limit=240):
    """A command line safe to show on the phone: values that look secret become •••."""
    out = []
    hide_next = False
    for a in args:
        if hide_next:
            out.append("•••")
            hide_next = False
            continue
        if re.match(r"^-{1,2}[\w.-]+$", a) and SECRET_ARG.search(a):
            out.append(a)
            hide_next = True
            continue
        m = re.match(r"^(-{0,2}[\w.-]+)[=:](.+)$", a)
        if m and SECRET_ARG.search(m.group(1)):
            out.append(m.group(1) + "=•••")
            continue
        a = re.sub(r"://[^/\s:@]+:[^/\s@]+@", "://•••@", a)
        a = re.sub(r"(?i)(authorization:\s*\S+\s+)\S+", r"\1•••", a)
        a = LONG_RANDOM.sub("•••", a)
        out.append(a)
    s = " ".join(out)
    return s if len(s) <= limit else s[:limit] + "…"


# 2.2.15 (Bill, 2026-12-04): secret-looking tokens in task output and subagent text are masked before
# they leave the computer. Kept in step with SECRET_TEXT in BgTasks.kt. A quoted value's closing quote is
# optional, so a value cut at the line end (password="hunter2 with no closing quote) is masked too; each
# alternative is still one linear scan.
# Review round 3 (codex final review P1 2): a backslash-escaped quote inside a quoted value (password="ab\"cd") no
# longer ends it, so the rest of the value is never shown.
# Follow-up (review r2, codex final review): a PEM private key's body is masked whole, from its BEGIN line to its
# END line (or to the end of the text when the END is not there yet); pass=, pwd= and DB_PASS= style keys count;
# a value is masked up to the next space or quote, so , ; and & inside it no longer end it (unless another key=
# follows them, as in a URL query); and an all-digit value
# is masked too (DB_PASSWORD=123456), except under a key that names a count or a limit (input_tokens=1234,
# max_tokens: 4096), which is ordinary output.
SECRET_KEY_WORDS = r"token|secret|passw(?:or)?d|passphrase|pass|pwd|api[_-]?key|apikey|credential|private[_-]?key|cookie|session[_-]?key"
STRONG_KEY = re.compile(r"(?i)token|secret|passw(?:or)?d|passphrase|pass[_-]?code|pass[_-]?key|api[_-]?key|apikey|credential|private[_-]?key|cookie|session[_-]?key")
# A key word ending in pass or pwd (DB_PASS, PGPASS, MYSQL_PWD) names a password; these words do not.
NOT_A_PASS = {"bypass", "compass", "surpass", "overpass", "underpass", "trespass", "encompass", "multipass", "onepass", "firstpass", "secondpass"}
COUNT_KEY = {"tokens", "count", "limit", "len", "length", "size", "max", "min", "total", "timeout", "ttl", "expiry",
             "expires", "used", "remaining", "budget", "num"}
KEY_PARTS = re.compile(r"[A-Z]+(?![a-z])|[A-Z]?[a-z]+|\d+")
NUMBER_VALUE = re.compile(r"[\d][\d,._]*")
PEM_BLOCK = re.compile(r"(-----BEGIN [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----)([\s\S]*?)(-----END [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----|\Z)")
KEY_VALUE = re.compile(r"(?i)(?<![\w.-])([\w.-]{0,80}?(?:" + SECRET_KEY_WORDS + r")[\w.-]{0,80})([\"']?\s*[=:]\s*)(?![•\s])(\"(?:[^\"\\\r\n]|\\[^\r\n])*\"?|'(?:[^'\\\r\n]|\\[^\r\n])*'?|(?:[^\s\"',;&?]|[,;&?](?![\w.-]{1,40}=))+)")


def key_parts(key):
    """[key] split into lower-case words: DB_PASS -> db, pass; dbPassword -> db, password; maxTokens -> max, tokens."""
    return [w.lower() for w in KEY_PARTS.findall(key)]


def value_parts(value):
    """(the value without quotes and trailing punctuation, that trailing punctuation)."""
    bare = value.strip("\"'")
    tail = ""
    if len(value) > 1 and value[0] not in "\"'" and value[-1] in ",;.)]}":
        tail = value[-1]  # punctuation after the value, as in {"password": 1234, ...}
        bare = bare[:-1]
    return bare, tail


def key_value_secret(m):
    """Whether one KEY_VALUE match is a secret (its value is masked) or ordinary output."""
    key, sep, value = m.group(1), m.group(2), m.group(3)
    parts = key_parts(key)
    bare, _ = value_parts(value)
    if not STRONG_KEY.search(key):
        weak = [w for w in parts if w.endswith(("pass", "pwd")) and w not in NOT_A_PASS]
        if not weak:
            return False  # bypass=1, compass: north
        if ":" in sep and len(parts) == 1 and (key.isupper() or NUMBER_VALUE.fullmatch(bare)):
            return False  # a test summary's "PASS: 12" or "pass: 3"; "pass: hunter2" is still a secret
        if "".join(parts) in ("pwd", "oldpwd") and value[:1] in ("/", "~"):
            return False  # PWD=/srv/app or OLDPWD=/tmp, the working folder; MYSQL_PWD=/x is a password
    if NUMBER_VALUE.fullmatch(bare) and any(w in COUNT_KEY for w in parts):
        return False  # input_tokens=1234, max_tokens: 4096
    return True


VALUE_REST = re.compile(r"[^\s\"']*")


def key_value_matches(t):
    """(match, value end) for each KEY_VALUE match in [t] that is a secret. An unquoted value runs over , ; & and ? but
    stops before one that starts another key= pair, so a pair that is not a secret never hides the next one (review:
    bypass=1&token=x, PWD=/srv;PASSWORD=x). A secret's value then runs on to the next space or quote (a password that
    itself holds "&w=x" is masked whole), except in a URL query (the key right after ? or &), where &name= starts the
    next parameter and an & inside a value would be written %26. The scan stays linear: a value is extended only for a
    secret, and the scan goes on after it."""
    pos = 0
    while True:
        m = KEY_VALUE.search(t, pos)
        if not m:
            return
        end = m.end()
        if key_value_secret(m):
            if m.group(3)[:1] not in ("\"", "'") and t[m.start() - 1:m.start()] not in ("?", "&"):
                end = VALUE_REST.match(t, end).end()
            yield m, end
        pos = end


def key_value_sub(t):
    out, last = [], 0
    for m, end in key_value_matches(t):
        out.append(t[last:m.start(3)])
        out.append("•••" + value_parts(t[m.start(3):end])[1])
        last = end
    if not out:
        return t
    out.append(t[last:])
    return "".join(out)


def sshpass_rep(m):
    return m.group(0)[:m.start(2) - m.start()] + "•••"


def mysql_rep(m):
    return m.group(0)[:m.start(2) - m.start()] + "•••"


def pem_rep(m):
    return m.group(1) + ("\n•••\n" if m.group(2) else "") + m.group(3)


# (pattern, replacement, groups kept at the start of a match: what secret_spans leaves showing)
SECRET_TEXT = [
    (PEM_BLOCK, pem_rep, 1),
    (re.compile(r"\b(sk-(?:ant-|proj-)?[A-Za-z0-9_-]{8,})"), "sk-•••", 0),
    (re.compile(r"\b(gh[pousr]_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{20,})"), "gh•••", 0),
    (re.compile(r"\b(xox[abposr]-[A-Za-z0-9-]{8,})"), "xox•••", 0),
    (re.compile(r"\b((?:AKIA|ASIA)[0-9A-Z]{16})\b"), "AKIA•••", 0),
    (re.compile(r"(?i)\b(bearer\s+)[A-Za-z0-9._~+/=-]{8,}"), r"\1•••", 1),
    # Other Authorization schemes (Basic, Token, Digest ...), or a bare long credential after the header name.
    (re.compile(r"(?i)\b((?:proxy-)?authorization[\"']?\s*[:=]\s*[\"']?(?:basic|token|digest|negotiate|ntlm|apikey|key)\s+)(?![•\s])[^\s\"']+"), r"\1•••", 1),
    (re.compile(r"(?i)\b((?:proxy-)?authorization[\"']?\s*[:=]\s*[\"']?)(?!•)[A-Za-z0-9._~+/=-]{16,}"), r"\1•••", 1),
    # A Cookie or Set-Cookie header with name=value pairs: the whole value, to the line end (quoted values too).
    (re.compile(r"(?i)\b((?:set-)?cookie[\"']?\s*:\s*)(?![•\s])[^\s=;\"'\r\n]+=[^\r\n]*"), r"\1•••", 1),
    # sshpass -p VALUE / -pVALUE, and the MySQL client family's -pVALUE (its bare -p asks for the password instead).
    (re.compile(r"(?i:\bsshpass)((?:\s+-[a-oq-zA-Z]\S*(?:\s+[^\s-]\S*)?){0,8}\s+-p\s*)(?![•\s])(\"(?:[^\"\\\r\n]|\\[^\r\n])*\"?|'(?:[^'\\\r\n]|\\[^\r\n])*'?|[^\s\"']+)"), sshpass_rep, 1),
    (re.compile(r"(?i:\b(?:mysql|mysqladmin|mysqldump|mysqlimport|mysqlcheck|mysqlshow|mysqlpump|mariadb|mariadb-admin|mariadb-dump|mariadb-import|mariadb-check|mariadb-show))(?![\w.-])((?:'[^'\r\n]*'|\"[^\"\r\n]*\"|[^\r\n|;&'\"]){0,200}?\s-p)(?![•\s]|thread\b)(\"(?:[^\"\\\r\n]|\\[^\r\n])*\"?|'(?:[^'\\\r\n]|\\[^\r\n])*'?|[^\s\"']+)"), mysql_rep, 1),
    (KEY_VALUE, None, 2),  # key_value_sub
    (re.compile(r"://[^/\s:@]+:[^/\s@]+@"), "://•••@", 0),
]


def redact_text(t):
    """Masks secret-looking tokens (PEM private keys, sk-, ghp_, xox, AKIA, Bearer, key=value with a secret-ish key)
    in text."""
    for rx, rep, _ in SECRET_TEXT:
        t = key_value_sub(t) if rx is KEY_VALUE else rx.sub(rep, t)
    return t


def redact_item(it):
    """One transcript item masked in place: its text fields and its structured edits (patch, diff old and new)."""
    for f in ("text", "out", "input", "title", "patch"):
        if isinstance(it.get(f), str):
            it[f] = redact_text(it[f])
    d = it.get("diff")
    if isinstance(d, dict):
        for f in ("old", "new"):
            if isinstance(d.get(f), str):
                d[f] = redact_text(d[f])
    return it


def proc_table():
    """Own processes: pid -> (ppid, start ticks, CPU ticks, session ID, controlling tty, PGID)."""
    uid = os.getuid()
    procs = {}
    for d in os.listdir("/proc"):
        if not d.isdigit():
            continue
        try:
            if os.stat("/proc/" + d).st_uid != uid:
                continue
            with open("/proc/%s/stat" % d) as f:
                st = f.read()
            rest = st[st.rindex(")") + 2:].split()
            if rest[0] in ("Z", "X"):
                continue
            procs[int(d)] = (int(rest[1]), int(rest[19]), int(rest[11]) + int(rest[12]), int(rest[3]), int(rest[4]), int(rest[2]))
        except Exception:
            continue
    return procs


def pane_of(pid):
    try:
        with open("/proc/%d/environ" % pid, "rb") as f:
            for kv in f.read().split(b"\0"):
                # herdr's panes carry HERDR_PANE_ID; herdr-core's terminals carry HC_TERMINAL_ID.
                if kv.startswith(b"HERDR_PANE_ID="):
                    return kv[14:].decode("utf-8", "replace")
                if kv.startswith(b"HC_TERMINAL_ID="):
                    return kv[15:].decode("utf-8", "replace")
    except Exception:
        pass
    return None


CLAUDE_EVAL = re.compile(r"&& eval '((?:[^']|'\"'\"')*)' < /dev/null && pwd -P >\| /tmp/claude-[0-9a-f]+-cwd$")


def claude_shell_command(args):
    """2.2.8: the command a shell Claude Code started runs (`bash -c "source <snapshot> ... && eval '<cmd>'
    < /dev/null && pwd -P >| /tmp/claude-<id>-cwd"`), masked like a command line, or None for any other
    process. The app matches it against the command Claude shows running in the foreground."""
    if len(args) != 3 or os.path.basename(args[0]) != "bash" or args[1] != "-c" or "/.claude/shell-snapshots/" not in args[2]:
        return None
    m = CLAUDE_EVAL.search(args[2])
    if not m:
        return None
    return mask_shell(m.group(1).replace("'\"'\"'", "'"))


WORD_PREFIX = re.compile(r"^(-p|-{1,2}[\w.-]+=|[A-Za-z_][\w.-]*=)(.*)$", re.S)


def mask_shell(cmd, limit=240, depth=0):
    """A shell command masked word by word (--token X, PASSWORD=x; agy final review 1) and by the text patterns, then
    cut to [limit]. Words are split the way the shell would (a quoted value is one word). When no word is masked the
    command keeps its own spacing, so the phone still matches it to the one Claude shows."""
    import shlex
    try:
        words = shlex.split(cmd)
    except ValueError:
        words = cmd.split()
    out, hide_next = [], False
    for w in words:
        pm = WORD_PREFIX.match(w)
        if hide_next:
            out.append("•••")  # the value after --password, a quoted one included
            hide_next = False
        elif pm and pm.group(1) != "-p" and pm.group(2) and "•" in redact_text(pm.group(1) + "'" + pm.group(2).replace("'", "") + "'"):
            # A secret assignment or --flag=value (TOKEN='a b'c, PASSWORD="ab\"cd"): the whole parsed value is replaced,
            # never a part the text patterns happened to find (codex final review P1 2).
            out.append(pm.group(1) + "•••")
        elif pm and re.search(r"[\s\"']", pm.group(2)):
            # A flag or assignment whose value holds a space or a quote (-p'a b', PASSWORD='a b', --token="x'y"): shown
            # as prefix plus a quoted value, the form the text patterns read as one value (review 3 B2, B3).
            v = pm.group(2)
            q = "'" if "'" not in v else '"'
            out.append(pm.group(1) + q + v.replace(q, "") + q)
        elif re.search(r"\s", w):
            # A quoted phrase: a nested command (bash -c "mysql --password x", ssh host '...') is masked word by word
            # too, and a header (-H "Authorization: Bearer x") by the text patterns.
            inner = mask_shell(w, 1 << 20, depth + 1) if depth < 4 else redact_text(w)
            # The outer quote is chosen as below: a phrase holding a single quote is wrapped in double quotes, with that
            # quote character left out of the inner text (agy final review round 3: sshpass -p "my 'secret'").
            q = "'" if "'" not in inner else '"'
            out.append(q + inner.replace(q, "") + q)
        elif re.search(r"[\"']", w):
            # A word holding a quote character (the value after sshpass -p, "hunter's2"): quoted whole with the other
            # quote, so the text patterns read it as one value and never stop inside it (review of final round 2, B1).
            q = "'" if "'" not in w else '"'
            out.append(q + w.replace(q, "") + q)
        else:
            out.append(mask_args([w], limit=1 << 20))
            hide_next = bool(re.match(r"^-{1,2}[\w.-]+$", w) and SECRET_ARG.search(w))
    masked_word = any("•" in o and "•" not in w for o, w in zip(out, words))
    own, joined = redact_text(cmd), redact_text(" ".join(out))
    # The command's own text (its spacing, which the phone matches on) only when the word-by-word form masks nothing
    # or strictly less. A tie goes to the word-by-word form: the text patterns can stop inside a shell word
    # (-p'hun'ter2 read as -p•••ter2), while each parsed word is masked whole (codex final review P1 2). A masked
    # command never matches a screen row anyway (sameCommand in Backgrounder.kt), so its spacing does not matter.
    if masked_word or "•" in joined:
        # Never the form with fewer bullets; on a tie always the word-by-word form (a length tie-break picked the
        # command's own text and leaked a secret tail, agy final review round 4).
        shown = own if own.count("•") > joined.count("•") else joined
    else:
        shown = own
    return shown if len(shown) <= limit else shown[:limit] + "…"


def pane_procs(pane, table=None, pids=None):
    """The processes running in a herdr pane (they all carry HERDR_PANE_ID), as a tree.
    [pids], when the caller already knows which processes are in the pane, skips that lookup."""
    table = table if table is not None else proc_table()
    me = {os.getpid(), os.getppid()}
    if pids is not None:
        mine = {pid: table[pid] for pid in pids if pid in table and pid not in me}
    else:
        mine = {pid: v for pid, v in table.items() if pid not in me and pane_of(pid) == pane}
    hz = os.sysconf("SC_CLK_TCK")
    with open("/proc/uptime") as f:
        up = float(f.read().split()[0])
    kids = {}
    for pid, (ppid, *_) in mine.items():
        kids.setdefault(ppid if ppid in mine else 0, []).append(pid)
    out = []

    def walk(pid, depth):
        ppid, start, cpu, sid, tty, *more = mine[pid]
        age = max(0.0, up - start / hz)
        try:
            with open("/proc/%d/cmdline" % pid, "rb") as f:
                args = [a.decode("utf-8", "replace") for a in f.read().split(b"\0") if a]
        except Exception:
            args = []
        try:
            with open("/proc/%d/statm" % pid) as f:
                rss_kb = int(f.read().split()[1]) * os.sysconf("SC_PAGE_SIZE") // 1024
        except Exception:
            rss_kb = 0
        parent = table.get(ppid)
        row = {"pid": pid, "ppid": ppid, "depth": depth, "cmd": mask_args(args) or "?",
                    "name": os.path.basename(args[0]) if args else "?", "sid": sid, "tty": tty, "pgid": more[0] if more else 0,
                    "parent_pgid": parent[5] if parent and len(parent) > 5 else 0,
                    "age": int(age), "cpu": round(100.0 * (cpu / hz) / age, 1) if age > 1 else 0.0, "rss": rss_kb}
        shell = claude_shell_command(args)
        if shell is not None:
            row["shell"] = shell
            # The wrapper's own command line carries the same command inside its eval: show it masked the same way.
            m = CLAUDE_EVAL.search(args[2])
            row["cmd"] = mask_args(args[:2]) + " " + args[2][:m.start(1)] + mask_shell(m.group(1).replace("'\"'\"'", "'"), 1 << 20) + args[2][m.end(1):]
            row["cmd"] = row["cmd"] if len(row["cmd"]) <= 240 else row["cmd"][:240] + "…"
        else:
            row["cmd"] = redact_text(row["cmd"])
        out.append(row)
        for c in sorted(kids.get(pid, [])):
            walk(c, depth + 1)

    for r in sorted(kids.get(0, [])):
        walk(r, 0)
    return out[:200], set(mine)


def claude_work_log(cwd, session, pid):
    """Use Herdr's exact session ID or an open parent transcript of this Claude process."""
    folder = os.path.realpath(os.path.join(HOME, ".claude", "projects", re.sub(r"[^A-Za-z0-9]", "-", cwd)))
    if session:
        if not re.fullmatch(r"[a-zA-Z0-9_-]{1,128}", session):
            return None
        log = os.path.join(folder, session + ".jsonl")
        return log if os.path.isfile(log) else None
    logs = {f for f in open_files_of({pid}) if os.path.dirname(f) == folder and f.endswith(".jsonl")} if pid else set()
    return next(iter(logs)) if len(logs) == 1 else None


def claude_subagents(log, now, titles=True, paths=None):
    if paths is None:
        sdir = os.path.splitext(log)[0]
        paths = glob.glob(os.path.join(sdir, "subagents", "agent-*.jsonl"))
    out = []
    fs = sorted(paths, key=mtime, reverse=True)[:30]
    for f in fs:
        st = os.stat(f)
        title = None
        if titles:
            try:
                with open(f, "rb") as h:
                    for n, line in enumerate(h):
                        if n > 60:
                            break
                        try:
                            r = json.loads(line)
                        except Exception:
                            continue
                        m = r.get("message") if isinstance(r.get("message"), dict) else None
                        if m and isinstance(m.get("content"), list):
                            for b in m["content"]:
                                if isinstance(b, dict) and b.get("type") == "tool_use" and isinstance(b.get("input"), dict) and b["input"].get("description"):
                                    title = title or redact_text(str(b["input"]["description"]))
                        if m and m.get("role") == "user" and not r.get("isMeta"):
                            t = (text_of(m.get("content")) or "").strip()
                            if t and not t.startswith("<"):
                                title = title or first_line(redact_text(t), 100)
                        if title:
                            break
            except Exception:
                pass
        out.append({"id": os.path.basename(f)[6:-6], "file": f, "title": title or "Subagent",
                    "updated": int(st.st_mtime), "active": subagent_active(f, st, now), "kb": st.st_size // 1024})
    return out


def subagent_active(f, st, now):
    """A subagent is working when its log changed in the last two minutes, or when its last step is
    a tool call still waiting on its result (a long build, a CI wait, a test run writes nothing to
    the log until it returns). One whose turn has ended is not, however recently it wrote."""
    # Claude records a finished subagent in the meta file beside its log; that is final.
    try:
        with open(f[:-len(".jsonl")] + ".meta.json") as mf:
            if json.load(mf).get("finished"):
                return False
    except Exception:
        pass
    pending = set()
    ended = False
    try:
        with open(f, "rb") as h:
            h.seek(max(0, st.st_size - 262144))
            for line in h:
                try:
                    r = json.loads(line)
                except Exception:
                    continue
                m = r.get("message") if isinstance(r.get("message"), dict) else None
                if not m:
                    continue
                if m.get("role") == "assistant":
                    ended = m.get("stop_reason") == "end_turn"
                if isinstance(m.get("content"), list):
                    for b in m["content"]:
                        if not isinstance(b, dict):
                            continue
                        if b.get("type") == "tool_use" and b.get("id"):
                            pending.add(b["id"])
                            ended = False
                        elif b.get("type") == "tool_result":
                            pending.discard(b.get("tool_use_id"))
    except Exception:
        return now - st.st_mtime < 120
    if pending:
        # A call that has waited more than six hours is a stale log, not work.
        return now - st.st_mtime < 6 * 3600
    return (not ended) and now - st.st_mtime < 120


def claude_tmp():
    """Claude Code's per-user folder for task output (/tmp/claude-<uid>)."""
    return os.path.join("/tmp", "claude-%d" % os.getuid())


def claude_task_dir(cwd, log):
    sid = os.path.basename(os.path.splitext(log)[0])
    slug = re.sub(r"[^A-Za-z0-9]", "-", cwd)
    return os.path.join(claude_tmp(), slug, sid, "tasks")


TASK_NOTE = re.compile(r"<task-notification>(.*?)</task-notification>", re.S)
TASK_EXIT = re.compile(r"exit code (-?\d+)")


def task_notes(text, out):
    """2.2.15: Claude's end-of-task notes (<task-notification> with <task-id>, <status> and an exit code in
    <summary>) into out[task id] = (status, exit code or None). The last note for a task wins."""
    for body in TASK_NOTE.findall(text or ""):
        tid = re.search(r"<task-id>([A-Za-z0-9_-]+)</task-id>", body)
        if not tid:
            continue
        st = re.search(r"<status>([a-z_]+)</status>", body)
        summ = re.search(r"<summary>(.*?)</summary>", body, re.S)
        codes = TASK_EXIT.findall(summ.group(1)) if summ else []
        out[tid.group(1)] = (st.group(1) if st else "completed", int(codes[-1]) if codes else None)


def claude_tasks(cwd, log, open_files, titles=True):
    tdir = claude_task_dir(cwd, log)
    # 2.2.15: a subagent's task output is a link to its log, listed with the subagents, so only real
    # files (shells and monitors) are tasks here; before, links crowded shells out of the newest 20.
    fs = sorted((f for f in glob.glob(os.path.join(tdir, "*.output")) if not os.path.islink(f)),
                key=mtime, reverse=True)[:20]
    if not fs:
        return []
    # What each task is, from the session log: a background tool call and the id its result names.
    what = {}
    cmds = {}
    notes = {}
    if titles:
        try:
            size = os.path.getsize(log)
            with open(log, "rb") as h:
                h.seek(max(0, size - 4_000_000))
                uses = {}
                commands = {}
                for line in h:
                    if b"<task-notification>" in line:
                        try:
                            task_notes(line.decode("utf-8", "replace").replace("\\n", "\n"), notes)
                        except Exception:
                            pass
                    if b"tool_use" not in line and b"tool_result" not in line:
                        continue
                    try:
                        r = json.loads(line)
                    except Exception:
                        continue
                    m = r.get("message") if isinstance(r.get("message"), dict) else None
                    if not m or not isinstance(m.get("content"), list):
                        continue
                    tur = r.get("toolUseResult") if isinstance(r.get("toolUseResult"), dict) else {}
                    for b in m["content"]:
                        if not isinstance(b, dict):
                            continue
                        if b.get("type") == "tool_use" and isinstance(b.get("input"), dict):
                            i = b["input"]
                            # The row's title is masked before it is shortened (codex final review P1 2).
                            # With no description the title is the command, masked like the row's command field
                            # (mask_shell: --token VALUE, --password VALUE), never more weakly (final review round 2).
                            if i.get("description"):
                                uses[b.get("id")] = redact_text(str(i["description"]))
                            elif isinstance(i.get("command"), str) and i["command"]:
                                uses[b.get("id")] = first_line(mask_shell(i["command"], 4000), 100)
                            else:
                                uses[b.get("id")] = first_line(redact_text(str(i.get("prompt") or b.get("name"))), 100)
                            if isinstance(i.get("command"), str):
                                commands[b.get("id")] = i["command"]
                        elif b.get("type") == "tool_result":
                            t = text_of(b.get("content")) or ""
                            ids = re.findall(r"(?:ID|id)[:\s]+([a-z0-9]{6,})", t)
                            if isinstance(tur.get("backgroundTaskId"), str):
                                ids.append(tur["backgroundTaskId"])
                            for tid in ids:
                                if b.get("tool_use_id") in uses:
                                    what[tid] = uses[b["tool_use_id"]]
                                if b.get("tool_use_id") in commands:
                                    cmds[tid] = commands[b["tool_use_id"]]
        except Exception:
            pass
    out = []
    for f in fs:
        # A task file deleted between the glob and the read is gone; skip it.
        try:
            st = os.stat(f)
        except OSError:
            continue
        tid = os.path.basename(f)[:-7]
        running = os.path.realpath(f) in open_files
        row = {"id": tid, "file": f, "title": what.get(tid) or "Background task " + tid,
               "updated": int(st.st_mtime), "running": running, "kb": st.st_size // 1024}
        if tid in cmds:
            # The whole command, one line, masked like a command line (the phone ellipsizes it).
            row["command"] = re.sub(r"\s*[\r\n]+\s*", " ", mask_shell(cmds[tid], 4000))
        if tid in notes and not running:
            row["status"], row["exit"] = notes[tid]
        out.append(row)
    return out


def shell_outputs(procs, tdir):
    """2.2.15: a background shell Claude Code started writes its output (fd 1) to its task's .output file;
    that file, when it is in this session's own tasks folder, is the shell's terminal output."""
    real = os.path.realpath(tdir) + os.sep
    for p in procs:
        if "shell" not in p:
            continue
        try:
            f = os.path.realpath("/proc/%d/fd/1" % p["pid"])
        except Exception:
            continue
        if f.startswith(real) and f.endswith(".output") and os.sep not in f[len(real):]:
            p["output"] = f


def open_files_of(pids):
    out = set()
    for pid in pids:
        try:
            for fd in os.listdir("/proc/%d/fd" % pid):
                try:
                    out.add(os.path.realpath("/proc/%d/fd/%s" % (pid, fd)))
                except Exception:
                    pass
        except Exception:
            pass
    return out


def pane_work(pane, agent, cwd, session=""):
    agent = reader_kind(agent)
    now = time.time()
    procs, pids = pane_procs(pane)
    work = {"ok": True, "active_procs": active_shells(procs, agent), "subagents": [], "tasks": []}
    if agent == "claude" and cwd:
        log = claude_work_log(cwd, session, agent_pid(procs, agent))
        if log:
            directory = os.path.join(os.path.splitext(log)[0], "subagents")
            try:
                paths = [os.path.join(directory, name) for name in os.listdir(directory)
                         if name.startswith("agent-") and name.endswith(".jsonl")]
                work["subagents"] = claude_subagents(log, now, paths=paths)
                work["subagents_verified"] = True
            except OSError:
                # A missing or unreadable metadata directory is not evidence of zero agents.
                pass
            work["tasks"] = claude_tasks(cwd, log, open_files_of(pids))
            shell_outputs(work["active_procs"], claude_task_dir(cwd, log))
    return work


# Long-lived helpers an agent starts on demand, which are not work in progress: language servers,
# MCP servers, file watchers and key agents. Matched on the masked command line. Kept in step with
# HELPER in Work.kt.
HELPER_RE = re.compile(
    r"language[-_ ]?server|langserver|\blsp\b|pyright|pylsp|gopls|rust-analyzer|clangd|jdtls|tsserver|"
    r"eslint_d|biome|\bmcp\b|mcp[-_]|[-_]mcp\b|mcpproxy|watchman|ssh-agent|gpg-agent|dbus-|app-server|codex-code-mode-host|daemon",
    re.I)


def agent_pid(procs, agent):
    if not agent:
        return None
    a = agent.lower()
    # The agent's name as a whole word (1.3.0, from a code review: as a substring, "pi" matched pip
    # and pigz); "kiro-cli" and "vibe-rs" still match.
    word = re.compile(r"(?<![a-z0-9])" + re.escape(a) + r"(?![a-z0-9])")
    ok = [p for p in procs if not HELPER_RE.search(p["cmd"])]
    cand = [p for p in ok if word.search(p["name"].lower())]
    if not cand and a not in ("claude", "kiro", "opencode"):
        cand = [p for p in ok if p["name"] in ("node", "bun", "deno", "python", "python3")
                and word.search(p["cmd"].lower()) and "agent-startup" not in p["cmd"]]
    return min(cand, key=lambda p: p["depth"])["pid"] if cand else None


def active_shells(procs, agent):
    """Live work below a known agent, not the pane shell or resident runtime."""
    root = agent_pid(procs, agent)
    if root is None:
        return []
    parents = {root}
    runtime = set()
    def detached(p, name):
        return p["name"] == name and p.get("sid") == p["pid"] and p.get("tty") == 0
    if agent == "opencode":
        runtime.update(p["pid"] for p in procs if p["ppid"] == root and detached(p, "opencode"))
    elif agent == "kiro":
        def bundled(p, name):
            cmd = p.get("cmd", "").partition(" ")[0]
            return p["name"] == name and re.fullmatch(
                r"(?:.*/)?kiro-cli/(?:runtime/[^/]+/)?" + name, cmd)
        bun = {p["pid"] for p in procs if p["ppid"] == root and p["name"] == "bun"}
        for p in procs:
            if p["ppid"] in bun and detached(p, "kiro-cli"):
                runtime.update((p["ppid"], p["pid"]))
            elif p["pid"] in bun and bundled(p, "bun"):
                runtime.add(p["pid"])
            elif p["ppid"] in bun and bundled(p, "node"):
                runtime.update((p["ppid"], p["pid"]))
    out = []
    for p in procs:  # tree order: a parent comes before its children
        if p["pid"] in runtime and p["ppid"] in parents:
            parents.add(p["pid"])
        elif p["pid"] != root and p["ppid"] in parents and not HELPER_RE.search(p["cmd"]):
            parents.add(p["pid"])
            out.append(p)
    return out


def count_jobs(rows):
    """Count top-level jobs, using a distinct PGID even after its leader exits.

    Siblings inheriting their parent's PGID are separate jobs. If the parent group
    is unknown, keep the conservative live-leader rule for older rows.
    """
    pids = {p["pid"] for p in rows}
    keys = set()
    for p in rows:
        if p["ppid"] in pids:
            continue
        g = p.get("pgid")
        parent_g = p.get("parent_pgid")
        dedicated = g and (g != parent_g if parent_g else g in pids)
        keys.add(("g", g) if dedicated else ("p", p["pid"]))
    return len(keys)


def work_counts(panes):
    """For the cards: running subagents per pane (cheap)."""
    now = time.time()
    table = proc_table()
    by_pane = {}
    for pid in table:
        p = pane_of(pid)
        if p:
            by_pane.setdefault(p, set()).add(pid)
    out = {}
    busy = {}
    shells = {}
    for pane, agent, cwd, session in panes:
        agent = reader_kind(agent)
        # The card's count: subagents still running (shells are counted on the agent's own screen).
        # "busy" adds the background tasks and the commands the agent started that still run, for
        # every agent, so an agent herdr calls idle shows as working while any of them is active.
        n = 0
        tasks = 0
        procs = []
        pids = by_pane.get(pane, set())
        try:
            procs, _ = pane_procs(pane, table, pids)
            shells[pane] = count_jobs(active_shells(procs, agent))
        except Exception:
            shells[pane] = 0
        if agent == "claude" and cwd:
            try:
                log = claude_work_log(cwd, session, agent_pid(procs, agent))
                if log:
                    n = sum(1 for s in claude_subagents(log, now, titles=False) if s["active"])
                    tasks = sum(1 for t in claude_tasks(cwd, log, open_files_of(pids), titles=False) if t["running"])
            except OSError:
                pass
        out[pane] = n
        busy[pane] = n + tasks + shells[pane]
    return {"ok": True, "counts": out, "busy": busy, "shells": shells}


def task_output_path(path):
    """2.2.15: [path] when it is a Claude task output file of this user (/tmp/claude-<uid>/<project>/<session>/
    tasks/<id>.output, a regular file, not a link), else None. Nothing else is ever read as task output."""
    root = os.path.realpath(claude_tmp()) + os.sep
    real = os.path.realpath(path)
    if os.path.normpath(path) != path or os.path.islink(path) or not real.startswith(root) or not real.endswith(".output"):
        return None
    parts = real[len(root):].split(os.sep)
    if len(parts) != 4 or parts[2] != "tasks" or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}\.output", parts[3]):
        return None
    return real if os.path.isfile(real) else None


def first_eol(data):
    """The first line end (\n or \r) in data, or -1."""
    ends = [i for i in (data.find(b"\n"), data.find(b"\r")) if i >= 0]
    return min(ends) if ends else -1


def utf8_end(data):
    """The length of [data] without a trailing UTF-8 sequence that is not whole yet (0 to 3 bytes shorter)."""
    n = len(data)
    i = n - 1
    while i >= 0 and n - i <= 4 and 0x80 <= data[i] <= 0xBF:
        i -= 1
    if i < 0 or n - i > 4:
        return n
    lead = data[i]
    need = 2 if 0xC0 <= lead <= 0xDF else 3 if 0xE0 <= lead <= 0xEF else 4 if 0xF0 <= lead <= 0xF7 else 1
    return i if n - i < need else n


def utf8_start(data):
    """How many bytes at the front of [data] are the end of a UTF-8 sequence that began earlier (0 to 3)."""
    i = 0
    while i < min(3, len(data)) and 0x80 <= data[i] <= 0xBF:
        i += 1
    return i


def secret_spans(t):
    """(match start, start, end) of every part of [t] that redact_text would replace, found on [t] itself."""
    spans = []
    for rx, rep, keep in SECRET_TEXT:
        if rx is KEY_VALUE:
            spans.extend((m.start(), m.end(2), end) for m, end in key_value_matches(t))
            continue
        for m in rx.finditer(t):
            spans.append((m.start(), m.end(keep) if keep else m.start(), m.end()))
    return spans



TAIL_CONTEXT = 1024
PEM_LOOKBACK = 16384  # an 8192-bit RSA key is under 7 KB of PEM text
PEM_BEGIN_B = re.compile(rb"-----BEGIN [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----")
PEM_END_B = re.compile(rb"-----END [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----")
PEM_END = re.compile(r"-----END [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----")


def in_pem_block(path, start):
    """True when byte [start] of [path] is inside a PEM private key: a BEGIN line in the 16 KB before it with no
    END line after that BEGIN."""
    with open(path, "rb") as f:
        f.seek(max(0, start - PEM_LOOKBACK))
        before = f.read(start - max(0, start - PEM_LOOKBACK))
    last = None
    for last in PEM_BEGIN_B.finditer(before):
        pass
    return last is not None and not PEM_END_B.search(before, last.end())


def redact_read(path, start, end, data):
    """[data] (the file's bytes from [start] to [end]) decoded and masked, conservatively at a cut mid-line.

    2.2.15 (review r4 NOTE 2): a read normally starts and ends on a line end, so a secret is never split between
    two reads. Two kinds of read do not: a line of 16 KB or more with no line end, and an unfinished line sent by
    the 5 s quiet rule; the next read then starts mid-line. Each read is masked on its own, and the phone skips a
    value that is already masked (password=h became password=•••), so the tail of the value ("unter2") would show.
    The choice here: a read that starts mid-line is masked together with the rest of its line before it (up to
    1 KB, read again from the file), so a key=value, Bearer or sk- token cut at the read edge is still matched,
    and only the masked new part is returned. When the cut is also inside a word (no space before it), the word's
    first part is in the earlier read, so its kind cannot be known: the leading word is masked whatever it is.
    At the other edge, a "before" page that ends mid-word masks its last word the same way, and a read that ends
    on a line still open at the end of the file (the quiet rule, or a 16 KB word) masks its last word when that
    word, if it went on, would be a secret (Bearer tok, password=hun, sk-ant-ab): a prompt such as "Password:"
    still shows. This costs a word of ordinary output only on those rare cuts, and never shows part of a secret."""
    text = data.decode("utf-8", "replace")
    if start > 0 and text and in_pem_block(path, start):
        # The read starts inside a PEM private key whose BEGIN line an earlier read had: its body up to the END
        # line (or all of this read) is masked, so a key written over several reads never shows in part.
        # The END line may itself be cut at the read edge: it is looked for with the rest of its line before it.
        with open(path, "rb") as f:
            f.seek(max(0, start - 64))
            head = f.read(start - max(0, start - 64))
        head = head[max(head.rfind(b"\n"), head.rfind(b"\r")) + 1:]
        head = head[utf8_start(head):].decode("utf-8", "replace")
        m = PEM_END.search(head + text)
        cut = max(0, m.start() - len(head)) if m else len(text)
        if cut:
            text = "•••\n" + text[cut:] if m else "•••"
    ctx = b""
    if start > 0 and data:
        with open(path, "rb") as f:
            f.seek(max(0, start - TAIL_CONTEXT))
            ctx = f.read(start - max(0, start - TAIL_CONTEXT))
        ctx = ctx[max(ctx.rfind(b"\n"), ctx.rfind(b"\r")) + 1:]
        ctx = ctx[utf8_start(ctx):]
    after = b""
    if data and data[-1:] not in (b"\n", b"\r", b" ", b"\t"):
        with open(path, "rb") as f:
            f.seek(end)
            after = f.read(1)
    ends = (b"\n", b"\r", b" ", b"\t")
    open_end = bool(data) and data[-1:] not in ends and after == b""
    if not ctx and not open_end and after in (b"",) + ends:
        return redact_text(text)
    left = ctx.decode("utf-8", "replace")
    joined = left + text
    n = len(left)
    hide = bytearray(len(text))
    for m0, s, e in secret_spans(joined) if ctx else ():
        if m0 < n < e:  # a match that crosses the read edge; those wholly in [text] are left to redact_text below
            a = max(s, n) - n
            hide[a:e - n] = b"\x01" * (e - n - a)
    if ctx and not ctx[-1:].isspace():
        m = re.match(r"\S+", text)
        if m:
            hide[:m.end()] = b"\x01" * m.end()
    last = re.search(r"\S+\Z", text)
    if last and after not in (b"",) + ends:
        hide[last.start():] = b"\x01" * (len(text) - last.start())
    elif last and open_end:
        # The last word may not be finished: mask it when it would be (part of) a secret if it went on.
        probe = joined + "X" * 40 + "@"
        for _, s, e in secret_spans(probe):
            if s < len(joined) and e > len(joined):
                a = max(s, n + last.start()) - n
                hide[a:] = b"\x01" * (len(text) - a)
    out, pos = [], 0
    for m in re.finditer(b"\x01+", bytes(hide)):
        out.append(text[pos:m.start()])
        out.append("•••")
        pos = m.end()
    out.append(text[pos:])
    return redact_text("".join(out))


def tail_file(path, offset, before=-1):
    """New bytes of a background task's output since [offset] (the last 64 KB the first time). With
    [before] >= 0 (2.2.15, paging back), the 64 KB that end there instead. Secret-looking tokens masked.
    [start] and [next] are byte offsets in the file, and every read begins and ends on a whole UTF-8
    character, so the phone can join pages of non-ASCII output by these offsets exactly."""
    path = task_output_path(path)
    if not path:
        return {"ok": False, "why": "not a task output file"}
    size = os.path.getsize(path)
    if before >= 0:
        end = min(before, size)
        start = max(0, end - 65536)
        with open(path, "rb") as f:
            f.seek(start)
            data = f.read(end - start)
        if start > 0:
            # The page starts on a whole line too (else on a whole character).
            nl = first_eol(data)
            skip = nl + 1 if 0 <= nl < len(data) - 1 else utf8_start(data)
            data = data[skip:]
            start += skip
        return {"ok": True, "text": redact_read(path, start, end, data), "start": start, "next": end, "size": size, "cut": start > 0}
    start = offset if 0 <= offset <= size else max(0, size - 65536)
    if offset < 0:
        start = max(0, size - 65536)
    with open(path, "rb") as f:
        f.seek(start)
        data = f.read(262144)
    # Whole lines only, so a secret is never split between two reads (each read is masked on its own):
    # a first read starts after a newline, and a read ends at its last newline. A line still being
    # written waits for the next read, unless the file has been quiet for 5 s or it is over 16 KB.
    # A carriage return counts as a line end too (progress bars redraw a line with \r).
    if start > 0 and offset < 0:
        nl = first_eol(data)
        skip = nl + 1 if 0 <= nl < len(data) - 1 else utf8_start(data)
        data = data[skip:]
        start += skip
    end = max(data.rfind(b"\n"), data.rfind(b"\r"))
    if end >= 0:
        data = data[:end + 1]
    else:
        quiet = time.time() - os.path.getmtime(path) >= 5
        if len(data) < 16384 and not quiet:
            data = b""
        elif not quiet:
            # A long line still being written: send it up to its last space, so the word being written (perhaps
            # a token) waits for the next read whole, unless that word is itself over 4 KB.
            sp = max(data.rfind(b" "), data.rfind(b"\t"))
            if sp >= 0 and len(data) - sp <= 4096:
                data = data[:sp + 1]
        data = data[:utf8_end(data)]
    return {"ok": True, "text": redact_read(path, start, start + len(data), data), "start": start, "next": start + len(data), "size": size, "cut": start > 0 and offset < 0}


def stop_proc(pane, pid, sig):
    """Stops a process in [pane] and everything under it, children first. Refuses a pid in another pane."""
    import signal
    table = proc_table()
    if pid not in table or pane_of(pid) != pane:
        return {"ok": False, "why": "That process is no longer running in this pane."}
    kids = {}
    for p, (pp, *_) in table.items():
        kids.setdefault(pp, []).append(p)
    order = []

    def walk(p):
        for c in kids.get(p, []):
            walk(c)
        order.append(p)

    walk(pid)
    s = signal.SIGKILL if sig == "KILL" else signal.SIGTERM
    sent = 0
    for p in order:
        if pane_of(p) != pane:
            continue
        try:
            os.kill(p, s)
            sent += 1
        except Exception:
            pass
    return {"ok": True, "sent": sent}


# ---- Git status for the cards, and search across sessions -------------------------------------

def git_status(cwds):
    """Branch, changed files, and commits ahead or behind its upstream, for each folder that is a repo."""
    import subprocess
    out = {}
    for cwd in cwds:
        try:
            r = subprocess.run(["git", "-C", cwd, "status", "--porcelain=v2", "--branch", "--untracked-files=normal"],
                               capture_output=True, text=True, timeout=8)
        except Exception:
            continue
        if r.returncode != 0:
            continue
        info = {"branch": None, "changed": 0, "ahead": 0, "behind": 0}
        for line in r.stdout.splitlines():
            if line.startswith("# branch.head "):
                info["branch"] = line[14:].strip()
            elif line.startswith("# branch.ab "):
                m = re.match(r"# branch.ab \+(\d+) -(\d+)", line)
                if m:
                    info["ahead"], info["behind"] = int(m.group(1)), int(m.group(2))
            elif line and line[0] in "12u?":
                info["changed"] += 1
        out[cwd] = info
    return {"ok": True, "git": out}


def search_sessions(query, limit=60):
    """Messages matching [query] (case-insensitive) in every agent's logs on this computer, newest first."""
    q = query.lower()
    hits = []

    def scan(agent, f):
        # Line by line, so a very large log (hundreds of MB) is searched too; the first match wins.
        try:
            st = os.stat(f)
            h = open(f, "rb")
        except Exception:
            return
        qb = q.encode()
        with h:
            for line in h:
                if qb not in line.lower():
                    continue
                try:
                    r = json.loads(line)
                except Exception:
                    continue
                m = r.get("message") if isinstance(r.get("message"), dict) else None
                p = r.get("payload") if isinstance(r.get("payload"), dict) else None
                d = r.get("data") if isinstance(r.get("data"), dict) else None
                role = (m or p or {}).get("role") or r.get("type")
                text = text_of((m or p or d or r).get("content")) or ""
                i = text.lower().find(q)
                if i < 0:
                    continue
                snip = text[max(0, i - 60): i + len(q) + 100].replace("\n", " ")
                hits.append({"agent": agent, "ref": f, "when": int(st.st_mtime), "title": first_user_text(f), "role": role, "snippet": snip})
                return

    roots = [("claude", os.path.join(HOME, ".claude", "projects", "*", "*.jsonl")),
             ("codex", os.path.join(HOME, ".codex", "sessions", "*", "*", "*", "*.jsonl")),
             ("pi", os.path.join(HOME, ".pi", "agent", "sessions", "*", "*.jsonl")),
             ("omp", os.path.join(HOME, ".omp", "agent", "sessions", "*", "*.jsonl")),
             ("grok", os.path.join(HOME, ".grok", "sessions", "*", "*", "chat_history.jsonl")),
             ("copilot", os.path.join(HOME, ".copilot", "session-state", "*", "events.jsonl"))]
    deadline = time.time() + 25
    for agent, pattern in roots:
        for f in sorted(glob.glob(pattern), key=mtime, reverse=True)[:400]:
            if time.time() > deadline:
                break
            scan(agent, f)
    # OpenCode and Hermes keep sessions in SQLite.
    like = "%" + query.replace("%", "") + "%"
    for agent, db, sql in (
            ("hermes", os.path.join(HOME, ".hermes", "state.db"),
             "select s.id, s.title, coalesce(s.last_activity_at, s.started_at), m.content from messages m join sessions s on s.id = m.session_id "
             "where m.content like ? order by m.id desc limit 40"),):
        if os.path.isfile(db):
            try:
                c = ro(db)
                for sid, title, when, content in c.execute(sql, (like,)):
                    t = content if isinstance(content, str) else ""
                    i = t.lower().find(q)
                    hits.append({"agent": agent, "ref": sid, "db": db, "when": int(when or 0), "title": title,
                                 "role": None, "snippet": t[max(0, i - 60): i + len(q) + 100].replace("\n", " ")})
                c.close()
            except Exception:
                pass
    hits.sort(key=lambda h: h["when"], reverse=True)
    return {"ok": True, "hits": hits[:limit]}

# ---- 2.3.1: "Search chats", over the current chat log of each pane -----------------------------

FIND_MIN = 3
FIND_PAGES = 8          # reads of one log, newest first, TAIL_BYTES (1.5 MB) each
FIND_PER_PANE = 10
FIND_MOST = 100
FIND_SECONDS = 20
FIND_BEFORE, FIND_AFTER = 60, 100


def fold(s):
    """Lower case, character for character, so a place found in it is the same place in [s]."""
    return "".join(c if len(c.lower()) != 1 else c.lower() for c in s)


def find_page(st):
    """One more read of a session with the chat's own reader: (items, the cursor of the read before it or None, more, cursor, title)."""
    LIVE.clear()
    LIVE.update(st["live"])
    PIN.clear()
    if st.get("pin_sid") and st.get("db"):
        PIN["pin_sid"], PIN["db"] = st["pin_sid"], st["db"]
    elif st.get("pin"):
        PIN["pin"] = st["pin"]
    elif st["cur"].get("file"):
        PIN["pin"] = st["cur"]["file"]
    res = READERS[st["agent"]](st["cwd"], dict(st["cur"]))
    if res is None:
        raise LookupError("no session log found for its folder")
    ncur, more = res.get("cur") or {}, bool(res.get("more"))
    path, start = ncur.get("file"), ncur.get("start")
    older = None
    if more and path and isinstance(start, int) and 0 < start < st["cur"].get("earlier", start + 1):
        older = {"file": path, "earlier": start}
    return res["items"], older, more, ncur, res.get("title")


def find_chats(ask):
    """Messages of the user and of each agent (not tool output) holding the text [ask]["q"], in the current chat log of
    each pane in [ask]["panes"]. Plain text, without regard to case. Each log is read newest first, one part for every
    pane before the next part for any, and nothing is written."""
    q = fold(str(ask.get("q") or ""))
    if len(q) < FIND_MIN:
        return {"ok": False, "why": "type at least %d characters" % FIND_MIN}
    if ask.get("past"):
        return find_past_chats(ask)
    deadline = time.time() + ask.get("seconds", FIND_SECONDS)
    hits, more, unread, todo = [], [], [], []
    for p in ask.get("panes") or []:
        agent, cwd = reader_kind(p.get("agent")), p.get("cwd") or ""
        if agent not in READERS or not cwd:
            unread.append({"pane": p.get("id"), "why": "no log the app can read"})
            continue
        todo.append({"id": p.get("id"), "agent": agent, "cwd": cwd.rstrip("/") or "/", "sid": p.get("sid") or "",
                     "cur": {}, "live": None, "found": 0})
    for page in range(ask.get("pages", FIND_PAGES)):
        for st in list(todo):
            if time.time() >= deadline:
                break
            try:
                if st["live"] is None:
                    try:
                        st["live"] = live_session(st["agent"], st["cwd"], st["id"], st["sid"]) or {}
                    except Exception:
                        st["live"] = {}
                    if not st["live"] and st["sid"]:
                        st["live"] = {"unwritten": st["sid"]}
                items, older, st_more, _ncur, _title = find_page(st)
            except Exception as e:
                todo.remove(st)
                if st["cur"]:
                    more.append(st["id"])  # its newest part was searched
                else:
                    why = str(e) if isinstance(e, LookupError) else "its log could not be read (%s)" % type(e).__name__
                    unread.append({"pane": st["id"], "why": why})
                continue
            over = False
            for it in reversed(items):
                if it.get("t") not in ("user", "text") or not isinstance(it.get("text"), str):
                    continue
                # Masked before the cut, so a secret split by it can't slip past the patterns.
                text = redact_text(it["text"])
                i = fold(text).find(q)
                if i < 0:
                    continue
                if st["found"] >= FIND_PER_PANE:
                    over = True
                    break
                st["found"] += 1
                cut = lambda a, b: " ".join(text[a:b].split("\n")).encode("utf-8", "replace").decode("utf-8")
                hits.append({"pane": st["id"], "k": it["k"], "ts": it.get("ts"), "who": "user" if it["t"] == "user" else "agent",
                             "before": cut(max(0, i - FIND_BEFORE), i), "match": cut(i, i + len(q)),
                             "after": cut(i + len(q), i + len(q) + FIND_AFTER)})
            if older and not over:
                st["cur"] = older
            else:
                todo.remove(st)
                if over or st_more:
                    more.append(st["id"])
    for st in todo:
        if st["cur"]:
            more.append(st["id"])
        else:
            unread.append({"pane": st["id"], "why": "the search ran out of time"})
    LIVE.clear()
    PIN.clear()
    hits.sort(key=lambda h: h["ts"] or 0, reverse=True)
    return {"ok": True, "hits": hits[:FIND_MOST], "capped": len(hits) > FIND_MOST, "more": more, "unread": unread}


# ---- The second pass: earlier sessions of the same agent in the same folder ------------------------

PAST_SECONDS = 2.0          # reading budget, checked between parts so one part may finish
PAST_MOST = 50              # past hits across the whole request
PAST_BYTES = 200 * 1024 * 1024


def session_key(cur):
    """Identity of the session a reader is showing, from its cursor."""
    if not isinstance(cur, dict):
        return None
    if cur.get("db") and cur.get("sid"):
        return ("s", cur["db"], cur["sid"])
    if cur.get("file"):
        return ("f", cur["file"])
    if cur.get("sid"):
        return ("s", "", cur["sid"])  # Hermes keeps one database
    return None


def listed_key(s, agent):
    """Identity of a session from list_sessions, in the same form as session_key."""
    if s.get("db"):
        return ("s", s["db"], s["ref"])
    if agent == "hermes":
        return ("s", "", s["ref"])
    return ("f", s["ref"])


def part_bytes(cur, ncur, items):
    """How much one read took, for the 200 MB bound."""
    if cur.get("earlier") and isinstance(ncur.get("start"), int):
        return abs(cur["earlier"] - ncur["start"])
    if ncur.get("file") == cur.get("file") and isinstance(ncur.get("off"), int):
        return max(0, ncur["off"] - (cur.get("off") or 0))
    return min(TAIL_BYTES, sum(len(str(i)) for i in items))


def live_identities(panes):
    """Sessions the requested panes are showing now (2.3.8): never listed as past sessions."""
    out = set()
    for p in panes:
        agent, cwd = reader_kind(p.get("agent")), (p.get("cwd") or "").rstrip("/") or "/"
        if agent not in READERS or not cwd:
            continue
        live = {}
        try:
            live = live_session(agent, cwd, p.get("id"), p.get("sid") or "") or {}
        except Exception:
            pass
        try:
            _items, _older, _more, cur, _title = find_page({"agent": agent, "cwd": cwd, "cur": {}, "live": live})
        except Exception:
            cur = {}
        key = session_key(cur)
        if key:
            out.add((agent, cwd, key))
        if live.get("db"):
            out.add((agent, cwd, ("s", live["db"], live.get("sid") or live.get("ref"))))
        elif live.get("ref"):
            out.add((agent, cwd, ("f", live["ref"])))
    LIVE.clear()
    PIN.clear()
    return out


def find_past_chats(ask):
    """Messages of the user and of each agent in the earlier sessions of the requested panes, newest first.
    The same agent and folder only, each session once, live sessions of the request left out. Only reads."""
    q = fold(str(ask.get("q") or ""))
    if len(q) < FIND_MIN:
        return {"ok": False, "why": "type at least %d characters" % FIND_MIN}
    deadline = time.time() + float(ask.get("seconds", PAST_SECONDS))
    max_bytes = ask.get("bytes", PAST_BYTES)
    max_hits = ask.get("most", PAST_MOST)
    pages = ask.get("pages", FIND_PAGES)
    panes = ask.get("panes") or []
    live = live_identities(panes)
    pairs, seen_pairs = [], set()
    pane_for = {}
    for p in panes:
        agent, cwd = reader_kind(p.get("agent")), (p.get("cwd") or "").rstrip("/") or "/"
        if agent not in READERS or not cwd:
            continue
        k = (agent, cwd)
        if k not in seen_pairs:
            seen_pairs.add(k)
            pairs.append(k)
            pane_for[k] = p.get("id")
    sessions, seen = [], set()
    agy = False
    for agent, cwd in pairs:
        if agent == "agy":
            agy = True
            continue
        try:
            listed = list_sessions(agent, cwd)
        except Exception:
            continue
        for s in listed:
            key = listed_key(s, agent)
            whole = (agent, cwd, key)
            if key is None or whole in seen or whole in live:
                continue
            seen.add(whole)
            sessions.append((agent, cwd, s))
    sessions.sort(key=lambda x: x[2].get("when") or 0, reverse=True)
    hits, read_bytes, searched, stop = [], 0, 0, None
    for idx, (agent, cwd, s) in enumerate(sessions):
        if stop:
            break
        pin = {"pin_sid": s["ref"], "db": s["db"]} if s.get("db") else {"pin": s["ref"]}
        st = dict({"agent": agent, "cwd": cwd, "cur": {}, "live": {}}, **pin)
        per_session, did = 0, False
        title = s.get("title")
        for page in range(pages):
            if time.time() >= deadline or read_bytes >= max_bytes or len(hits) >= max_hits:
                stop = "time" if time.time() >= deadline else ("bytes" if read_bytes >= max_bytes else "hits")
                break
            try:
                items, older, st_more, ncur, ptitle = find_page(st)
            except Exception:
                break  # a vanished file or broken session never fails the whole search
            did = True
            if isinstance(ptitle, str) and ptitle:
                title = ptitle
            read_bytes += part_bytes(st["cur"], ncur, items)
            over = False
            for it in reversed(items):
                if it.get("t") not in ("user", "text") or not isinstance(it.get("text"), str):
                    continue
                text = redact_text(it["text"])
                i = fold(text).find(q)
                if i < 0:
                    continue
                if per_session >= FIND_PER_PANE:
                    over = True
                    break
                per_session += 1
                cut = lambda a, b: " ".join(text[a:b].split("\n")).encode("utf-8", "replace").decode("utf-8")
                hits.append({"pane": pane_for[(agent, cwd)], "k": it["k"],
                             "ts": it.get("ts"), "who": "user" if it["t"] == "user" else "agent",
                             "before": cut(max(0, i - FIND_BEFORE), i), "match": cut(i, i + len(q)),
                             "after": cut(i + len(q), i + len(q) + FIND_AFTER),
                             "ref": s["ref"], "db": s.get("db"),
                             "title": redact_text(title) if isinstance(title, str) else title,
                             "agent": agent, "cwd": cwd, "when": s.get("when")})
                if len(hits) >= max_hits:
                    over = True
                    stop = "hits"
                    break
            if over or not older or not st_more:
                break
            st["cur"] = older
        if did:
            searched += 1
    LIVE.clear()
    PIN.clear()
    hits.sort(key=lambda h: h.get("ts") or (h.get("when") or 0) * 1000, reverse=True)
    return {"ok": True, "hits": hits[:max_hits], "capped": len(hits) > max_hits, "more": [], "unread": [],
            "past": {"searched": searched, "total": len(sessions), "stopped": searched if stop else 0,
                     "cut": stop, "agy": agy}}


def main():
    if len(sys.argv) > 2 and sys.argv[1] == "__find__":
        try:
            import base64
            # Base64, so the words reach the program as they were typed, whatever the server's shell or locale.
            done(find_chats(json.loads(base64.b64decode(sys.argv[2]).decode("utf-8"))))
        except Exception as e:
            done({"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])})
    if len(sys.argv) > 3 and sys.argv[1] == "__blob__":
        try:
            fetch_blob(sys.argv[2], sys.argv[3])
        except Exception as e:
            done({"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])})
    if len(sys.argv) > 4 and sys.argv[1] == "__image__":
        try:
            fetch_image(sys.argv[2], sys.argv[3], json.loads(sys.argv[4]))
        except Exception as e:
            done({"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])})
    if len(sys.argv) > 2 and sys.argv[1] == "__git__":
        try:
            done(git_status(json.loads(sys.argv[2])))
        except Exception as e:
            done({"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])})
    if len(sys.argv) > 2 and sys.argv[1] == "__search__":
        try:
            done(search_sessions(sys.argv[2]))
        except Exception as e:
            done({"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])})
    if len(sys.argv) > 2 and sys.argv[1] in ("__work__", "__workcounts__", "__tail__", "__stop__"):
        try:
            mode = sys.argv[1]
            if mode == "__work__":
                done(pane_work(sys.argv[2], (sys.argv[3] if len(sys.argv) > 3 else "").lower(), (sys.argv[4] if len(sys.argv) > 4 else "").rstrip("/"), sys.argv[5] if len(sys.argv) > 5 else ""))
            if mode == "__workcounts__":
                done(work_counts([(p, a.lower(), c.rstrip("/"), sid) for p, a, c, sid in json.loads(sys.argv[2])]))
            if mode == "__tail__":
                done(tail_file(sys.argv[2], int(sys.argv[3]), int(sys.argv[4]) if len(sys.argv) > 4 else -1))
            if mode == "__stop__":
                done(stop_proc(sys.argv[2], int(sys.argv[3]), sys.argv[4] if len(sys.argv) > 4 else "TERM"))
        except Exception as e:
            done({"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])})
    if len(sys.argv) > 3 and sys.argv[1] == "__sessions__":
        try:
            done({"ok": True, "sessions": list_sessions(reader_kind(sys.argv[2]), sys.argv[3].rstrip("/") or "/")})
        except Exception as e:
            done({"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])})
    # Follow mode: the same read, repeated about three times a second for a while, printing one
    # JSON line whenever something changed (the app shows it at once instead of polling).
    follow = 0
    if len(sys.argv) > 1 and sys.argv[1] == "__follow__":
        follow = int(sys.argv[5]) if len(sys.argv) > 5 and sys.argv[5].isdigit() else 120
        sys.argv = [sys.argv[0]] + sys.argv[2:5]
    agent = reader_kind(sys.argv[1] if len(sys.argv) > 1 else "")
    cwd = sys.argv[2] if len(sys.argv) > 2 else ""
    try:
        cur = json.loads(sys.argv[3]) if len(sys.argv) > 3 and sys.argv[3] else {}
    except Exception:
        cur = {}
    # A history view pins one past session; the pin rides in the cursor.
    for k in ("pin", "pin_sid"):
        if cur.get(k):
            PIN[k] = cur[k]
    # SQLite live cursors also carry db. Only an explicit session pin disables live binding.
    if PIN.get("pin_sid") and cur.get("db"):
        PIN["db"] = cur["db"]
    # 2.2.0: the pane and herdr's session id ride in the cursor too, so the live chat follows the
    # session the terminal is really in. Never with a pin (a history view stays on its session).
    pane = cur.pop("pane", None) if isinstance(cur.get("pane"), str) else None
    hsid = cur.pop("hsid", None) if isinstance(cur.get("hsid"), str) else None
    # 2.2.32: the sessions the app saw this pane in, and the live session's log for a Load earlier read.
    chain = [s for s in cur.pop("chain", None) or [] if isinstance(s, str) and SAFE_ID.fullmatch(s)]
    live_log = cur.pop("live", None)
    live = {"at": 0.0, "report": None}

    def refresh_live(force=False):
        if PIN or not pane:
            return
        now = time.time()
        if not force and now - live["at"] < 2.0:
            return
        live["at"] = now
        try:
            found = live_session(agent, cwd.rstrip("/") or "/", pane, hsid or "")
        except Exception:
            found = None
        LIVE.clear()
        if found:
            LIVE.update(found)
        elif hsid:
            LIVE["unwritten"] = hsid
        live["report"] = live_report(found, hsid)

    reader = READERS.get(agent)
    if reader is None or not cwd:
        done({"ok": False, "why": "no log reader for this agent"})
    if follow:
        end_with_the_channel()
        end = time.time() + min(follow, 600)
        first = True
        while time.time() < end:
            refresh_live(first)
            try:
                res = with_earlier(agent, cwd.rstrip("/") or "/", reader(cwd.rstrip("/") or "/", cur), chain, live_log)
            except Exception as e:
                res = {"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])}
            if res is None:
                res = {"ok": False, "why": "no session log found for this folder"}
            if res.get("ok") is False:
                sys.stdout.write(json.dumps(res) + "\n")
                sys.stdout.flush()
                return
            # The computer's clock, so the app can place questions (phone time) among items (1.4.3),
            # and its UTC offset in minutes, for times an agent draws on its screen (2.1.4).
            res.update({"ok": True, "src": agent, "now": int(time.time() * 1000), "tz": tz_minutes()})
            if PIN and isinstance(res.get("cur"), dict):
                res["cur"].update(PIN)
            if live["report"]:
                res["live"] = live["report"]
            if first or res.get("items") or res.get("reset") or res.get("title") or live["report"] != live.get("sent"):
                live["sent"] = live["report"]
                try:
                    sys.stdout.write(json.dumps(res, ensure_ascii=False) + "\n")
                    sys.stdout.flush()
                except BrokenPipeError:
                    return
            if isinstance(res.get("cur"), dict):
                cur = res["cur"]
            first = False
            time.sleep(0.3)
        return
    refresh_live(True)
    try:
        res = with_earlier(agent, cwd.rstrip("/") or "/", reader(cwd.rstrip("/") or "/", cur), chain, live_log)
    except Exception as e:
        done({"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])})
    if res is None:
        done({"ok": False, "why": "no session log found for this folder"})
    res.update({"ok": True, "src": agent, "now": int(time.time() * 1000), "tz": tz_minutes()})
    if live["report"]:
        res["live"] = live["report"]
    if PIN and isinstance(res.get("cur"), dict):
        res["cur"].update(PIN)  # later reads stay on the pinned session
    done(res)


main()
