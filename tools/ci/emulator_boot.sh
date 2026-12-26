#!/usr/bin/env bash
# Ensure adb and the Android emulator are reachable and booted before running
# an instrumented test command. Retries boot once after `adb kill-server` and
# a clean AVD restart when adb is unreachable or boot passes the timeout;
# never retries a real test command failure.
#
# android-emulator-runner waits for the device itself and only then runs its `script`, so this runs
# after that wait. It targets the device the runner launched: EMULATOR_PORT (the runner exports it)
# or the single device adb sees, so the wait and the restart are about the same emulator the tests
# will use, and the retry is not spent on a device that is not there.
# Test: python3 -I tools/ci/test_emulator_boot.py
set -uo pipefail

if [ "$#" -lt 1 ]; then
  echo "usage: $0 <command> [args...]" >&2
  exit 2
fi

ADB_BIN="${ADB_BIN:-adb}"
# The android-emulator-runner puts only cmdline-tools and platform-tools on PATH, so the emulator is
# looked up under ANDROID_HOME (the runner's SDK root); an explicit EMULATOR_BIN still wins.
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
if [ -z "${EMULATOR_BIN:-}" ]; then
  EMULATOR_BIN="$ANDROID_HOME/emulator/emulator"
fi
EMULATOR_BOOT_TIMEOUT="${EMULATOR_BOOT_TIMEOUT:-600}"
EMULATOR_POLL_INTERVAL="${EMULATOR_POLL_INTERVAL:-2}"
EMULATOR_OPTIONS="${EMULATOR_OPTIONS:--no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -camera-back none}"
EMULATOR_PORT="${EMULATOR_PORT:-}"

# The device the runner launched, as adb names it; empty means "let adb pick the only one".
adb_target() {
  if [ -n "$EMULATOR_PORT" ]; then
    echo "emulator-$EMULATOR_PORT"
    return
  fi
  local serial
  serial="$("$ADB_BIN" devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1; exit}')"
  echo "${serial:-emulator-5554}"
}

wait_for_device() {
  local target
  target="$(adb_target)"
  local deadline=$(( $(date +%s) + EMULATOR_BOOT_TIMEOUT ))
  local state=""
  local boot=""

  if ! "$ADB_BIN" start-server; then
    return 1
  fi

  while true; do
    state="$("$ADB_BIN" -s "$target" get-state 2>/dev/null | tr -d '\r\n')"
    if [ "$state" = "device" ]; then
      boot="$("$ADB_BIN" -s "$target" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n')"
      if [ "$boot" = "1" ]; then
        return 0
      fi
    fi

    if [ "$(date +%s)" -ge "$deadline" ]; then
      return 1
    fi

    if [ "$EMULATOR_POLL_INTERVAL" -gt 0 ] 2>/dev/null; then
      sleep "$EMULATOR_POLL_INTERVAL"
    else
      sleep 0.05
    fi
  done
}

restart_avd_clean() {
  "$ADB_BIN" kill-server >/dev/null 2>&1 || true

  if [ -n "${EMULATOR_RESTART_CMD:-}" ]; then
    bash -c "$EMULATOR_RESTART_CMD"
    return $?
  fi

  if [ ! -x "$EMULATOR_BIN" ]; then
    echo "::error::emulator binary not found: $EMULATOR_BIN (set EMULATOR_BIN or ANDROID_HOME)" >&2
    return 1
  fi
  local avd="${AVD_NAME:-}"
  if [ -z "$avd" ]; then
    avd="$("$EMULATOR_BIN" -list-avds 2>/dev/null | head -n 1 | tr -d '\r\n')"
  fi
  if [ -z "$avd" ]; then
    echo "::error::no AVD to restart (set AVD_NAME or create one with avdmanager)" >&2
    return 1
  fi
  # The emulator launched by the runner was not started by this script, so find it by its command
  # line: any process with the argument pair "-avd <name>" (the emulator wrapper and its qemu child
  # both carry it). The name is compared as plain text, never as a regex.
  local pids
  pids="$(ps -eo pid=,args= 2>/dev/null | awk -v avd="$avd" -v self="$$" '
    $1 != self { for (i = 2; i < NF; i++) if ($i == "-avd" && $(i + 1) == avd) { print $1; break } }')"
  # shellcheck disable=SC2086
  [ -n "$pids" ] && kill $pids >/dev/null 2>&1
  local log_dir="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
  # shellcheck disable=SC2086
  nohup "$EMULATOR_BIN" -avd "$avd" -no-snapshot-load $EMULATOR_OPTIONS >"$log_dir/emulator-retry-$avd.log" 2>&1 &
  return 0
}

if ! wait_for_device; then
  echo "::warning::adb unreachable or emulator boot timed out; killing adb server and retrying boot once" >&2
  restart_avd_clean || true
  if ! wait_for_device; then
    echo "::error::emulator boot failed after retry" >&2
    exit 1
  fi
fi

"$@"
result=$?
# Include the plugin state pictures in the existing emulator report.
if [[ "$*" == *connectedDebugAndroidTest* ]]; then
  output=app/build/outputs/connected_android_test_additional_output
  reports=app/build/reports/androidTests
  if [[ -d "$output" && -d "$reports" ]]; then
    find "$output" -name 'plugin-power-*.png' -type f -exec cp {} "$reports/" \;
  fi
fi
exit "$result"
