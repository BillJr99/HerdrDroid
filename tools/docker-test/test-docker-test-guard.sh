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

# Case 2: no marker. The guard is off, so the script gets past it and fails on the usage check
# (exit 2), proving the guard did not fire.
HOME_WITHOUT="$ROOT/home-without"
mkdir -p "$HOME_WITHOUT"
rc=0
env HOME="$HOME_WITHOUT" PATH="$ROOT/bin:$PATH" GUARD_FAKE_DOCKER_CALLED="$CALLED" \
  bash "$HERE/docker-test.sh" bogus >"$ROOT/without.out" 2>"$ROOT/without.err" || rc=$?
if [ "$rc" != 2 ]; then
  echo "FAIL [no-marker]: expected the usage exit 2 past the guard, got $rc" >&2
  cat "$ROOT/without.out" "$ROOT/without.err" >&2
  exit 1
fi
if [ -f "$CALLED" ]; then
  echo "FAIL [no-marker]: docker was called" >&2
  exit 1
fi

echo "ok"
