"""Edit just the Questions entry on the server. Only fixed result words cross SSH."""
import fcntl
import json
import os
import secrets
import stat
import sys
import time

FILE = "settings.json"
COMMAND = '"$HOME/.local/bin/user-question" hook'
ENTRY = {"matcher": "^AskUserQuestion$", "hooks": [{"type": "command", "command": "exec " + COMMAND}]}


def unique(pairs):
    value = dict(pairs)
    if len(value) != len(pairs):
        raise ValueError("duplicate key")
    return value


def identity(info):
    if info is None:
        return None
    return (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)


def current(folder):
    try:
        return os.stat(FILE, dir_fd=folder, follow_symlinks=False)
    except FileNotFoundError:
        return None


def write(folder, name, data, mode):
    fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600, dir_fd=folder)
    with os.fdopen(fd, "wb") as out:
        out.write(data)
        out.flush()
        os.fchmod(fd, mode)
        os.fsync(fd)


def edit(folder, directory, action):
    fcntl.flock(folder, fcntl.LOCK_EX | fcntl.LOCK_NB)
    before = current(folder)
    if before is None:
        if action != "on":
            return "off" if action == "status" else "already"
        raw = b"{}"
    else:
        if not stat.S_ISREG(before.st_mode) or before.st_nlink != 1 or before.st_uid != os.geteuid():
            return "unsafe"
        fd = os.open(FILE, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=folder)
        with os.fdopen(fd, "rb") as source:
            if identity(before) != identity(os.fstat(fd)):
                return "changed"
            raw = source.read()
    doc = json.loads(raw.decode("utf-8"), object_pairs_hook=unique)
    if not isinstance(doc, dict) or not isinstance(doc.get("hooks", {}), dict):
        return "invalid"
    hooks = doc.setdefault("hooks", {})
    rows = hooks.setdefault("PreToolUse", [])
    if not isinstance(rows, list) or any(not isinstance(r, dict) or not isinstance(r.get("hooks"), list) for r in rows):
        return "invalid"
    if action != "off" and doc.get("disableAllHooks"):
        return "disabled"
    manual = any(r.get("matcher") == ENTRY["matcher"] and any(
        isinstance(h, dict) and h.get("command") == COMMAND for h in r["hooks"]) for r in rows)
    if action == "status":
        return "already" if ENTRY in rows or manual else "off"
    if action == "on":
        if ENTRY in rows or manual:
            return "already"
        rows.append(ENTRY)
    elif action == "off":
        if ENTRY not in rows:
            return "already"
        rows.remove(ENTRY)
    else:
        return "invalid"
    data = (json.dumps(doc, ensure_ascii=False, allow_nan=False, indent=2) + "\n").encode()
    stamp = time.strftime("%Y%m%d-%H%M%S") + "-" + secrets.token_hex(6)
    temp = ".questions-" + stamp
    if before:
        write(folder, FILE + ".questions-" + stamp + ".bak", raw, 0o600)
    mode = stat.S_IMODE(before.st_mode) if before else 0o600
    write(folder, temp, data, mode)
    try:
        if (not os.path.samestat(os.fstat(folder), os.lstat(directory))
                or identity(current(folder)) != identity(before)):
            return "changed"
        if before:
            os.replace(temp, FILE, src_dir_fd=folder, dst_dir_fd=folder)
        else:
            os.link(temp, FILE, src_dir_fd=folder, dst_dir_fd=folder)
        return "ok"
    finally:
        try:
            os.remove(temp, dir_fd=folder)
        except FileNotFoundError:
            pass


def configure(home, action):
    directory = os.path.join(home, ".claude")
    try:
        if action == "on":
            os.makedirs(directory, mode=0o700, exist_ok=True)
        if os.path.islink(directory):
            return "unsafe"
        try:
            folder = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        except FileNotFoundError:
            return "off" if action == "status" else "already"
        try:
            return edit(folder, directory, action)
        finally:
            os.close(folder)
    except (ValueError, RecursionError):
        return "invalid"
    except (BlockingIOError, FileExistsError):
        return "changed"
    except OSError:
        return "failed"


if __name__ == "__main__":
    print(configure(os.environ["HOME"], sys.argv[1]))
