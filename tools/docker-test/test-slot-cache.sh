#!/usr/bin/env bash
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT=$(mktemp -d "${TMPDIR:-/tmp}/dockrun-slot-cache.XXXXXX")

CACHE="$ROOT/cache"
OUT="$ROOT/out"
ARGS_LOG="$ROOT/docker-args.txt"
FAKE="$ROOT/fake-docker"
mkdir -p "$CACHE" "$OUT"

cat > "$FAKE" << 'FAKE'
#!/usr/bin/env bash
set -euo pipefail
# consume stdin (git archive pipe)
cat >/dev/null || true
printf '%s\n' "$@" > "${HD_TEST_ARGS_LOG:?}"
# find host path mounted at /w/out and write a summary docker-test.sh expects
out=""
prev=""
for a in "$@"; do
  if [ "$prev" = "-v" ]; then
    case "$a" in *:/w/out) out=${a%:/w/out} ;; esac
  fi
  prev="$a"
done
if [ -n "$out" ]; then
  printf 'exit=0\n' > "$out/summary.txt"
fi
exit 0
FAKE
chmod +x "$FAKE"

run_case() {
  local name=$1 slot=$2 expect_slot=$3
  : > "$ARGS_LOG"
  if [ "$slot" = "unset" ]; then
    env -u DOCKRUN_SLOT HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$FAKE" HD_TEST_ARGS_LOG="$ARGS_LOG" bash "$HERE/docker-test.sh" compile >/dev/null
  else
    env HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$FAKE" HD_TEST_ARGS_LOG="$ARGS_LOG" DOCKRUN_SLOT="$slot" bash "$HERE/docker-test.sh" compile >/dev/null
  fi

  if [ "$expect_slot" = "none" ]; then
    if grep -Eq 'gradle-[0-9]+:/w/cache/gradle' "$ARGS_LOG"; then
      echo "FAIL [$name]: unexpected slot gradle mount" >&2
      cat "$ARGS_LOG" >&2
      exit 1
    fi
  else
    if ! grep -Fq "$CACHE/gradle-$expect_slot:/w/cache/gradle" "$ARGS_LOG"; then
      echo "FAIL [$name]: missing gradle-$expect_slot mount" >&2
      cat "$ARGS_LOG" >&2
      exit 1
    fi
    if [ ! -d "$CACHE/gradle-$expect_slot" ]; then
      echo "FAIL [$name]: gradle-$expect_slot not seeded" >&2
      exit 1
    fi
    if ls -d "$CACHE/gradle-$expect_slot".tmp* >/dev/null 2>&1; then
      echo "FAIL [$name]: leftover temp seed dir" >&2
      ls -d "$CACHE/gradle-$expect_slot".tmp* >&2
      exit 1
    fi
  fi
}

# seed a base gradle cache so slot copy has something to copy
mkdir -p "$CACHE/gradle/wrapper/dists"

run_case "slot-unset" unset none
run_case "slot-zero" 0 none
run_case "slot-two" 2 2

echo "ok"
