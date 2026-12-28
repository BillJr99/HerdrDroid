"""2.3.1: token totals from OpenCode's own log, for the Usage screen.

Runs from memory: python3 -I - '<request>'. It opens each database read-only and selects numbers, model names and the
error field of a reply. It never selects a message's text and never opens an account, credential or secret table. An
error is only compared here with the patterns in the request; the reply says when it came, not what it said.

Request: {"now", "windows": [{"id", "from", "store", "provider", "model", "dir"}], "tiers": [prompt sizes],
"series": {"from", "step"}, "panes": [{"id", "dir", "sid"}], "limit": [patterns], "not": pattern}. Times are
milliseconds on the phone's clock, and so are the times in the reply.
"""
import glob
import json
import os
import re
import sqlite3
import sys
import time
import urllib.parse

MAX_SERIES = 20000
MAX_SECONDS = 15
PARTS_MAX_BYTES = 60 * 1024 * 1024
PARTS_MAX_SECONDS = 3.0
SECRET_LABEL = re.compile(
    r"(?is)(?:sk-[A-Za-z0-9_-]{8,}|gh[pousr]_[A-Za-z0-9]{8,}|AKIA[0-9A-Z]{12,}|xox[baprs]-[A-Za-z0-9-]{8,}|"
    r"-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----"
    r"|(?:token|secret|password|passwd|api[_-]?key|authorization|bearer)[ \t]*[:=]?[ \t]*[^\s,;\"']{4,})")


def redact_label(s):
    """A file name never leaves the computer with a secret-looking part (hd238 B)."""
    return SECRET_LABEL.sub("•••", s) if isinstance(s, str) else s
# The newest layout first. A database that was moved to a new layout can hold a reply in both: it counts once, by id.
MESSAGE_TABLES = ("session_message", "message")
SESSION_TABLES = ("session_v2", "session")
SUMS = ("tokens.input", "tokens.output", "tokens.reasoning", "tokens.cache.read", "tokens.cache.write")


def databases(home):
    """(name, path) of each OpenCode on this computer: "" for the usual place, else the folder it was given."""
    found, seen = [], set()
    paths = [("", os.path.join(home, ".local", "share", "opencode", "opencode.db"))]
    for path in sorted(glob.glob(os.path.join(home, ".local", "*", "data", "opencode", "opencode.db"))):
        paths.append((path.split(os.sep)[-4], path))
    for name, path in paths:
        real = os.path.realpath(path)
        if os.path.isfile(real) and real not in seen:
            seen.add(real)
            found.append((name, real))
    return found


def columns(c, table):
    return {row[1] for row in c.execute("pragma table_info('%s')" % table)}


def field(*names):
    """The first of [names] a reply has; a row that is not JSON has none."""
    parts = ["json_extract(data, '$.%s')" % n for n in names]
    return "case when json_valid(data) then %s end" % (parts[0] if len(parts) == 1 else "coalesce(%s)" % ", ".join(parts))


def replies(c, since):
    """One row of numbers for each reply since [since]; None when no table this reader knows is there."""
    known = False
    ids = set()
    for table in MESSAGE_TABLES:
        have = columns(c, table)
        if not {"id", "session_id", "time_created", "data"} <= have:
            continue
        known = True
        kind = "type" if "type" in have else field("role")
        sql = "select id, session_id, time_created, %s, %s, %s, %s, %s, substr(%s, 1, 4000) from %s where time_created >= ?" % (
            kind, field("providerID", "model.providerID"), field("modelID", "model.id", "model.modelID"),
            ", ".join(field(n) for n in SUMS), field("cost"), field("error"), table)
        for row in c.execute(sql, (since,)):
            if row[0] in ids or row[3] == "user":
                continue
            ids.add(row[0])
            yield row
    if not known:
        raise LookupError("layout")


def folders(c):
    out = {}
    for table in SESSION_TABLES:
        if {"id", "directory"} <= columns(c, table):
            for sid, folder in c.execute("select id, directory from %s" % table):
                out.setdefault(sid, folder)
    return out


def number(v):
    return v if isinstance(v, (int, float)) and not isinstance(v, bool) and v > 0 else 0


def matches(want, store, provider, model, folder):
    return all(want.get(k) in (None, v) for k, v in (("store", store), ("provider", provider), ("model", model), ("dir", folder)))


def read(req, home, now=None):
    if str(req.get("action") or "") == "parts":
        return read_parts(req, home)
    # The phone's clock can differ from this computer's.
    shift = int((time.time() * 1000 if now is None else now) - req["now"])
    windows = req.get("windows") or []
    tiers = sorted(req.get("tiers") or [])
    series, step = req["series"]["from"], req["series"]["step"]
    since = min([series] + [w["from"] for w in windows])
    dirs = sorted({w["dir"] for w in windows if w.get("dir")})
    limit = [re.compile(p, re.I) for p in req.get("limit") or []]
    unless = re.compile(req["not"], re.I) if req.get("not") else None
    totals = {w["id"]: {} for w in windows}
    points, last, state, unread = {}, {}, {}, []
    found = databases(home)

    def add(into, key, nums):
        old = into.get(key)
        into[key] = list(nums) if old is None else [a + b for a, b in zip(old, nums)]

    def is_limit(error):
        # What stands after the limit's own words, such as when it resets, does not undo them.
        for part in re.split(r"(?<=[.!?])\s+", " ".join(str(error).split())):
            hit = next(filter(None, (p.search(part) for p in limit)), None)
            if hit and "?" not in part and not (unless and unless.search(part[:hit.end()])):
                return True
        return False

    for store, path in found:
        try:
            c = sqlite3.connect("file:%s?mode=ro" % urllib.parse.quote(path), uri=True, timeout=3)
        except sqlite3.Error:
            unread.append([store, "open"])
            continue
        try:
            end = time.monotonic() + MAX_SECONDS
            c.set_progress_handler(lambda: time.monotonic() > end, 20000)
            where = folders(c)
            rows = list(replies(c, since + shift))
        except LookupError:
            unread.append([store, "layout"])
            continue
        except sqlite3.Error as e:
            unread.append([store, "slow" if "interrupt" in str(e) else "read"])
            continue
        finally:
            c.close()
        for _, sid, created, _, provider, model, *nums, cost, error in rows:
            if not isinstance(created, (int, float)):
                continue
            at = int(created) - shift
            provider, model, folder = str(provider or "?"), str(model or "?"), where.get(sid)
            nums = [number(n) for n in nums]
            used = sum(nums) > 0
            if not used and error is None:
                continue
            for key in (("sid", sid), ("dir", folder)):
                if key[1] and at > last.get(key, (0,))[0]:
                    last[key] = (at, store, provider, model)
            seen = state.setdefault((store, provider), [0, 0])
            if error is not None and is_limit(error):
                seen[1] = max(seen[1], at)
            elif error is None and nums[1] > 0:
                seen[0] = max(seen[0], at)
            if not used:
                continue
            prompt = nums[0] + nums[3] + nums[4]
            tier = max([t for t in tiers if prompt > t] or [0])
            cost = number(cost)
            row = [1] + nums + [cost, 0 if cost else 1]
            for w in windows:
                if at >= w["from"] and matches(w, store, provider, model, folder):
                    add(totals[w["id"]], (store, provider, model, tier), row)
            if at >= series:
                bucket = at - at % step
                add(points, (bucket, None, store, provider, model, tier), row)
                if folder in dirs:
                    add(points, (bucket, folder, store, provider, model, tier), row)
    panes = {}
    for p in req.get("panes") or []:
        hit = last.get(("sid", p.get("sid"))) or last.get(("dir", p.get("dir")))
        if hit:
            panes[p["id"]] = list(hit[1:])
    kept = sorted(points.items(), key=lambda kv: kv[0][0], reverse=True)[:MAX_SERIES]
    return {"v": 1, "stores": len(found), "unread": unread, "panes": panes,
            "windows": {i: [list(k) + v for k, v in rows.items()] for i, rows in totals.items()},
            "series": [list(k) + v for k, v in reversed(kept)], "cut": len(points) > MAX_SERIES,
            "providers": [list(k) + v for k, v in state.items()]}


def read_parts(req, home, now=None):
    """Tap-only context breakdown from OpenCode's own database (hd238 B).

    There is no repo fixture for an OpenCode compaction marker yet, so the whole session is
    counted and `why` says the compaction point is unknown rather than inventing one.
    """
    cwd = str(req.get("cwd") or "")
    session = str(req.get("session") or "")
    deadline = time.monotonic() + PARTS_MAX_SECONDS
    budget = PARTS_MAX_BYTES
    parts = {"user": 0, "agent": 0, "pics": 0, "files": {}, "tools": {}}
    total = None
    cut = False
    used = 0
    if not session:
        return {"ok": True, "agent": "opencode", "total": None, "parts": [], "cut": False,
                "why": "the pane's own session is unknown; nothing counted"}
    def expired():
        return time.monotonic() >= deadline

    kept = []
    parts_rows = {}
    for store, path in databases(home):
        if expired():
            cut = True
            break
        try:
            c = sqlite3.connect("file:%s?mode=ro" % urllib.parse.quote(path), uri=True,
                                timeout=max(0, deadline - time.monotonic()))
        except sqlite3.Error:
            continue
        try:
            c.set_progress_handler(expired, 1000)
            if not any({"id", "directory"} <= columns(c, table) and
                       c.execute("select 1 from %s where directory = ? and id = ? limit 1" % table,
                                 (cwd, session)).fetchone() for table in SESSION_TABLES):
                continue
            # Bound each value before it crosses into Python. Both tables share one byte budget.
            for mid, typ, data in c.execute(
                    "select id, type, substr(cast(data as blob),1,?) from session_message "
                    "where session_id = ? order by seq desc", (budget + 1, session)):
                used += len(data or b"")
                if used > budget or expired():
                    cut = True
                    break
                kept.append((mid, typ, data))
            kept.reverse()
            ids = {row[0] for row in kept}
            for mid, data in c.execute(
                    "select message_id, substr(cast(data as blob),1,?) from session_part where session_id = ?",
                    (max(1, budget - used + 1), session)):
                if expired():
                    cut = True
                    break
                if mid not in ids:
                    continue
                used += len(data or b"")
                if used > budget:
                    cut = True
                    break
                try:
                    parts_rows.setdefault(mid, []).append(json.loads(data))
                except (ValueError, TypeError):
                    pass
            for mid, size in c.execute(
                    "select r.message_id, b.bytes from blob_ref r join blob b on b.hash = r.hash where r.session_id = ?", (session,)):
                if expired():
                    cut = True
                    break
                if mid in ids:
                    parts["pics"] += 1
        except sqlite3.Error:
            if not kept and not expired():
                continue
            cut = True
        finally:
            c.close()
        break
    else:
        return {"ok": True, "agent": "opencode", "total": None, "parts": [], "cut": expired(),
                "why": "no log for this session"}

    def add_result(name, path, out):
        chars = len(out or "")
        if not chars:
            return
        key = str(name or "tool").lower().replace("-", "_")
        if key in ("read", "read_file", "readfile", "view", "cat"):
            label = redact_label(path or name or "file")
            parts["files"][label] = parts["files"].get(label, 0) + chars
        else:
            label = redact_label(str(name or "tool"))
            parts["tools"][label] = parts["tools"].get(label, 0) + chars

    def walk(blocks, role=None):
        nonlocal total
        for b in blocks:
            if not isinstance(b, dict):
                continue
            t = b.get("type")
            if t == "text" and isinstance(b.get("text"), str):
                if role == "assistant":
                    parts["agent"] += len(b["text"])
                else:
                    parts["user"] += len(b["text"])
            elif t == "reasoning":
                pass
            elif t == "tool":
                st = b.get("state") or {}
                name = b.get("name") or "tool"
                out = st.get("content") if st.get("content") is not None else st.get("error")
                if isinstance(out, list):
                    out = " ".join(x.get("text", "") for x in out if isinstance(x, dict))
                args = st.get("input")
                path = args.get("file_path") or args.get("path") or args.get("filename") if isinstance(args, dict) else None
                if st.get("status") in ("completed", "error") or out:
                    add_result(name, path, out if isinstance(out, str) else "")
            elif "image" in str(t).lower():
                parts["pics"] += 1

    for mid, typ, data in kept:
        if time.monotonic() >= deadline:
            cut = True
            break
        try:
            d = json.loads(data)
        except Exception:
            continue
        if not isinstance(d, dict):
            continue
        if typ == "user":
            parts["user"] += len(d.get("text") or "")
        elif typ == "assistant":
            nums = d.get("tokens") if isinstance(d.get("tokens"), dict) else {}
            if nums:
                cache = nums.get("cache") if isinstance(nums.get("cache"), dict) else {}
                total = (nums.get("input") or 0) + (cache.get("read") or 0) + (cache.get("write") or 0)
            walk((d.get("content") or []) + (parts_rows.get(mid) or []), role="assistant")
    groups = []
    for label, chars in sorted(parts["files"].items(), key=lambda kv: (-kv[1], kv[0]))[:10]:
        groups.append({"label": label, "chars": chars})
    for label, chars in sorted(parts["tools"].items(), key=lambda kv: (-kv[1], kv[0]))[:5]:
        groups.append({"label": label, "chars": chars})
    if parts["user"]:
        groups.append({"label": "Your messages", "chars": parts["user"]})
    if parts["agent"]:
        groups.append({"label": "Agent's messages", "chars": parts["agent"]})
    if parts["pics"]:
        groups.append({"label": "Pictures", "count": parts["pics"]})
    return {"ok": True, "agent": "opencode", "total": total, "parts": groups, "cut": cut,
            "why": "the whole session is counted: OpenCode keeps no compaction mark" if not cut else "stopped at 60 MB or 3 s; the oldest lines were left out"}


def main():
    print(json.dumps(read(json.loads(sys.argv[1]), os.path.expanduser("~")), separators=(",", ":")))


if __name__ == "__main__":
    main()
