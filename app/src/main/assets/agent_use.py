"""Token totals per agent from its own session logs, for the Usage screen.

The app sends this script from memory, as it sends transcript.py. It reads only the numbers a log
records: input, cached input, cache write, output and cost. It never reads a message's text, a title,
a path, an account or a key field. Per log file it remembers its size, byte place and sums in the
app's own folder on the computer (~/.herdrdroid/usage-state/), and reads only what is new. A first
read does at most a couple of seconds of work and says "counting, older days follow" until it has
read every file; a file shorter than the remembered place starts over.
"""
import glob
import json
import os
import re
import sys
import time

HOME = os.path.expanduser("~")
STATE_DIR = os.path.join(HOME, ".herdrdroid", "usage-state")
DEFAULT_SECONDS = 2.0
CHUNK = 8 * 1024 * 1024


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


def load_state(agent):
    os.makedirs(STATE_DIR, exist_ok=True)
    try:
        with open(os.path.join(STATE_DIR, agent + ".json"), "r", encoding="utf-8") as f:
            st = json.load(f)
        return st if isinstance(st, dict) and isinstance(st.get("files"), dict) else {"files": {}, "complete": False}
    except Exception:
        return {"files": {}, "complete": False}


def save_state(agent, st):
    os.makedirs(STATE_DIR, exist_ok=True)
    path = os.path.join(STATE_DIR, agent + ".json")
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(st, f, separators=(",", ":"))
    os.replace(tmp, path)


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


def files_for(agent, cwd):
    """The session logs of [agent] in [cwd], newest first. Only the folder the agent itself writes."""
    if agent == "claude":
        slug = re.sub(r"[^A-Za-z0-9]", "-", cwd)
        d = os.path.join(HOME, ".claude", "projects", slug)
        return newest(glob.glob(os.path.join(d, "*.jsonl")) + glob.glob(os.path.join(d, "subagents", "*.jsonl")))
    if agent == "codex":
        out = []
        for f in glob.glob(os.path.join(HOME, ".codex", "sessions", "*", "*", "*", "*.jsonl")):
            try:
                with open(f, "rb") as fh:
                    head = json.loads(fh.readline() or b"{}")
                if (head.get("payload") or {}).get("cwd") == cwd:
                    out.append(f)
            except Exception:
                continue
        return newest(out)
    root = (".pi", "agent") if agent == "pi" else (".omp", "agent")
    names = ["--" + cwd.strip("/").replace("/", "-") + "--"]
    if cwd.startswith(HOME + "/"):
        names.append("-" + cwd[len(HOME) + 1:].replace("/", "-"))
    out = []
    for d in names:
        out += glob.glob(os.path.join(HOME, *root, "sessions", d, "*.jsonl"))
    return newest(out)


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
        u = (p.get("info") or {}).get("last_token_usage") or {}
        if not u:
            return None
        inp = u.get("input_tokens", 0) or 0
        cached = u.get("cached_input_tokens", 0) or 0
        return ([max(0, inp - cached), cached, u.get("cache_write_input_tokens", 0) or 0,
                 (u.get("output_tokens", 0) or 0) + (u.get("reasoning_output_tokens", 0) or 0), 0.0, 1],
                None, p.get("model") or model, day_of(r))
    # pi and omp
    m = r.get("message") if isinstance(r.get("message"), dict) else {}
    u = m.get("usage") if isinstance(m.get("usage"), dict) else None
    if not u:
        return None
    cost = u.get("cost") if isinstance(u.get("cost"), dict) else {}
    return ([u.get("input", 0) or 0, u.get("cacheRead", 0) or 0, u.get("cacheWrite", 0) or 0,
             (u.get("output", 0) or 0) + (u.get("reasoning", 0) or 0),
             float(cost.get("total") or 0.0), 1],
            r.get("id"), m.get("model") or model, day_of(r))


def read_file(agent, path, fst, deadline):
    """Reads new complete lines of [path] into its state. Returns True when the whole file was read."""
    try:
        size = os.path.getsize(path)
    except OSError:
        return True
    off = fst.get("off")
    if not isinstance(off, int) or off > size:
        fst.clear()
        fst.update({"off": 0, "sums": {}, "last_id": None, "last_row": None, "model": None})
        off = 0
    if off == size:
        return True
    with open(path, "rb") as f:
        f.seek(off)
        data = f.read(min(CHUNK, size - off))
    end = data.rfind(b"\n")
    if end < 0:
        return False  # no whole line yet; try again next read
    whole = data[: end + 1]
    new_off = off + end + 1
    sums = fst.setdefault("sums", {})
    last_id = fst.get("last_id")
    last_key = fst.get("last_key")
    last_row = fst.get("last_row")
    model = fst.get("model")
    pos = 0
    for n, line in enumerate(whole.split(b"\n")[:-1]):
        start = pos
        pos += len(line) + 1
        if n % 500 == 0 and time.monotonic() >= deadline:
            # Out of time: keep the place before this line, so the next read goes on from here.
            fst["off"] = off + start
            fst["model"] = model
            fst["last_id"] = last_id
            fst["last_key"] = last_key
            fst["last_row"] = last_row
            return False
        if not line.strip():
            continue
        try:
            r = json.loads(line)
        except Exception:
            continue
        if not isinstance(r, dict):
            continue
        for holder in (r.get("payload"), r.get("message")):
            if isinstance(holder, dict) and holder.get("model"):
                model = holder["model"]
        got = parse(agent, r, model)
        if got is None:
            continue
        row, rid, rmodel, day = got
        if rmodel:
            model = rmodel
        if day is None:
            day = "unknown"
        key = day + "|" + str(rmodel)
        if rid is not None and rid == last_id and last_row is not None and last_key:
            # The same entry written again: the last line wins, so take back the one before it.
            old = sums.get(last_key)
            if old is not None:
                for i in range(len(old)):
                    old[i] -= last_row[i]
        old = sums.get(key)
        if old is None:
            sums[key] = list(row)
        else:
            for i in range(len(old)):
                old[i] += row[i]
        if rid is not None:
            last_id, last_key, last_row = rid, key, list(row)
    fst["off"] = new_off
    fst["model"] = model
    fst["last_id"] = last_id
    fst["last_key"] = last_key
    fst["last_row"] = last_row
    return new_off >= size


def read(req):
    agent = str(req.get("agent") or "")
    cwd = str(req.get("cwd") or "").rstrip("/") or "/"
    try:
        budget = float(req.get("seconds") or DEFAULT_SECONDS)
    except Exception:
        budget = DEFAULT_SECONDS
    files = files_for(agent, cwd)
    if not files:
        return {"ok": True, "agent": agent, "rows": [], "complete": True, "why": "no session log in this folder"}
    st = load_state(agent)
    deadline = time.monotonic() + max(0.2, budget)
    complete = True
    for path in files:
        if time.monotonic() >= deadline:
            complete = False
            break
        fst = st["files"].get(path)
        if fst is None:
            fst = {"off": 0, "sums": {}, "last_id": None, "last_row": None, "model": None}
            st["files"][path] = fst
        if not read_file(agent, path, fst, deadline):
            complete = False
            if time.monotonic() >= deadline:
                break
    st["complete"] = complete
    save_state(agent, st)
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
