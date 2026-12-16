#!/usr/bin/env bash
# Tests for the local-run opt-out guard in docker-test.sh.
#
# A computer can turn off local Gradle runs by creating $HOME/.herdrdroid-no-local-docker-test.
# The script must print that file, say it did not run, and exit 3 before it touches docker, takes a
# lock or checks a path. This test needs no Docker and no Gradle, so it runs on any host.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# Outer run: run this script twice with a private TMPDIR and prove that nothing is left behind.
if [ -z "${GUARD_TEST_INNER:-}" ]; then
  OUTER="$(mktemp -d)"
  trap 'rm -rf "$OUTER"' EXIT
  for i in 1 2; do
    GUARD_TEST_INNER=1 TMPDIR="$OUTER" bash "${BASH_SOURCE[0]}" > "$OUTER.run$i" 2>&1 || { cat "$OUTER.run$i" >&2; rm -f "$OUTER.run"*; echo "FAIL [leftovers]: inner run $i failed" >&2; exit 1; }
  done
  rm -f "$OUTER.run"*
  [ -z "$(ls -A "$OUTER")" ] || { echo "FAIL [leftovers]: two runs left files behind:" >&2; ls -A "$OUTER" >&2; exit 1; }
  echo ok
  exit 0
fi
# One fixed work folder, reused by every run, so repeated runs never pile up temp folders in /tmp.
# Every case rewrites its own files; a lock keeps two runs on one host from sharing it.
ROOT="${TMPDIR:-/tmp}/docker-test-guard-$(id -u)"
mkdir -p "$ROOT"
[ "$(stat -c %a "$ROOT")" = 700 ] && [ -O "$ROOT" ] || { echo "FAIL [root]: fixture root is not a private folder owned by this user: $ROOT" >&2; exit 1; }
if command -v flock > /dev/null 2>&1; then exec 9> "$ROOT.lock"; flock 9; fi
# The unreadable-marker case sets mode 000; put it back at exit and before the next run.
trap 'chmod -R u+rwX "$ROOT" 2>/dev/null || true' EXIT
chmod -R u+rwX "$ROOT"

# A fake docker that records any call, so the test can prove the guard ran before docker.
CALLED="$ROOT/docker-called"
mkdir -p "$ROOT/bin"
cat > "$ROOT/bin/docker" << 'FAKE'
#!/usr/bin/env bash
printf 'called\n' > "${GUARD_FAKE_DOCKER_CALLED:?}"
exit 0
FAKE
chmod +x "$ROOT/bin/docker"

GUARD_LINE="docker-test.sh was not run (local runs are turned off on this computer)"
MARKER_L1='Local runs are off here. Run the same tests on a build host, e.g.'
MARKER_L2='bill-dockrun --copy . -- ./gradlew --no-daemon testDebugUnitTest --tests "<pattern>"'

fail() { echo "FAIL [$1]: $2" >&2; shift 2; [ $# -eq 0 ] || cat "$@" >&2; exit 1; }

# run_case NAME HOME_DIR [VAR=VALUE ...] -- ARGS...
# Runs docker-test.sh with HOME set to HOME_DIR (the guard reads $HOME, so every case passes its own)
# and leaves the exit code in RC and the output in $ROOT/NAME.out and $ROOT/NAME.err. A case uses only
# its own home folder, so no case depends on a variable or file another case left behind.
run_case() {
  local name=$1 home=$2; shift 2
  local envs=()
  while [ "$1" != -- ]; do envs+=("$1"); shift; done
  shift
  : > "$CALLED"   # empty means docker was not called
  RC=0
  env HOME="$home" PATH="$ROOT/bin:$PATH" GUARD_FAKE_DOCKER_CALLED="$CALLED" "${envs[@]}" \
    bash "$HERE/docker-test.sh" "$@" >"$ROOT/$name.out" 2>"$ROOT/$name.err" || RC=$?
}

# mk_home NAME [nl|nonl|none]: a fresh home with a two-line marker (trailing newline, none, or no marker).
mk_home() {
  local d="$ROOT/home-$1"
  mkdir -p "$d"
  case "${2:-nl}" in
    nl) printf '%s\n%s\n' "$MARKER_L1" "$MARKER_L2" > "$d/.herdrdroid-no-local-docker-test" ;;
    nonl) printf '%s\n%s' "$MARKER_L1" "$MARKER_L2" > "$d/.herdrdroid-no-local-docker-test" ;;
    none) ;;
  esac
  printf '%s' "$d"
}

# The guard must print the marker's lines unchanged, then the guard line, and nothing else.
check_marker_output() {
  local name=$1
  printf '%s\n%s\n%s\n' "$MARKER_L1" "$MARKER_L2" "$GUARD_LINE" > "$ROOT/$name.want"
  cmp -s "$ROOT/$name.want" "$ROOT/$name.err" || fail "$name" "stderr is not marker lines then the guard line" "$ROOT/$name.err"
  [ ! -s "$ROOT/$name.out" ] || fail "$name" "unexpected stdout" "$ROOT/$name.out"
  [ ! -s "$CALLED" ] || fail "$name" "docker was called"
}

# Case 1: the marker is present. The script prints it, prints the guard line, exits 3, never calls docker.
H=$(mk_home with nl)
run_case marker "$H" -- compile
[ "$RC" = 3 ] || fail marker "expected exit 3, got $RC" "$ROOT/marker.out" "$ROOT/marker.err"
check_marker_output marker

# Case 1b: a fake DOCKRUN_SLOT must not bypass the marker. The stall this guard exists for was two
# panes running the script with DOCKRUN_SLOT=1 set by hand.
H=$(mk_home slot nl)
run_case marker-slot "$H" DOCKRUN_SLOT=1 -- compile
[ "$RC" = 3 ] || fail marker-slot "expected exit 3, got $RC" "$ROOT/marker-slot.out" "$ROOT/marker-slot.err"
check_marker_output marker-slot

# Case 1c: a marker with no trailing newline must not glue the guard line onto its last line.
H=$(mk_home nonl nonl)
run_case marker-no-newline "$H" -- compile
[ "$RC" = 3 ] || fail marker-no-newline "expected exit 3, got $RC" "$ROOT/marker-no-newline.out" "$ROOT/marker-no-newline.err"
check_marker_output marker-no-newline

# Case 1d: an unreadable marker still gets the guard line and exit 3, not bash's own error and exit 1.
# Skipped when the file stays readable anyway (running as root).
H=$(mk_home unreadable nl)
chmod 000 "$H/.herdrdroid-no-local-docker-test"
if [ ! -r "$H/.herdrdroid-no-local-docker-test" ]; then
  run_case marker-unreadable "$H" -- compile
  [ "$RC" = 3 ] || fail marker-unreadable "expected exit 3, got $RC" "$ROOT/marker-unreadable.err"
  grep -Fqx "$GUARD_LINE" "$ROOT/marker-unreadable.err" || fail marker-unreadable "guard line missing" "$ROOT/marker-unreadable.err"
  [ ! -s "$CALLED" ] || fail marker-unreadable "docker was called"
fi

# Case 2: no marker and a valid mode. The script must get PAST the guard (it reaches docker), so the
# guard did not fire. Its later exit code is its own business.
H=$(mk_home without none)
run_case no-marker "$H" -- compile
if grep -Fq "docker-test.sh was not run" "$ROOT/no-marker.err" "$ROOT/no-marker.out"; then
  fail no-marker "the guard fired without a marker" "$ROOT/no-marker.err"
fi
[ -s "$CALLED" ] || fail no-marker "docker was never reached, so the guard may still be blocking"

# Case 3: a marked host shows the marker even for a mode the script rejects, so a user with the
# opt-out set cannot mistake the usage line for "local runs are allowed".
H=$(mk_home badmode nl)
run_case marker-bad-mode "$H" -- bogus
[ "$RC" = 3 ] || fail marker-bad-mode "expected exit 3, got $RC" "$ROOT/marker-bad-mode.err"
check_marker_output marker-bad-mode

echo "ok"
