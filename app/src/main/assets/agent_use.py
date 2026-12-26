"""Token totals per agent from its own session logs, for the Usage screen.

The app sends this script from memory, as it sends transcript.py. It reads only the numbers a log
records: input, cached input, cache write, output and cost. It never reads a message's text, a title,
a path, an account or a key field. Per folder it remembers each log's size, byte place and sums in the
app's own folder on the computer (~/.herdrdroid/usage-state/), and reads only what is new. A first
read does at most a couple of seconds of work and says "counting, older days follow" until it has
read every file; a file shorter than the remembered place starts over.
"""
import glob
import hashlib
import json
import os
import re
import sys
import time

HOME = os.path.expanduser("~")
STATE_DIR = os.path.join(HOME, ".herdrdroid", "usage-state")
DEFAULT_SECONDS = 2.0
CHUNK = 8 * 1024 * 1024
MAXLINE = 8 * 1024 * 1024
DAYS_KEPT = 8  # today and the seven days before it


def done(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False, separators=(",", ":")))
    sys.exit(0)


def mtime(path):
    try:
        return os.path.getmtime(path)
    except OSError:
        return 0


def newest(paths):
    return sorted(paths, key=mtime, reverse=True)


def state_path(agent, cwd):
    """One state file per agent and folder, so two folders never add together (H1)."""
    slug = re.sub(r"[^A-Za-z0-9._-]", "_", agent)
    return os.path.join(STATE_DIR, slug + "-" + hashlib.sha1(cwd.encode("utf-8")).hexdigest()[:16] + ".json")


def load_state(agent, cwd):
    os.makedirs(STATE_DIR, exist_ok=True)
    try:
        with open(state_path(agent, cwd), "r", encoding="utf-8") as f:
            st = json.load(f)
        if not isinstance(st, dict) or not isinstance(st.get("files"), dict):
            st = {"files": {}}
        st.setdefault("ids", {})
        st.setdefault("cwd", {})
        return st
    except Exception:
        return {"files": {}, "ids": {}, "cwd": {}}


def save_state(agent, cwd, st):
    os.makedirs(STATE_DIR, exist_ok=True)
    path = state_path(agent, cwd)
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(st, f, separators=(",", ":"))
    os.replace(tmp, path)


def old_day(day, days=DAYS_KEPT):
    """Whether a "YYYY-MM-DD" day is before the days the app shows."""
    try:
        import datetime
        d = datetime.date.fromisoformat(day)
    except Exception:
        return False
    return d < datetime.date.today() - datetime.timedelta(days=days - 1)


def day_of(r):
    """The local day of a record's own time, "YYYY-MM-DD", or None."""
    v = r.get("timestamp") or r.get("ts") or r.get("createdAt") or r.get("created_at") or r.get("time")
    if isinstance(v, dict):
        v = v.get("created")
    if isinstance(v, (int, float)) and v > 0:
        return time.strftime("%Y-%m-%d", time.localtime(v / 1000.0 if v < 1e11 else v))
    if isinstance(v, str) and v[:4].isdigit():
        try:
            import datetime
            d = datetime.datetime.fromisoformat(v.strip().replace("Z", "+00:00"))
            if d.tzinfo is not None:
                d = d.astimezone()
            return d.strftime("%Y-%m-%d")
        except Exception:
            return None
    return None


def claude_files(cwd):
    """Claude's own session logs and the subagent logs under each session (H2)."""
    slug = re.sub(r"[^A-Za-z0-9]", "-", cwd)
    d = os.path.join(HOME, ".claude", "projects", slug)
    return newest(glob.glob(os.path.join(d, "*.jsonl")) + glob.glob(os.path.join(d, "*", "subagents", "*.jsonl")))


def codex_files(cwd, st):
    """Codex's session logs for [cwd]. The folder is read from each log's first line once and kept (H6)."""
    out = []
    cache = st["cwd"]
    for f in glob.glob(os.path.join(HOME, ".codex", "sessions", "*", "*", "*", "*.jsonl")):
        cw = cache.get(f)
        if cw is None:
            try:
                with open(f, "rb") as fh:
                    head = json.loads(fh.readline() or b"{}")
            except Exception:
                continue
            cw = (head.get("payload") or {}).get("cwd")
            cache[f] = cw
        if cw == cwd:
            out.append(f)
    return newest(out)


def files_for(agent, cwd, st):
    """The session logs of [agent] in [cwd], newest first. Only the folder the agent itself writes."""
    if agent == "claude":
        return claude_files(cwd)
    if agent == "codex":
        return codex_files(cwd, st)
    if agent == "pi" or agent == "omp":
        root = (".pi", "agent") if agent == "pi" else (".omp", "agent")
        names = ["--" + cwd.strip("/").replace("/", "-") + "--"]
        if cwd.startswith(HOME + "/"):
            names.append("-" + cwd[len(HOME) + 1:].replace("/", "-"))
        out = []
        for d in names:
            out += glob.glob(os.path.join(HOME, *root, "sessions", d, "*.jsonl"))
        return newest(out)
    return []


def parse(agent, r, model):
    """(row, id, model, day) for a record, or None. A row is [input, cached, write, output, cost, replies]."""
    if agent == "claude":
        m = r.get("message") if isinstance(r.get("message"), dict) else {}
        u = m.get("usage") if isinstance(m.get("usage"), dict) else None
        if not u:
            return None
        return ([u.get("input_tokens", 0) or 0, u.get("cache_read_input_tokens", 0) or 0,
                 u.get("cache_creation_input_tokens", 0) or 0, u.get("output_tokens", 0) or 0, 0.0, 1],
                m.get("id"), m.get("model") or model, day_of(r))
    if agent == "codex":
        p = r.get("payload") if isinstance(r.get("payload"), dict) else {}
        if r.get("type") != "event_msg" or p.get("type") != "token_count":
            return None
        return (p, None, p.get("model") or model, day_of(r))
    # pi and omp
    m = r.get("message") if isinstance(r.get("message"), dict) else {}
    u = m.get("usage") if isinstance(m.get("usage"), dict) else None
    if not u:
        return None
    cost = u.get("cost") if isinstance(u.get("cost"), dict) else {}
    return ([u.get("input", 0) or 0, u.get("cacheRead", 0) or 0, u.get("cacheWrite", 0) or 0,
             u.get("output", 0) or 0, float(cost.get("total") or 0.0), 1],
            r.get("id"), m.get("model") or model, day_of(r))


def codex_row(p):
    """The four kinds from one codex token_count event, as a delta of the running total (H4)."""
    u = (p.get("info") or {}).get("total_token_usage") or {}
    inp = u.get("input_tokens", 0) or 0
    cached = u.get("cached_input_tokens", 0) or 0
    return [max(0, inp - cached), cached, u.get("cache_write_input_tokens", 0) or 0,
            u.get("output_tokens", 0) or 0, 0.0, 1]


def process_line(agent, path, line, fst, st):
    if not line.strip():
        return
    try:
        r = json.loads(line)
    except Exception:
        return
    if not isinstance(r, dict):
        return
    model = fst.get("model")
    for holder in (r.get("payload"), r.get("message")):
        if isinstance(holder, dict) and holder.get("model"):
            model = holder["model"]
    if agent == "codex" and model is None:
        p = r.get("payload") if isinstance(r.get("payload"), dict) else {}
        state = p.get("state") if isinstance(p.get("state"), dict) else {}
        collab = state.get("collaboration_mode") if isinstance(state.get("collaboration_mode"), dict) else {}
        model = collab.get("model") or (p.get("model_config") or {}).get("model")
    fst["model"] = model
    got = parse(agent, r, model)
    if got is None:
        return
    row, rid, rmodel, day = got
    if agent == "codex":
        p, rid, rmodel, day = got
        prev = fst.get("prev")
        cur = (p.get("info") or {}).get("total_token_usage") or {}
        delta = {}
        for k, v in cur.items():
            v = v or 0
            delta[k] = v if prev is None or k not in prev or v < prev[k] else v - prev[k]
        fst["prev"] = cur
        row = codex_row({"info": {"total_token_usage": delta}})
    if rmodel:
        model = rmodel
    fst["model"] = model
    if day is None:
        day = "unknown"
    key = day + "|" + str(rmodel)
    sums = fst.setdefault("sums", {})
    ids = st.setdefault("ids", {})
    if rid is not None:
        if rid == fst.get("last_id") and fst.get("last_row") is not None and fst.get("last_key"):
            # The same entry written again in this file: the last line wins, so take back the one before it.
            old = sums.get(fst["last_key"])
            if old is not None:
                for i in range(len(old)):
                    old[i] -= fst["last_row"][i]
        elif rid in ids:
            # A resumed or forked session copied this entry into another file: count it once.
            return
        else:
            if day != "unknown":
                ids[rid] = [path, day]
    old = sums.get(key)
    if old is None:
        sums[key] = list(row)
    else:
        for i in range(len(old)):
            old[i] += row[i]
    if rid is not None:
        fst["last_id"], fst["last_key"], fst["last_row"] = rid, key, list(row)


def read_file(agent, path, fst, deadline, st):
    """Reads new whole lines of [path] into its state, in pieces, until the deadline. True when the file is done."""
    try:
        size = os.path.getsize(path)
    except OSError:
        return True
    off = fst.get("off")
    if not isinstance(off, int) or off < 0 or off > size:
        fst.clear()
        fst.update({"off": 0, "sums": {}, "prev": None, "model": None})
        off = 0
        # The file was rewritten shorter: its old entries are gone, so their ids count again (F1).
        for rid in [r for r, v in st.get("ids", {}).items() if isinstance(v, list) and v and v[0] == path]:
            del st["ids"][rid]
    if off >= size:
        return True
    complete = True
    with open(path, "rb") as f:
        f.seek(off)
        buf = b""
        pos = 0
        skipping = False
        while True:
            if time.monotonic() >= deadline:
                complete = False
                break
            chunk = f.read(CHUNK)
            if not chunk:
                if buf[pos:]:
                    complete = False  # a last line with no newline yet
                break
            buf += chunk
            since = 0
            while True:
                nl = buf.find(b"\n", pos)
                if nl < 0:
                    break
                if skipping:
                    off += nl + 1 - pos
                    fst["off"] = off
                    pos = nl + 1
                    skipping = False
                    continue
                line = buf[pos:nl]
                off += nl + 1 - pos
                fst["off"] = off
                pos = nl + 1
                process_line(agent, path, line, fst, st)
                since += 1
                if since % 500 == 0 and time.monotonic() >= deadline:
                    complete = False
                    break
            if not complete:
                break
            if not skipping and len(buf) - pos >= MAXLINE:
                # A line longer than any usage record (a picture): drop it and skip to its end.
                off += len(buf) - pos
                fst["off"] = off
                buf = b""
                pos = 0
                skipping = True
            else:
                buf = buf[pos:]
                pos = 0
        if skipping:
            complete = False
    fst["off"] = off
    return complete


def prune(agent, st, files):
    """Drops what the days shown no longer need: gone files, old days and old ids (M2)."""
    paths = set(files)
    for path in list(st["files"]):
        fst = st["files"][path]
        if path not in paths and not os.path.exists(path):
            del st["files"][path]
            continue
        sums = fst.get("sums") or {}
        for key in list(sums):
            if old_day(key.partition("|")[0]):
                del sums[key]
    for path in list(st.get("cwd", {})):
        if not os.path.exists(path):
            del st["cwd"][path]
    ids = st.get("ids") or {}
    for rid in list(ids):
        v = ids[rid]
        if isinstance(v, list) and len(v) > 1 and old_day(str(v[1])):
            del ids[rid]


def read(req):
    agent = str(req.get("agent") or "")
    cwd = str(req.get("cwd") or "").rstrip("/") or "/"
    try:
        budget = float(req.get("seconds") or DEFAULT_SECONDS)
    except Exception:
        budget = DEFAULT_SECONDS
    st = load_state(agent, cwd)
    # The codex folder lookup opens logs before any reading, so its time counts too (H6).
    deadline = time.monotonic() + max(0.2, budget)
    files = files_for(agent, cwd, st)
    if not files:
        prune(agent, st, files)
        save_state(agent, cwd, st)
        return {"ok": True, "agent": agent, "rows": [], "complete": True, "why": "no session log in this folder"}
    complete = True
    for path in files:
        if time.monotonic() >= deadline:
            complete = False
            break
        fst = st["files"].get(path)
        if fst is None:
            fst = {"off": 0, "sums": {}, "prev": None, "model": None}
            st["files"][path] = fst
        if not read_file(agent, path, fst, deadline, st):
            complete = False
            if time.monotonic() >= deadline:
                break
    prune(agent, st, files)
    st["complete"] = complete
    save_state(agent, cwd, st)
    rows = {}
    for fst in st["files"].values():
        for key, vals in (fst.get("sums") or {}).items():
            day, _, model = key.partition("|")
            row = rows.get((day, model))
            if row is None:
                rows[(day, model)] = list(vals)
            else:
                for i in range(len(row)):
                    row[i] += vals[i]
    out = []
    for (day, model), vals in sorted(rows.items(), reverse=True):
        out.append({"day": day, "model": model, "input": vals[0], "cached": vals[1], "write": vals[2],
                    "output": vals[3], "cost": vals[4], "replies": vals[5]})
    if complete and not out:
        return {"ok": True, "agent": agent, "rows": out, "complete": True,
                "why": "no token counts in this folder's logs"}
    return {"ok": True, "agent": agent, "rows": out, "complete": complete}


def main():
    try:
        req = json.loads(sys.argv[1]) if len(sys.argv) > 1 else {}
    except Exception:
        req = {}
    try:
        done(read(req))
    except Exception as e:
        done({"ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:200])})


main()
