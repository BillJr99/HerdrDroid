#!/usr/bin/env bash
# Real end-to-end run of board_setup.py against the real herdr 0.9.5 binary with a fresh HOME.
# Run it in a throwaway python:3.12 container with /work holding: herdr (the binary), plugin/ (board.py,
# herdr-plugin.toml, README.md) and board_setup.py from app/src/main/assets. Never on a real server.
# Usage: e2e.sh fresh|adopt|initialize   (one scenario per throwaway container)
set -euo pipefail
SCENARIO=$1
export HOME=/tmp/home-$SCENARIO
mkdir -p "$HOME/.local/bin"
cp /work/herdr "$HOME/.local/bin/herdr"
H=$HOME/.local/bin/herdr
export HERDR_BIN_PATH=$H PATH=$HOME/.local/bin:$PATH
git config --global user.name e2e >/dev/null 2>&1 || true
STORE=$HOME/.local/state/herdr/plugins/herdrdroid.board
TARGET=$HOME/.local/share/herdrdroid/plugins/board
BUNDLE=$(python3 - <<'PY'
import base64, hashlib, json
files = {}
for name in ("board.py", "herdr-plugin.toml", "README.md"):
    data = open("/work/plugin/" + name, "rb").read()
    files[name] = {"bytes": base64.b64encode(data).decode(), "sha256": hashlib.sha256(data).hexdigest()}
print(json.dumps(files))
PY
)
setup() { printf '%s' "$BUNDLE" | python3 -I -B -c "$(cat /work/board_setup.py)" "$@"; }
probe() { python3 -I -B -c "$(cat /work/board_setup.py)" probe < /dev/null; }
snapshot() { echo "rev=$(git -C "$STORE" rev-parse HEAD) id=$(cat "$STORE/.board-id") cards=$(git -C "$STORE" ls-tree --name-only HEAD cards/ | wc -l) commits=$(git -C "$STORE" rev-list --count HEAD) tree=$(git -C "$STORE" ls-tree -r HEAD | sha256sum | cut -c1-16)"; }
fail() { echo "E2E FAIL: $*"; exit 1; }

$H --version
# Start the real headless herdr server so startup hooks and plugin actions run as on a real server.
setsid "$H" server > "$HOME/server.log" 2>&1 < /dev/null &
for _ in $(seq 1 50); do [ -S "$HOME/.config/herdr/herdr.sock" ] && break; sleep 0.2; done
[ -S "$HOME/.config/herdr/herdr.sock" ] || { cat "$HOME/server.log"; fail "herdr server did not start"; }
echo "herdr server running"

if [ "$SCENARIO" = adopt ]; then
  # A store without its plugin: a populated store made by board.py itself, .git and .board-id, no plugin linked.
  mkdir -p "$HOME/tools" && cp /work/plugin/board.py "$HOME/tools/"
  for i in 1 2 3 4 5; do
    printf '{"title":"Existing card %s","by":"e2e"}' "$i" | python3 -I -B "$HOME/tools/board.py" --store "$STORE" create > /dev/null
  done
  BEFORE=$(snapshot); echo "before: $BEFORE"
  LISTING_BEFORE=$(ls -A "$STORE" | sort | tr '\n' ' ')
fi

if [ "$SCENARIO" = initialize ]; then
  # Plugin installed by hand (disabled), no board yet.
  TARGET=$HOME/herdr-plugins/board; mkdir -p "$TARGET"; cp /work/plugin/* "$TARGET/"
  # This herdr build rejects an option before the path ("unknown option: PATH"), so it goes after.
  "$H" plugin link "$TARGET" --disabled > /dev/null
  echo "probe: $(probe)"
  REPLY=$(setup); echo "create with a registered plugin: $REPLY"
  echo "$REPLY" | python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["ok"] is False and "already registered" in r["reason"], r'
  REPLY=$(setup initialize); echo "initialize: $REPLY"
  echo "$REPLY" | python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["ok"] is True and r["mode"] == "initialize", r'
  [ -d "$STORE/.git" ] && [ -f "$STORE/.board-id" ] || fail "initialize made no store"
else
echo "probe: $(probe)"
"$H" plugin list --json | python3 -c 'import json,sys; assert json.load(sys.stdin)["result"]["plugins"] == [], "plugin already present"'
fi

if [ "$SCENARIO" = initialize ]; then
  :
elif [ "$SCENARIO" = fresh ]; then
  REPLY=$(setup); echo "create: $REPLY"
  echo "$REPLY" | python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["ok"] is True, r'
  [ -f "$TARGET/.board-setup-nonce" ] || fail "fresh install has no setup nonce"
else
  REPLY=$(setup); echo "create on existing store: $REPLY"
  echo "$REPLY" | python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["ok"] is False and "existing board" in r["reason"], r'
  [ ! -e "$TARGET" ] || fail "refused create left plugin files"
  REPLY=$(setup adopt); echo "adopt: $REPLY"
  echo "$REPLY" | python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["ok"] is True and r["mode"] == "adopt" and r["cards"] == 5, r'
  AFTER=$(snapshot); echo "after:  $AFTER"
  [ "$BEFORE" = "$AFTER" ] || fail "store changed by adoption"
  [ "$LISTING_BEFORE" = "$(ls -A "$STORE" | sort | tr '\n' ' ')" ] || fail "store files changed"
  [ ! -e "$TARGET/.board-setup-nonce" ] && [ ! -e "$STORE/.board-setup-nonce" ] || fail "adoption wrote a setup nonce"
fi

"$H" plugin list --json | python3 -c '
import json,sys
rows = json.load(sys.stdin)["result"]["plugins"]
assert [(r["plugin_id"], r["enabled"], r["plugin_root"]) for r in rows] == [("herdrdroid.board", True, sys.argv[1])], rows
print("plugin list: herdrdroid.board enabled at", sys.argv[1])' "$TARGET"
INFO=$(python3 -I -B "$TARGET/board.py" info < /dev/null); echo "info: $INFO"
echo "$INFO" | python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["ok"] and r["store_id"] == open(sys.argv[1]).read().strip(), r' "$STORE/.board-id"
printf '{"title":"Made after setup","by":"e2e"}' | python3 -I -B "$TARGET/board.py" create | python3 -c 'import json,sys; assert json.load(sys.stdin)["ok"]'
echo "probe after: $(probe)"
REPLY=$(setup adopt); echo "second setup (no-op): $REPLY"
echo "$REPLY" | python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["ok"] is False and "already registered" in r["reason"] and "rollback" not in r, r'
"$H" server stop > /dev/null 2>&1 || true
echo "E2E OK $SCENARIO cards=$(git -C "$STORE" ls-tree --name-only HEAD cards/ | wc -l)"
