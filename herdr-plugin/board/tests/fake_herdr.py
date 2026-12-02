#!/usr/bin/env python3
"""A small stand-in for the Herdr 0.9.5 plugin CLI, for the Board installer tests (2.2.13).

State lives in $FAKE_HERDR_STATE (a JSON file). Like Herdr, it keeps plugin configuration in
$HOME/.config/herdr/plugins/config/<id> and plugin state in $HOME/.local/state/herdr/plugins/<id>,
runs the plugin's startup command when a plugin is linked enabled or enabled, and runs a manifest
action on "plugin action invoke". Like the herdr 0.9.5 build on one real server, "plugin link"
takes no option before the path ("unknown option") and enables the plugin by default.
$FAKE_HERDR_FAIL names verbs to fail, comma separated ("initialize", "link", "unlink"), for rollback tests.
"""
import json
import os
from pathlib import Path
import subprocess
import sys
import tomllib

PLUGIN = "herdrdroid.board"
HOME = Path(os.environ["HOME"])
STATE = Path(os.environ["FAKE_HERDR_STATE"])
AT_LINK = os.getenv("FAKE_HERDR_AT_LINK", "")
FAILS = set(filter(None, os.environ.get("FAKE_HERDR_FAIL", "").split(",")))


def load():
    return json.loads(STATE.read_text()) if STATE.exists() else {"plugins": {}}


def save(state):
    STATE.write_text(json.dumps(state))


def config_dir(ident):
    return HOME / ".config/herdr/plugins/config" / ident


def state_dir(ident):
    return HOME / ".local/state/herdr/plugins" / ident


def manifest(root):
    return tomllib.loads((Path(root) / "herdr-plugin.toml").read_text())


def run_plugin(root, ident, command):
    config, state = config_dir(ident), state_dir(ident)
    config.mkdir(parents=True, exist_ok=True)
    state.mkdir(parents=True, exist_ok=True)
    env = os.environ | {"HERDR_PLUGIN_CONFIG_DIR": str(config), "HERDR_PLUGIN_STATE_DIR": str(state),
                        "HERDR_BIN_PATH": sys.argv[0]}
    return subprocess.run(command, cwd=root, env=env, capture_output=True, text=True, timeout=60).returncode


def startup(root, ident):
    for hook in manifest(root).get("startup", []):
        run_plugin(root, ident, hook["command"])


def fail(message, code=2):
    print(message, file=sys.stderr)
    sys.exit(code)


def main(args):
    if args == ["--version"]:
        print(os.environ.get("FAKE_HERDR_VERSION", "herdr 0.9.5"))
        return
    if args[:1] != ["plugin"]:
        fail("unsupported")
    verb, rest = args[1], args[2:]
    state = load()
    plugins = state["plugins"]
    if verb == "list" and rest == ["--json"]:
        rows = [{"plugin_id": ident, "enabled": row["enabled"], "plugin_root": row["root"], "actions": []}
                for ident, row in sorted(plugins.items())]
        print(json.dumps({"id": "cli:plugin", "result": {"plugins": rows}}))
    elif verb == "config-dir" and len(rest) == 1:
        directory = config_dir(rest[0])
        directory.mkdir(parents=True, exist_ok=True)
        print(directory)
    elif verb == "link":
        if len(rest) != 1 or rest[0].startswith("-"):
            fail("error: unknown option '%s'" % (rest[0] if rest else ""))
        if "link" in FAILS:
            fail("link failed")
        root = str(Path(rest[0]).resolve())
        ident = manifest(root)["id"]
        if ident in plugins:
            fail("already installed")
        plugins[ident] = {"root": root, "enabled": True}
        save(state)
        # Test hook: a file the server changes while the plugin links, before its startup hook runs.
        if AT_LINK:
            name, _, content = AT_LINK.partition("=")
            (state_dir(ident) / name).write_text(content.replace("\\n", "\n"))
        startup(root, ident)
    elif verb in {"enable", "disable", "unlink"} and len(rest) == 1:
        if rest[0] not in plugins:
            fail("not installed")
        if verb in FAILS:
            fail(verb + " failed")
        if verb == "unlink":
            del plugins[rest[0]]
            save(state)
        else:
            plugins[rest[0]]["enabled"] = verb == "enable"
            save(state)
            if verb == "enable":
                startup(plugins[rest[0]]["root"], rest[0])
    elif verb == "action" and rest[:1] == ["invoke"] and len(rest) == 4 and rest[2] == "--plugin":
        row = plugins.get(rest[3])
        if row is None or not row["enabled"]:
            fail("plugin not enabled")
        if "initialize" in FAILS:
            fail("action failed")
        action = next(a for a in manifest(row["root"])["actions"] if a["id"] == rest[1])
        if run_plugin(row["root"], rest[3], action["command"]):
            fail("action exited non-zero")
    else:
        fail("unsupported")


if __name__ == "__main__":
    main(sys.argv[1:])
