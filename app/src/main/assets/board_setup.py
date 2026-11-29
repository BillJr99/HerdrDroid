"""Install the APK's bundled Board plugin into an empty per-user location."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

PLUGIN_ID = "herdrdroid.board"
FILES = ("board.py", "board_import.py", "herdr-plugin.toml", "README.md")
LIMIT = 2_000_000


class Refused(Exception):
    pass


def run(*args):
    return subprocess.run(
        args, capture_output=True, text=True, timeout=10, check=True,
    ).stdout


def absent(herdr):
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
    if any(row["plugin_id"] == PLUGIN_ID for row in plugins):
        raise Refused("The Board plugin is already registered on this server.")


def exists(path):
    try:
        path.lstat()
    except FileNotFoundError:
        return False
    return True


def check_storage(config, state):
    for profile in ("herdr", "herdr-dev"):
        candidates = (
            config / profile / "plugins" / "config" / PLUGIN_ID,
            config / profile / "plugins" / PLUGIN_ID,
            state / profile / "plugins" / PLUGIN_ID,
        )
        if any(exists(path) for path in candidates):
            raise Refused("Board configuration or state already exists. Review it on the server.")


def install():
    step = "checking"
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
        target = home / ".local/share/herdrdroid/plugins/board"
        config = Path(os.environ.get("XDG_CONFIG_HOME") or home / ".config")
        state = Path(os.environ.get("XDG_STATE_HOME") or home / ".local/state")
        if not config.is_absolute() or not state.is_absolute():
            raise Refused("Herdr's storage location could not be verified.")
        check_storage(config, state)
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
        target.mkdir(mode=0o700)
        for name, data in files.items():
            path = target / name
            with path.open("xb") as output:
                output.write(data)
            if hashlib.sha256(path.read_bytes()).digest() != hashlib.sha256(data).digest():
                raise Refused("The uploaded plugin checksum does not match.")

        step = "linking"
        absent(herdr)
        check_storage(config, state)
        run(herdr, "plugin", "link", "--enabled", str(target))
        step = "initializing"
        run(herdr, "plugin", "action", "invoke", "initialize", "--plugin", PLUGIN_ID)
        return {"ok": True, "root": str(target.resolve())}
    except Refused as error:
        return {"ok": False, "step": step, "reason": str(error)}
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError):
        return {"ok": False, "step": step, "reason": "The server did not complete this step."}


if __name__ == "__main__":
    print(json.dumps(install()))
