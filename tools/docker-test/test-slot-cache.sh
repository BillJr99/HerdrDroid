#!/usr/bin/env bash
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT=$(mktemp -d "${TMPDIR:-/tmp}/dockrun-slot-cache.XXXXXX")

# A temp HOME without the local-run opt-out marker, so the guard does not turn this test into a
# no-op on a computer that has turned off local Gradle runs.
HOME="$ROOT/home"
export HOME
mkdir -p "$HOME"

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
# a stale daemon directory: the seed must leave it out, so no copied slot home carries daemon locks
mkdir -p "$CACHE/gradle/daemon/9.0"
printf 'lock\n' > "$CACHE/gradle/daemon/9.0/registry.bin.lock"

run_case "slot-unset" unset none
run_case "slot-zero" 0 none
run_case "slot-two" 2 2

# M2: a non-numeric slot is refused with a clear message, not a bash arithmetic error.
: > "$ARGS_LOG"
if env HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$FAKE" HD_TEST_ARGS_LOG="$ARGS_LOG" \
   DOCKRUN_SLOT=p bash "$HERE/docker-test.sh" compile >"$ROOT/slot-bad.log" 2>&1; then
  echo "FAIL [slot-non-numeric]: a non-numeric slot was accepted" >&2
  cat "$ROOT/slot-bad.log" >&2
  exit 1
fi
if ! grep -qi "slot" "$ROOT/slot-bad.log"; then
  echo "FAIL [slot-non-numeric]: no clear message, got:" >&2
  cat "$ROOT/slot-bad.log" >&2
  exit 1
fi
if grep -q "integer expression expected" "$ROOT/slot-bad.log"; then
  echo "FAIL [slot-non-numeric]: a bash arithmetic error instead of a clear message" >&2
  cat "$ROOT/slot-bad.log" >&2
  exit 1
fi

# L2: the seeded slot home excludes the daemon directory (the seed's one content rule).
if [ -e "$CACHE/gradle-2/daemon" ]; then
  echo "FAIL [slot-seed-daemon]: the seeded copy kept daemon/" >&2
  exit 1
fi

# M1: two same-slot starters at once. docker-test.sh's per-user and per-cache locks serialize whole
# runs, so this runs the real script twice with the same slot, a fake flock that locks only the
# per-slot lock (the other locks are taken, then no-op), and a fake docker. Before the fix both
# starters run the check-then-copy with no slot lock: both copy and both move onto the target, so
# one move fails under set -e. With the fix the second waits on the slot lock, then sees the marker.
RACE="$ROOT/race"
mkdir -p "$RACE/home1" "$RACE/home2" "$RACE/bin"
cat > "$RACE/bin/flock" << 'SHIM'
#!/usr/bin/env bash
# fake flock: the per-slot gradle lock is the REAL flock (the script's fd 10 must actually block, or
# the race is not a race); the per-user and per-cache locks are taken and ignored so two runs can
# overlap. The fd argument is the last bare number in the argv, whatever its digit count.
set -euo pipefail
fd=""
for a in "$@"; do
  case "$a" in
    [0-9]|[1-9][0-9]*) fd="$a" ;;
  esac
done
[ -n "$fd" ] || exit 0
p=$(readlink -f "/dev/fd/$fd" 2>/dev/null || true)
[ -n "$p" ] || p=$(readlink -f "/proc/self/fd/$fd" 2>/dev/null || true)
case "$p" in
  */gradle-*.lock) printf '%s %s\n' "$p" "$*" >> "${HD_TEST_FLOCK_LOG:?}"; exec /usr/bin/flock "$@" ;;
  *)
    # fd 10 is the slot lock's fd in docker-test.sh (open_lock 10); if /dev/fd and /proc both fail
    # to resolve it in some sandbox, delegate fd 10 anyway so the race stays a race.
    if [ "$fd" = 10 ]; then printf '%s %s\n' "${HD_TEST_CACHE:-}/gradle-${DOCKRUN_SLOT:-}.lock" "$*" >> "${HD_TEST_FLOCK_LOG:?}"; exec /usr/bin/flock "$@"; fi
    exit 0 ;;
esac
SHIM
chmod +x "$RACE/bin/flock"
# bash's flock builtin would shadow the PATH shim, so disable the builtin for these two runs;
# then the shim really is what handles the per-user/per-cache locks and delegates the slot lock.
cat > "$RACE/bash-env" << 'EOF'
enable -n flock 2>/dev/null || true
EOF
cat > "$RACE/bin/fake-docker" << 'RACE'
#!/usr/bin/env bash
set -euo pipefail
cat >/dev/null || true
printf '%s\n' "$@" > "${HD_TEST_ARGS_LOG:?}"
out=""
prev=""
for a in "$@"; do
  if [ "$prev" = "-v" ]; then
    case "$a" in *:/w/out) out=${a%:/w/out} ;; esac
  fi
  prev="$a"
done
[ -n "$out" ] && printf 'exit=0\n' > "$out/summary.txt"
exit 0
RACE
chmod +x "$RACE/bin/fake-docker"
R1=0; R2=0
env PATH="$RACE/bin:$PATH" BASH_ENV="$RACE/bash-env" ENV="$RACE/bash-env" HOME="$RACE/home1" HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$RACE/bin/fake-docker" HD_TEST_ARGS_LOG="$RACE/args1" HD_TEST_FLOCK_LOG="$RACE/flock.log" DOCKRUN_SLOT=7 \
  bash "$HERE/docker-test.sh" compile >"$RACE/log1" 2>&1 & P1=$!
env PATH="$RACE/bin:$PATH" BASH_ENV="$RACE/bash-env" ENV="$RACE/bash-env" HOME="$RACE/home2" HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$RACE/bin/fake-docker" HD_TEST_ARGS_LOG="$RACE/args2" HD_TEST_FLOCK_LOG="$RACE/flock.log" DOCKRUN_SLOT=7 \
  bash "$HERE/docker-test.sh" compile >"$RACE/log2" 2>&1 & P2=$!
wait $P1 || R1=$?
wait $P2 || R2=$?
if [ "$R1" != 0 ] || [ "$R2" != 0 ]; then
  echo "FAIL [slot-race]: a same-slot starter failed: rc $R1 $R2" >&2
  cat "$RACE/log1" "$RACE/log2" >&2
  exit 1
fi
if [ ! -d "$CACHE/gradle-7/wrapper" ] || [ ! -f "$CACHE/gradle-7/.herdrdroid-seeded" ]; then
  echo "FAIL [slot-race]: gradle-7 not seeded" >&2
  exit 1
fi
if ! grep -Fq "/gradle-7.lock" "$RACE/flock.log"; then
  echo "FAIL [slot-race]: the per-slot gradle lock was not taken through the real flock shim" >&2
  cat "$RACE/flock.log" >&2 2>/dev/null
  exit 1
fi
if ls -d "$CACHE/gradle-7".tmp* >/dev/null 2>&1; then
  echo "FAIL [slot-race]: leftover temp seed dir" >&2
  ls -d "$CACHE/gradle-7".tmp* >&2
  exit 1
fi
if [ -d "$CACHE/gradle-7/daemon" ]; then
  echo "FAIL [slot-race]: the seeded copy kept daemon/" >&2
  exit 1
fi
if ls -d "$CACHE/gradle-7"/gradle-7.tmp* >/dev/null 2>&1 || [ -d "$CACHE/gradle-7/gradle-7" ]; then
  echo "FAIL [slot-race]: a nested copy landed in the slot home" >&2
  ls -d "$CACHE/gradle-7"/gradle-7* 2>/dev/null >&2
  exit 1
fi
for f in "$RACE/args1" "$RACE/args2"; do
  if ! grep -Fq "$CACHE/gradle-7:/w/cache/gradle" "$f"; then
    echo "FAIL [slot-race]: $f has no gradle-7 mount" >&2
    cat "$f" >&2
    exit 1
  fi
done

# M1: a slot home left as an empty or incomplete directory by an interrupted seed is replaced, and
# the seeded copy never nests a .tmp$$ folder inside itself.
mkdir -p "$CACHE/gradle-9"
env HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$FAKE" HD_TEST_ARGS_LOG="$ARGS_LOG" DOCKRUN_SLOT=9 \
  bash "$HERE/docker-test.sh" compile >/dev/null 2>&1
if [ ! -f "$CACHE/gradle-9/.herdrdroid-seeded" ]; then
  echo "FAIL [slot-empty-home]: gradle-9 has no seed marker" >&2
  exit 1
fi
if ls -d "$CACHE/gradle-9".tmp* >/dev/null 2>&1 || ls -d "$CACHE/gradle-9"/gradle-9* >/dev/null 2>&1; then
  echo "FAIL [slot-empty-home]: a temp or nested copy landed inside gradle-9" >&2
  ls -d "$CACHE/gradle-9".tmp* "$CACHE/gradle-9"/gradle-9* 2>/dev/null >&2
  exit 1
fi
if [ "$(find "$CACHE/gradle-9" -maxdepth 1 -mindepth 1 | wc -l)" != "$(find "$CACHE/gradle" -maxdepth 1 -mindepth 1 | wc -l)" ]; then
  echo "FAIL [slot-empty-home]: the seeded home does not hold one copy of the base cache" >&2
  exit 1
fi

# Round 3 M1: the no-flock fallback also moves an empty/partial slot home aside without nesting.
NOFLOCK="$ROOT/noflock"
mkdir -p "$NOFLOCK/bin" "$CACHE/gradle-10"
for tool in bash sh env git tar mkdir mv rm cp ls ln cat grep sed awk head tail cut tr wc find dirname basename mktemp readlink chmod date id stat touch uname; do
  p=$(command -v "$tool" 2>/dev/null || true)
  [ -n "$p" ] && ln -sf "$p" "$NOFLOCK/bin/$tool"
done
cat > "$NOFLOCK/bash-env" << 'EOF'
enable -n flock 2>/dev/null || true
EOF
env PATH="$NOFLOCK/bin" BASH_ENV="$NOFLOCK/bash-env" HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$FAKE" HD_TEST_ARGS_LOG="$ARGS_LOG" DOCKRUN_SLOT=10 \
  bash "$HERE/docker-test.sh" compile >/dev/null 2>&1
if [ ! -f "$CACHE/gradle-10/.herdrdroid-seeded" ]; then
  echo "FAIL [no-flock-empty-home]: gradle-10 has no seed marker" >&2
  exit 1
fi
if ls -d "$CACHE/gradle-10".tmp* >/dev/null 2>&1 || ls -d "$CACHE/gradle-10"/gradle-10* >/dev/null 2>&1; then
  echo "FAIL [no-flock-empty-home]: a temp or nested copy landed inside gradle-10" >&2
  exit 1
fi

# Round 3 L2: leading-zero slot numbers like 007 are rejected cleanly.
if env HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$FAKE" HD_TEST_ARGS_LOG="$ARGS_LOG" DOCKRUN_SLOT=007 \
  bash "$HERE/docker-test.sh" compile >/dev/null 2>&1; then
  echo "FAIL [leading-zero-slot]: expected DOCKRUN_SLOT=007 to fail" >&2
  exit 1
fi

# Round 4 L1: out-of-range integer slot numbers are rejected cleanly without bash arithmetic overflow.
if env HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$FAKE" HD_TEST_ARGS_LOG="$ARGS_LOG" DOCKRUN_SLOT=99999999999999999999 \
  bash "$HERE/docker-test.sh" compile >"$ROOT/slot-overflow.log" 2>&1; then
  echo "FAIL [overflow-slot]: expected huge DOCKRUN_SLOT to fail" >&2
  exit 1
fi
if grep -q "integer expression expected" "$ROOT/slot-overflow.log"; then
  echo "FAIL [overflow-slot]: bash arithmetic error on huge DOCKRUN_SLOT" >&2
  cat "$ROOT/slot-overflow.log" >&2
  exit 1
fi

# Round 4 M1: incomplete slot homes (wrapper/ without marker, or marker without wrapper/) are both reseeded.
mkdir -p "$CACHE/gradle-11/wrapper"
env HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$FAKE" HD_TEST_ARGS_LOG="$ARGS_LOG" DOCKRUN_SLOT=11 \
  bash "$HERE/docker-test.sh" compile >/dev/null 2>&1
if [ ! -f "$CACHE/gradle-11/.herdrdroid-seeded" ] || [ ! -d "$CACHE/gradle-11/wrapper/dists" ]; then
  echo "FAIL [wrapper-without-marker]: gradle-11 was not reseeded" >&2
  exit 1
fi

mkdir -p "$CACHE/gradle-12"
: > "$CACHE/gradle-12/.herdrdroid-seeded"
env HD_TEST_CACHE="$CACHE" HD_TEST_OUT="$OUT" HD_DOCKER="$FAKE" HD_TEST_ARGS_LOG="$ARGS_LOG" DOCKRUN_SLOT=12 \
  bash "$HERE/docker-test.sh" compile >/dev/null 2>&1
if [ ! -f "$CACHE/gradle-12/.herdrdroid-seeded" ] || [ ! -d "$CACHE/gradle-12/wrapper/dists" ]; then
  echo "FAIL [marker-without-wrapper]: gradle-12 was not reseeded" >&2
  exit 1
fi

echo "ok"
