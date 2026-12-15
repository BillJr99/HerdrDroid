#!/usr/bin/env bash
# Ensure adb and the Android emulator are reachable and booted before running
# an instrumented test command. Retries boot once after `adb kill-server` and
# a clean AVD restart when adb is unreachable or boot passes the timeout;
# never retries a real test command failure.
set -uo pipefail

if [ "$#" -lt 1 ]; then
  echo "usage: $0 <command> [args...]" >&2
  exit 2
fi

ADB_BIN="${ADB_BIN:-adb}"
EMULATOR_BIN="${EMULATOR_BIN:-emulator}"
EMULATOR_BOOT_TIMEOUT="${EMULATOR_BOOT_TIMEOUT:-600}"
EMULATOR_POLL_INTERVAL="${EMULATOR_POLL_INTERVAL:-2}"
EMULATOR_OPTIONS="${EMULATOR_OPTIONS:--no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -camera-back none}"

wait_for_device() {
  local deadline=$(( $(date +%s) + EMULATOR_BOOT_TIMEOUT ))
  local state=""
  local boot=""

  if ! "$ADB_BIN" start-server; then
    return 1
  fi

  while true; do
    state="$("$ADB_BIN" get-state 2>/dev/null | tr -d '\r\n')"
    if [ "$state" = "device" ]; then
      boot="$("$ADB_BIN" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n')"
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

  if command -v "$EMULATOR_BIN" >/dev/null 2>&1; then
    local avd="${AVD_NAME:-}"
    if [ -z "$avd" ]; then
      avd="$("$EMULATOR_BIN" -list-avds 2>/dev/null | head -n 1 | tr -d '\r\n')"
    fi
    if [ -n "$avd" ]; then
      pkill -f "qemu-system-" >/dev/null 2>&1 || true
      # shellcheck disable=SC2086
      nohup "$EMULATOR_BIN" -avd "$avd" -no-snapshot-load $EMULATOR_OPTIONS >/tmp/emulator-retry.log 2>&1 &
    fi
  fi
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
