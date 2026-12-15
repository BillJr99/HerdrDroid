#!/usr/bin/env bash
# Tests for the local-run opt-out guard in docker-test.sh.
#
# A computer can turn off local Gradle runs by creating $HOME/.herdrdroid-no-local-docker-test.
# The script must print that file, say it did not run, and exit 3 before it touches docker, takes a
# lock or checks a path. This test needs no Docker and no Gradle, so it runs on any host.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT=$(mktemp -d "${TMPDIR:-/tmp}/docker-test-guard.XXXXXX")

# A fake docker that records any call, so the test can prove the guard ran before docker.
CALLED="$ROOT/docker-called"
mkdir -p "$ROOT/bin"
cat > "$ROOT/bin/docker" << 'FAKE'
#!/usr/bin/env bash
printf 'called\n' > "${GUARD_FAKE_DOCKER_CALLED:?}"
exit 0
FAKE
chmod +x "$ROOT/bin/docker"

MARKER_TEXT='Run the same tests on a build host, e.g. bill-dockrun --copy . -- ./gradlew --no-daemon testDebugUnitTest --tests "<pattern>"'

# Case 1: the marker is present. The script prints it, prints the guard line, exits 3, and never
# calls docker.
HOME_WITH="$ROOT/home-with"
mkdir -p "$HOME_WITH"
printf '%s\n' "$MARKER_TEXT" > "$HOME_WITH/.herdrdroid-no-local-docker-test"
rc=0
env HOME="$HOME_WITH" PATH="$ROOT/bin:$PATH" GUARD_FAKE_DOCKER_CALLED="$CALLED" \
  bash "$HERE/docker-test.sh" compile >"$ROOT/with.out" 2>"$ROOT/with.err" || rc=$?
if [ "$rc" != 3 ]; then
  echo "FAIL [marker]: expected exit 3, got $rc" >&2
  cat "$ROOT/with.out" "$ROOT/with.err" >&2
  exit 1
fi
if ! grep -Fq "$MARKER_TEXT" "$ROOT/with.err"; then
  echo "FAIL [marker]: the marker file's text was not printed to stderr" >&2
  cat "$ROOT/with.err" >&2
  exit 1
fi
if ! grep -Fq "docker-test.sh was not run (local runs are turned off on this computer)" "$ROOT/with.err"; then
  echo "FAIL [marker]: the guard line is missing" >&2
  cat "$ROOT/with.err" >&2
  exit 1
fi
if [ -f "$CALLED" ]; then
  echo "FAIL [marker]: docker was called" >&2
  exit 1
fi

# Case 1b: a fake DOCKRUN_SLOT must not bypass the marker. The stall this guard exists for was two
# panes running the script with DOCKRUN_SLOT=1 set by hand.
rc=0
env HOME="$HOME_WITH" PATH="$ROOT/bin:$PATH" GUARD_FAKE_DOCKER_CALLED="$CALLED" DOCKRUN_SLOT=1 \
  bash "$HERE/docker-test.sh" compile >"$ROOT/with-slot.out" 2>"$ROOT/with-slot.err" || rc=$?
if [ "$rc" != 3 ]; then
  echo "FAIL [marker+dockrun-slot]: expected exit 3, got $rc" >&2
  cat "$ROOT/with-slot.out" "$ROOT/with-slot.err" >&2
  exit 1
fi
if ! grep -Fq "docker-test.sh was not run" "$ROOT/with-slot.err"; then
  echo "FAIL [marker+dockrun-slot]: the guard line is missing" >&2
  exit 1
fi
if [ -f "$CALLED" ]; then
  echo "FAIL [marker+dockrun-slot]: docker was called" >&2
  exit 1
fi

# Case 1c: a marker with no trailing newline must not glue the guard line onto its last line.
# Case 1 writes its fixture with a trailing newline, so only this case catches a regression back
# to a plain `cat` of the marker file.
HOME_NONL="$ROOT/home-nonl"
mkdir -p "$HOME_NONL"
printf '%s' "$MARKER_TEXT" > "$HOME_NONL/.herdrdroid-no-local-docker-test"
rc=0
env HOME="$HOME_NONL" PATH="$ROOT/bin:$PATH" GUARD_FAKE_DOCKER_CALLED="$CALLED" \
  bash "$HERE/docker-test.sh" compile >"$ROOT/nonl.out" 2>"$ROOT/nonl.err" || rc=$?
if [ "$rc" != 3 ]; then
  echo "FAIL [marker-no-newline]: expected exit 3, got $rc" >&2
  cat "$ROOT/nonl.out" "$ROOT/nonl.err" >&2
  exit 1
fi
# The marker text and the guard line must each be a whole line of their own.
if ! grep -Fxq "$MARKER_TEXT" "$ROOT/nonl.err"; then
  echo "FAIL [marker-no-newline]: the marker's last line was glued to the guard line" >&2
  cat "$ROOT/nonl.err" >&2
  exit 1
fi
if [ "$(tail -n 1 "$ROOT/nonl.err")" != "docker-test.sh was not run (local runs are turned off on this computer)" ]; then
  echo "FAIL [marker-no-newline]: the guard line is not on its own last line" >&2
  cat "$ROOT/nonl.err" >&2
  exit 1
fi
if [ -f "$CALLED" ]; then
  echo "FAIL [marker-no-newline]: docker was called" >&2
  exit 1
fi

# Case 2: no marker and a valid mode. The script must get PAST the guard and fail later (it cannot
# find a repository around a script that lives in a temp copy), proving the guard did not fire.
HOME_WITHOUT="$ROOT/home-without"
mkdir -p "$HOME_WITHOUT"
rc=0
env HOME="$HOME_WITHOUT" PATH="$ROOT/bin:$PATH" GUARD_FAKE_DOCKER_CALLED="$CALLED" \
  bash "$HERE/docker-test.sh" compile >"$ROOT/without.out" 2>"$ROOT/without.err" || rc=$?
# Without the marker the script is free to run, so its exit code is its own business (here the
# real docker run cannot start inside this sandbox). What must not happen is the guard sentence.
if grep -Fq "docker-test.sh was not run" "$ROOT/without.err" "$ROOT/without.out"; then
  echo "FAIL [no-marker]: the guard fired without a marker" >&2
  cat "$ROOT/without.err" >&2
  exit 1
fi
# And the guard must still be off, so the script got as far as invoking docker.
if [ ! -f "$CALLED" ]; then
  echo "FAIL [no-marker]: docker was never reached, so the guard may still be blocking" >&2
  exit 1
fi

# Case 3: a marked host must show the marker even for a mode the script rejects, so a user with
# the opt-out set cannot mistake the usage line for "local runs are allowed". It builds its own
# marked home, so it does not depend on a variable another case happened to leave set.
HOME_BADMODE="$ROOT/home-badmode"
mkdir -p "$HOME_BADMODE"
printf '%s\n' "$MARKER_TEXT" > "$HOME_BADMODE/.herdrdroid-no-local-docker-test"
rc=0
env HOME="$HOME_BADMODE" PATH="$ROOT/bin:$PATH" GUARD_FAKE_DOCKER_CALLED="$CALLED" \
  bash "$HERE/docker-test.sh" bogus >"$ROOT/badmode.out" 2>"$ROOT/badmode.err" || rc=$?
if ! grep -Fq "docker-test.sh was not run" "$ROOT/badmode.err"; then
  echo "FAIL [marker+bad-mode]: the marker was not shown before the usage check" >&2
  cat "$ROOT/badmode.err" >&2
  exit 1
fi

echo "ok"
