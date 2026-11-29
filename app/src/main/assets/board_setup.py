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
STATE_MARKER = "board-state.json"
ARCHIVE_FOLDER = "herdrdroid-setup-archive"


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


def exists(path):
    try:
        path.lstat()
    except FileNotFoundError:
        return False
    return True


def reported_config(herdr):
    # Invoke only after confirmation. Herdr can create its directories and seed legacy data.
    output = run(herdr, "plugin", "config-dir", PLUGIN_ID).strip()
    directory = Path(output)
    if not directory.is_absolute() or "\n" in output or directory.is_symlink():
        raise Refused("Herdr's Board configuration location could not be verified.")
    return directory


def check_config(directory, archive=None):
    if not exists(directory):
        return
    if directory.is_dir():
        entries = {item.name for item in directory.iterdir() if item.name != ARCHIVE_FOLDER}
        if not entries:
            return
        marker = directory / STATE_MARKER
        if archive is not None and entries == {STATE_MARKER} and marker.is_file() and not marker.is_symlink():
            data = json.loads(marker.read_bytes())
            expected = data.get("store") if isinstance(data, dict) else None
            try:
                live = locate(archive)
            except (OSError, ValueError, TypeError, Refused, subprocess.SubprocessError):
                live = None
            if live is not None and live == expected:
                return
    raise Refused("Board configuration already exists. Review it on the server.")


def archive_root(directory, create=False):
    root = directory / ARCHIVE_FOLDER
    marker = root / "layout"
    if not exists(root):
        if not create:
            return root
        root.mkdir(mode=0o700)
        with marker.open("x", encoding="ascii") as stream:
            stream.write("1\n")
    if root.is_symlink() or not root.is_dir() or marker.is_symlink() or not marker.is_file() or marker.read_bytes() != b"1\n":
        raise Refused("The Board setup archive could not be verified.")
    return root


def archived_setup(parent, scratch, files):
    receipt = parent / ".board-setup-retry"
    if not exists(receipt):
        return None, None
    if receipt.is_symlink() or not receipt.is_file():
        raise Refused("The previous Board setup receipt could not be verified.")
    name = receipt.read_text().strip()
    if not re.fullmatch(r"[0-9a-f]{32}", name):
        raise Refused("The previous Board setup receipt could not be verified.")
    archive = scratch / name
    if scratch.is_symlink() or archive.is_symlink() or not archive.is_dir():
        raise Refused("The previous Board setup files could not be verified.")
    marker = archive / SETUP_NONCE_FILE
    if marker.is_symlink() or not marker.is_file():
        raise Refused("The previous Board setup files could not be verified.")
    nonce = marker.read_text().removesuffix("\n")
    if not re.fullmatch(r"[0-9a-f]{32}", nonce):
        raise Refused("The previous Board setup files could not be verified.")
    for name, data in files.items():
        saved = archive / name
        if saved.is_symlink() or not saved.is_file() or saved.read_bytes() != data:
            raise Refused("The previous Board setup used a different plugin bundle.")
    return archive, nonce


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


def locate(target):
    command = (sys.executable, "-I", "-B", str(target / "board.py"))
    location = json.loads(run(*command, "locate", stdin="{}", timeout=2))
    store = location.get("store")
    if (location.get("ok") is True and location.get("plugin_root") == str(target)
            and isinstance(store, str) and Path(store).is_absolute()):
        return store
    raise Refused("The Board did not confirm its own storage location.")


def verify_ready(target):
    for _ in range(4):
        try:
            locate(target)
            command = (sys.executable, "-I", "-B", str(target / "board.py"))
            info = json.loads(run(*command, "info", stdin="{}", timeout=2))
            identity = info.get("store_id")
            if (info.get("ok") is True and info.get("interface_version") == 1
                    and isinstance(identity, str) and re.fullmatch(r"[0-9a-f]{32}", identity)):
                return
        except (OSError, ValueError, TypeError, Refused, subprocess.SubprocessError):
            pass
        time.sleep(0.4)
    raise Refused("The board did not become ready. Existing Board data was preserved.")


def rollback(herdr, target, owned, nonce, link_attempted, initialization_attempted, settings):
    notes = []
    disabled = False
    receipted = False
    if owned == target:
        try:
            if owned.is_symlink() or (owned / SETUP_NONCE_FILE).read_text() != nonce + "\n":
                return "Setup could not verify ownership of the published files for rollback.", False
            if link_attempted:
                registered = board_entry(herdr)
                if registered_root(registered) == str(target):
                    try:
                        run(herdr, "plugin", "unlink", PLUGIN_ID)
                    except subprocess.CalledProcessError:
                        verified = board_entry(herdr)
                        if registered_root(verified) == str(target):
                            run(herdr, "plugin", "disable", PLUGIN_ID)
                            notes.append("Disabled the setup registration. A confirmed retry can re-enable it.")
                    remaining = board_entry(herdr)
                    if registered_root(remaining) == str(target):
                        disabled = remaining.get("enabled") is False
                        if not disabled:
                            return "Setup could not unlink or disable its registration. Review it on the server.", False
                    else:
                        notes.append("Removed the setup registration.")
        except Exception:
            return "Setup could not verify or roll back its registration. Review it on the server.", False
    try:
        scratch = archive_root(settings, create=True)
        archive_name = uuid.uuid4().hex
        move_exclusive(owned, scratch / archive_name)
        notes.append("Moved setup files to the archive under Herdr's reported configuration folder.")
        if initialization_attempted:
            receipt = target.parent / ".board-setup-retry"
            pending = scratch / (archive_name + "-receipt")
            with pending.open("x", encoding="ascii") as output:
                output.write(archive_name + "\n")
            if not exists(receipt):
                move_exclusive(pending, receipt)
            receipted = True
            notes.append("A confirmed retry can resume any Board data created by this setup.")
    except Exception:
        notes.append("Setup files could not be moved to the Herdr setup archive. Review them on the server.")
    return " ".join(notes), disabled and receipted


def install():
    step = "checking"
    owned = None
    link_attempted = False
    initialization_attempted = False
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
        initial_entry = board_entry(herdr)
        if initial_entry is not None and initial_entry["enabled"]:
            raise Refused("The Board plugin is already registered on this server.")

        home = Path.home()
        target = home.resolve() / ".local/share/herdrdroid/plugins/board"
        if exists(target):
            raise Refused("The Board plugin folder already exists. Review it on the server.")
        if target.parent.resolve() != home.resolve() / ".local/share/herdrdroid/plugins":
            raise Refused("The Board plugin folder points outside its expected location.")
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
        if exists(target):
            raise Refused("The Board plugin folder already exists. Review it on the server.")
        step = "checking"
        if initial_entry is not None and (registered_root(initial_entry) != str(target)
                or not exists(target.parent / ".board-setup-retry")):
            raise Refused("The Board plugin is already registered on this server.")
        settings = reported_config(herdr)
        scratch = archive_root(settings)
        archive, saved_nonce = archived_setup(target.parent, scratch, files)
        if saved_nonce is not None:
            nonce = saved_nonce
        if initial_entry is not None and (archive is None or registered_root(initial_entry) != str(target)):
            raise Refused("The existing disabled Board registration does not belong to this setup.")
        check_config(settings, archive)
        step = "uploading"
        owned = Path(tempfile.mkdtemp(prefix=".board-stage-", dir=target.parent))
        write_bundle(owned, files, nonce)

        step = "linking"
        if board_entry(herdr) != initial_entry:
            raise Refused("The Board registration changed during setup.")
        if reported_config(herdr) != settings:
            raise Refused("Herdr's Board configuration changed during setup.")
        check_config(settings, archive)
        move_exclusive(owned, target)
        owned = target
        link_attempted = True
        initialization_attempted = True  # A concurrent Herdr startup can run the enabled hook.
        if initial_entry is None:
            run(herdr, "plugin", "link", "--enabled", str(target))
        else:
            run(herdr, "plugin", "enable", PLUGIN_ID)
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
        if archive is not None:
            move_exclusive(target.parent / ".board-setup-retry", archive.parent / (uuid.uuid4().hex + "-completed"))
        return {"ok": True, "root": str(target)}
    except Exception as error:
        reply = {"ok": False, "step": step, "reason": str(error) if isinstance(error, Refused)
                 else "The server did not complete this step."}
        if owned is not None:
            reply["rollback"], reply["retry_disabled"] = rollback(
                herdr, target, owned, nonce, link_attempted, initialization_attempted, settings,
            )
        return reply
    finally:
        if lock is not None:
            os.close(lock)


if __name__ == "__main__":
    print(json.dumps(install()))
