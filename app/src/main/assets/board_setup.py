"""Install the APK's bundled Board plugin into an empty per-user location."""
import base64
import ctypes
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import uuid

PLUGIN_ID = "herdrdroid.board"
FILES = ("board.py", "herdr-plugin.toml", "README.md")
LIMIT = 2_000_000
SETUP_NONCE_FILE = ".board-setup-nonce"


class Refused(Exception):
    pass


def run(*args, stdin=None, timeout=4):
    return subprocess.run(
        args, input=stdin, capture_output=True, text=True, timeout=timeout, check=True,
    ).stdout


def board_entry(herdr):
    value = json.loads(run(herdr, "plugin", "list", "--json"))
    if "error" in value:
        raise Refused("Herdr returned an invalid plugin inventory.")
    plugins = value["result"]["plugins"]
    if not isinstance(plugins, list) or any(
        not isinstance(row, dict)
        or not isinstance(row.get("plugin_id"), str)
        or type(row.get("enabled")) is not bool
        for row in plugins
    ):
        raise Refused("Herdr returned an invalid plugin inventory.")
    matches = [row for row in plugins if row["plugin_id"] == PLUGIN_ID]
    if len(matches) > 1:
        raise Refused("Herdr returned an ambiguous Board registration.")
    return matches[0] if matches else None


def registered_root(entry):
    if entry is None:
        return None
    root = entry.get("plugin_root")
    if not isinstance(root, str) or not Path(root).is_absolute():
        raise Refused("Herdr did not report a verifiable Board plugin location.")
    return root


def absent(herdr):
    if board_entry(herdr) is not None:
        raise Refused("The Board plugin is already registered on this server.")


def exists(path):
    try:
        path.lstat()
    except FileNotFoundError:
        return False
    return True


def check_config(herdr):
    # Invoke only after confirmation. Herdr can create the directory or seed legacy data.
    output = run(herdr, "plugin", "config-dir", PLUGIN_ID).strip()
    directory = Path(output)
    if not directory.is_absolute() or "\n" in output or directory.is_symlink():
        raise Refused("Herdr's Board configuration location could not be verified.")
    if exists(directory) and (not directory.is_dir() or any(directory.iterdir())):
        raise Refused("Board configuration already exists. Review it on the server.")


def move_exclusive(source, destination):
    """Publish within one filesystem with the kernel's no-replacement check."""
    libc = ctypes.CDLL(None, use_errno=True)
    source, destination = os.fsencode(source), os.fsencode(destination)
    if sys.platform.startswith("linux") and hasattr(libc, "renameat2"):
        result = libc.renameat2(-100, source, -100, destination, 1)  # AT_FDCWD, RENAME_NOREPLACE
    elif sys.platform == "darwin" and hasattr(libc, "renamex_np"):
        result = libc.renamex_np(source, destination, 4)  # RENAME_EXCL
    else:
        raise Refused("This server cannot move the plugin without risking replacement.")
    if result:
        code = ctypes.get_errno()
        raise OSError(code, os.strerror(code))


def write_bundle(stage, files, nonce):
    for name, data in files.items():
        path = stage / name
        with path.open("xb") as output:
            output.write(data)
        if hashlib.sha256(path.read_bytes()).digest() != hashlib.sha256(data).digest():
            raise Refused("The uploaded plugin checksum does not match.")
    with (stage / SETUP_NONCE_FILE).open("x", encoding="ascii") as marker:
        marker.write(nonce + "\n")


def verify_ready(target):
    for _ in range(4):
        try:
            command = (sys.executable, "-I", "-B", str(target / "board.py"))
            location = json.loads(run(*command, "locate", stdin="{}", timeout=2))
            store = location.get("store")
            if (location.get("ok") is True and location.get("plugin_root") == str(target)
                    and isinstance(store, str) and Path(store).is_absolute()):
                info = json.loads(run(*command, "info", stdin="{}", timeout=2))
                identity = info.get("store_id")
                if (info.get("ok") is True and info.get("interface_version") == 1
                        and isinstance(identity, str) and re.fullmatch(r"[0-9a-f]{32}", identity)):
                    return
        except (OSError, ValueError, TypeError, subprocess.SubprocessError):
            pass
        time.sleep(0.4)
    raise Refused("The board did not become ready. Existing Board data was preserved.")


def rollback(herdr, target, owned, nonce, link_attempted):
    notes = []
    if owned == target:
        try:
            if owned.is_symlink() or (owned / SETUP_NONCE_FILE).read_text() != nonce + "\n":
                return "Setup could not verify ownership of the published files for rollback."
            if link_attempted:
                registered = board_entry(herdr)
                if registered_root(registered) == str(target):
                    try:
                        run(herdr, "plugin", "unlink", PLUGIN_ID)
                    except subprocess.CalledProcessError:
                        verified = board_entry(herdr)
                        if registered_root(verified) == str(target):
                            run(herdr, "plugin", "disable", PLUGIN_ID)
                            notes.append("Disabled the setup registration. Unlink it manually before retrying.")
                    remaining = board_entry(herdr)
                    if registered_root(remaining) == str(target):
                        if remaining.get("enabled") is not False:
                            return "Setup could not unlink or disable its registration. Review it on the server."
                    else:
                        notes.append("Removed the setup registration.")
        except (OSError, ValueError, KeyError, TypeError, Refused, subprocess.SubprocessError):
            return "Setup could not verify or roll back its registration. Review it on the server."
    try:
        scratch = target.parent / "setup-scratch"
        if scratch.is_symlink():
            raise Refused("The setup scratch folder is a symbolic link.")
        scratch.mkdir(mode=0o700, exist_ok=True)
        move_exclusive(owned, scratch / nonce)
        notes.append("Moved setup files to the server's setup scratch folder.")
    except (OSError, Refused):
        notes.append("Setup files could not be moved to scratch. Review them on the server.")
    return " ".join(notes)


def install():
    step = "checking"
    owned = None
    link_attempted = False
    nonce = uuid.uuid4().hex
    lock = None
    try:
        herdr = os.environ["HERDR_BIN_PATH"]
        if not shutil.which(herdr):
            raise Refused("Herdr is missing.")
        match = re.fullmatch(r"herdr (\d+)\.(\d+)\.(\d+)(?:\+[^\s]+)?", run(herdr, "--version").strip())
        if not match or tuple(map(int, match.groups())) < (0, 9, 5):
            raise Refused("Board setup needs Herdr 0.9.5 or later.")
        if sys.version_info < (3, 12) or not shutil.which("git"):
            raise Refused("Board setup needs Python 3.12 and Git.")
        absent(herdr)

        home = Path.home()
        target = home.resolve() / ".local/share/herdrdroid/plugins/board"
        if exists(target):
            raise Refused("The Board plugin folder already exists. Review it on the server.")
        if target.parent.resolve() != home.resolve() / ".local/share/herdrdroid/plugins":
            raise Refused("The Board plugin folder points outside its expected location.")
        check_config(herdr)

        step = "uploading"
        raw = sys.stdin.buffer.read(LIMIT + 1)
        if len(raw) > LIMIT:
            raise Refused("The bundled plugin is too large.")
        bundle = json.loads(raw)
        if set(bundle) != set(FILES):
            raise Refused("The bundled plugin is incomplete.")
        files = {}
        for name in FILES:
            asset = bundle[name]
            data = base64.b64decode(asset["bytes"], validate=True)
            if hashlib.sha256(data).hexdigest() != asset["sha256"]:
                raise Refused("The bundled plugin checksum does not match.")
            files[name] = data
        target.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        lock = os.open(target.parent / ".board-setup.lock", os.O_CREAT | os.O_NOFOLLOW | os.O_RDWR, 0o600)
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Refused("Another Board setup is already running.") from None
        owned = Path(tempfile.mkdtemp(prefix=".board-stage-", dir=target.parent))
        write_bundle(owned, files, nonce)

        step = "linking"
        absent(herdr)
        check_config(herdr)
        move_exclusive(owned, target)
        owned = target
        link_attempted = True
        run(herdr, "plugin", "link", "--enabled", str(target))
        step = "initializing"
        registered = board_entry(herdr)
        if registered_root(registered) != str(target) or registered["enabled"] is not True:
            raise Refused("Herdr did not enable the Board plugin from the verified setup folder.")
        run(herdr, "plugin", "action", "invoke", "initialize", "--plugin", PLUGIN_ID)
        step = "verifying"
        verify_ready(target)
        registered = board_entry(herdr)
        if registered_root(registered) != str(target) or registered["enabled"] is not True:
            raise Refused("Herdr's Board registration changed during setup.")
        return {"ok": True, "root": str(target)}
    except (Refused, OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        reply = {"ok": False, "step": step, "reason": str(error) if isinstance(error, Refused)
                 else "The server did not complete this step."}
        if owned is not None:
            reply["rollback"] = rollback(herdr, target, owned, nonce, link_attempted)
        return reply
    finally:
        if lock is not None:
            os.close(lock)


if __name__ == "__main__":
    print(json.dumps(install()))
