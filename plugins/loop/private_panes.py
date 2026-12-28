#!/usr/bin/env python3
"""Private panes for coordinator recommendations.

The server's pane setup file is the ONE source: its optional "never_open" list names agents this server keeps
private for recommendations, and an optional "private_panes" list names tabs by id (for a tab that was renamed or
whose agent name does not say which one it is). Nothing else in the file matters here, and nothing else in it is
ever printed.

Rules, from the brief:
- No file, no "never_open", no "private_panes": every pane is public.
- A name matches an agent, a tab or a label, ignoring case, and NAME also matches NAME-something (so marking
  hermes covers hermes-telegram).
- A pane id mark covers only that tab; a name mark covers that name family.
- The file is read on every call, so a change on the server takes effect without a restart.
- "private": true keeps the whole server private, whatever the lists say.
- A file that cannot be read is not "not set": callers send nothing at all, and name no pane either.
"""
import fcntl
import json
import os
import re
import stat
import tempfile
import time
from pathlib import Path

CONFIG_NAME = ".config/herdr/agent-startup.json"
#: The pane setup file's own keys this module reads.
PRIVATE_KEY = "never_open"
PANE_IDS_KEY = "private_panes"
#: The whole server is private: nothing on it is read for a recommendation or sent to a coordinator.
SERVER_KEY = "private"

NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:-]{0,95}")
LOCK_WAIT = 10


class Unreadable(Exception):
    """The file exists but cannot be used as JSON: never treated as "not set"."""


def config_path(home=None):
    return Path(home) / CONFIG_NAME if home else Path.home() / CONFIG_NAME


def _valid_names(value):
    return isinstance(value, list) and all(isinstance(s, str) and NAME.fullmatch(s) for s in value)


def read_private(path=None, home=None):
    """(names, pane_ids) from the pane setup file, or None when it cannot be read.

    No file is ([], []): every pane is public. A malformed list raises Unreadable, because a broken file must
    never widen what is allowed. Only these two keys are ever returned, so nothing else in the file leaks.
    """
    named = path or config_path(home)
    p = Path(os.path.realpath(named))
    try:
        with os.fdopen(os.open(p, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as f:
            if not stat.S_ISREG(os.fstat(f.fileno()).st_mode):
                raise Unreadable("not a regular file")
            raw = f.read(1048577)
            if len(raw) > 1048576:
                raise Unreadable("too large")
            data = json.loads(raw)
    except FileNotFoundError:
        # A link whose file is gone is a broken setup, not a server that marked nothing.
        if os.path.lexists(named):
            raise Unreadable("a link to a missing file")
        return [], []
    except (ValueError, OSError, RecursionError) as e:
        raise Unreadable(str(e)[:200])
    if not isinstance(data, dict):
        raise Unreadable("the pane setup file is not an object")
    # The app reads the same key the same way: anything but false keeps every pane of this server private.
    if data.get(SERVER_KEY, False) is not False:
        raise Unreadable("this server is private")
    names = data.get(PRIVATE_KEY, [])
    panes = data.get(PANE_IDS_KEY, [])
    if not _valid_names(names):
        raise Unreadable(f"{PRIVATE_KEY} is not a list of names")
    if not _valid_names(panes):
        raise Unreadable(f"{PANE_IDS_KEY} is not a list of names")
    return list(names), list(panes)


def is_private(names, pane_ids, agent, tab, label, pane_id):
    """True when any of the pane's own names, its family, or its pane id is marked private."""
    # A name mark covers the name and its NAME-something family; a pane id matches only that tab.
    names_mine = [n.lower() for n in (agent, tab, label) if n]
    for marked in pane_ids:
        if pane_id and marked.lower() == pane_id.lower():
            return True
    for marked in names:
        m = marked.lower()
        for n in names_mine:
            if n == m or n.startswith(m + "-"):
                return True
    return False


def families(names, agent, tab, label, pane_id="", pane_ids=()):
    """The marks that cover this pane, as `name` or `pane:<id>`, for the page to show ("also covers ...")."""
    out = []
    mine = [n.lower() for n in (agent, tab, label) if n]
    for marked in names:
        m = marked.lower()
        if any(n == m or n.startswith(m + "-") for n in mine):
            out.append(marked)
    if pane_id and any(str(p).lower() == pane_id.lower() for p in pane_ids):
        out.append("pane:" + pane_id)
    return out


class FileLock:
    def __init__(self, path):
        self.path = Path(path)
        self.fd = None

    def __enter__(self):
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            self.fd = os.open(str(self.path.with_name(self.path.name + ".lock")), os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
        except OSError as e:
            raise Unreadable(f"could not take the file lock: {str(e)[:120]}")
        self.opened = True
        deadline = time.monotonic() + LOCK_WAIT
        while True:
            try:
                fcntl.flock(self.fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                return self
            except OSError:
                if time.monotonic() >= deadline:
                    os.close(self.fd)
                    raise Unreadable("the pane setup file lock is busy")
                time.sleep(0.1)

    def __exit__(self, *exc):
        os.close(self.fd)


def set_private(name, pane_id, on, path=None, home=None):
    """Add or remove one name or pane id in the file, changing nothing else about it.

    Returns (ok, error, names, pane_ids). The file is read again inside the lock, so a change someone else made
    a moment ago is kept; only the named key changes, and key order is preserved. A backup copy is left beside
    it, the write goes to a temp file and is renamed, and a symlink is followed rather than replaced.
    """
    p = Path(path) if path else config_path(home)
    try:
        if p.is_symlink() and not p.exists():
            return False, "a link to a missing file", [], []
        real = Path(os.path.realpath(p))
    except OSError as e:
        return False, str(e)[:200], [], []
    try:
        with FileLock(real):
            return _change(real, name, pane_id, on)
    except Unreadable as e:
        return False, str(getattr(e, "why", e))[:200], [], []


def _change(real, name, pane_id, on):
    """The one change, under the caller's lock. Returns set_private's tuple."""
    try:
        names, panes = read_private(real)
    except Unreadable as e:
        return False, str(e), [], []
    target = panes if pane_id else names
    key = PANE_IDS_KEY if pane_id else PRIVATE_KEY
    entry = pane_id if pane_id else name
    current = [x for x in target if x.lower() != entry.lower()]
    if on and entry not in current:
        current.append(entry)
    if [x.lower() for x in current] == [x.lower() for x in target]:
        return True, "", names, panes
    # Read again right before writing: the names above decided what to change, this read decides the rest.
    try:
        data = _read_raw(real)
        fresh_names, fresh_panes = read_private(real)
    except FileNotFoundError:
        data, fresh_names, fresh_panes = {}, [], []
    except Unreadable as e:
        return False, str(e), [], []
    except (OSError, ValueError, RecursionError) as e:
        return False, str(e)[:200], [], []
    if pane_id:
        fresh_panes = [x for x in fresh_panes if x.lower() != entry.lower()]
        if on and entry not in fresh_panes:
            fresh_panes.append(entry)
        data[PANE_IDS_KEY] = fresh_panes
        fresh_names = list(fresh_names)
    else:
        fresh_names = [x for x in fresh_names if x.lower() != entry.lower()]
        if on and entry not in fresh_names:
            fresh_names.append(entry)
        data[PRIVATE_KEY] = fresh_names
        fresh_panes = list(fresh_panes)
    current = fresh_panes if pane_id else fresh_names
    try:
        _write(real, data)
        names, panes = read_private(real)
    except (Unreadable, OSError) as e:
        return False, str(getattr(e, "why", e))[:200], [], []
    return True, "", names, panes


def _read_raw(p):
    """The whole file as a dict, preserving every key and its order. A missing file is {}."""
    try:
        data = json.loads(Path(os.path.realpath(p)).read_bytes())
    except FileNotFoundError:
        return {}
    if not isinstance(data, dict):
        raise Unreadable("the pane setup file is not an object")
    return data


def _write(p, data):
    """Backup, then temp file and rename in the same folder, following a symlink."""
    real = Path(os.path.realpath(p))
    mode = 0o600
    if real.exists():
        before = real.stat()
        if before.st_uid != os.getuid():
            raise Unreadable("the setup file has a different owner")
        mode = stat.S_IMODE(before.st_mode)
        _replace(real.with_name(real.name + ".bak"), real.read_bytes(), 0o600)
    _replace(real, json.dumps(data, indent=2).encode() + b"\n", mode)


def _replace(path, content, mode):
    fd, tmp = tempfile.mkstemp(prefix="." + path.name + ".", dir=str(path.parent))
    try:
        with os.fdopen(fd, "wb") as w:
            w.write(content)
            w.flush()
            os.fchmod(w.fileno(), mode)
            os.fsync(w.fileno())
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise
