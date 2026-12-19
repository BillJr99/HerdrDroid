#!/usr/bin/env bash
# Run the release acceptance rows on an Android emulator with a normal debug build: the recorded agent
# screens, the app's real activity and a recording host in place of SSH. No signing key, no real host,
# no real agent. A pass here is emulator proof only; it never makes a signed-release receipt
# (tools/release-acceptance.sh does that, on the exact signed APK).
#
#   tools/ci/emulator_acceptance.sh docker [OUT]   build and run in a throwaway container with /dev/kvm
#   tools/ci/emulator_acceptance.sh run [OUT]      build and run on an emulator that is already up
#   tools/ci/emulator_acceptance.sh clean          remove the two volumes "docker" keeps between runs
#
# OUT (default out/emulator-acceptance) gets results.txt, the instrumentation and device logs, and the
# digest of the APK that was tested. The exit status is 0 only when every row ran and passed.
#
# EMULATOR_ACCEPTANCE_RUNNER is a command that runs one shell command string on a Docker host, with
# standard input and output passed through (default: this machine). A runner that names its own
# containers sets DOCKRUN_NAME there. EMULATOR_ACCEPTANCE_MIN_FREE_GB (default 18) is the free space
# the Docker host must keep: the first run adds about 5 GB of SDK, system image and Gradle cache.
# Test: python3 -I tools/ci/test_emulator_acceptance.py
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
app=com.billmongan.herdrdroid
# Which part of the rows to run, so that CI can run the parts side by side: rows (1 to 7), cards (8 and 9),
# small (8 and 9 on a small screen), keyboard (10, and the new pane's sheet) or all.
part=${EMULATOR_ACCEPTANCE_PART:-all}
case $part in
  rows) judged="1 2 3 4 5 6 7" ;;
  cards|small) judged="8 9" ;;
  keyboard) judged="10" ;;
  all) judged="1 2 3 4 5 6 7 8 9 10" ;;
  *) echo "EMULATOR_ACCEPTANCE_PART is rows, cards, small, keyboard or all, not $part" >&2; exit 2 ;;
esac
rows_1_to_7=$app.acceptance.ChatSendAcceptanceTest,$app.acceptance.ApprovalAcceptanceTest,$app.acceptance.ViewsAcceptanceTest
title_bar=$app.acceptance.ViewsAcceptanceTest#row9TitleBarStaysStill
secret_window=$app.acceptance.ViewsAcceptanceTest#row10SecretWindowScrollsAndSavesWithTheKeyboardUp
new_pane_sheet=$app.acceptance.ViewsAcceptanceTest#theNewPaneSheetComesToRest,$app.acceptance.ViewsAcceptanceTest#theNewPaneSheetForADraftComesToRest
rows_8_and_9=$app.acceptance.MovingCardAcceptanceTest,$title_bar
sdk_volume=herdrdroid-emulator-sdk
gradle_volume=herdrdroid-emulator-gradle
image=eclipse-temurin:17-jdk
begin=@@emulator-acceptance-results@@
end=@@emulator-acceptance-end@@

# A library server that answers "too many requests" fails a build for no fault of the code: wait and go on from there.
build() {
  local log try
  log=$(mktemp)
  for try in 1 2 3 4 5; do
    ./gradlew --no-daemon --console=plain -Pkotlin.compiler.execution.strategy=in-process assembleDebug assembleDebugAndroidTest 2>&1 | tee "$log"
    [ "${PIPESTATUS[0]}" = 0 ] && return 0
    grep -q "Received status code 429" "$log" || return 1
    echo "download refused (429), try $try of 5"
    sleep 90
  done
  return 1
}

# One line for each test: "row N PASS|FAIL|SKIP class test". A test that never finished is a FAIL.
results() {
  tr -d '\r' < "$1" | awk '
    function put(state) { printf "row %s %s %s %s\n", row, state, class, test; open = 0 }
    /^INSTRUMENTATION_STATUS: class=/ { class = substr($0, 31); sub(/.*\./, "", class) }
    /^INSTRUMENTATION_STATUS: test=/ { test = substr($0, 30) }
    /^INSTRUMENTATION_STATUS_CODE: / {
      code = $2
      if (class == "ChatSendAcceptanceTest") row = 1
      else if (class == "ApprovalAcceptanceTest") row = 4
      else if (class == "MovingCardAcceptanceTest") row = 8
      else if (match(test, /^row[0-9]+/)) row = substr(test, 4, RLENGTH - 3)
      else row = "-"
      if (code == 1) open = 1
      else if (code == 0) put("PASS")
      else if (code == -3 || code == -4) put("SKIP")
      else put("FAIL")
    }
    END { if (open) put("FAIL") }'
}

# Every row must have run and passed, and the runner must have finished.
verdict() {
  local row bad=0 pass other
  for row in $judged; do
    pass=$(grep -c "^row $row PASS " "$1" || true)
    other=$(grep "^row $row " "$1" | grep -vc "^row $row PASS " || true)
    if [ "$pass" -gt 0 ] && [ "$other" -eq 0 ]; then echo "row $row: passed on the emulator ($pass tests)"
    else echo "row $row: NOT passed ($pass passed, $other failed or skipped)"; bad=1; fi
  done
  if grep -q '^row - FAIL' "$1"; then echo "screen and parser checks: NOT passed"; bad=1; fi
  return "$bad"
}

# One instrumentation run: instrument LOG CLASSES [ARGUMENT...]. A run that hangs still leaves its device log.
instrument() {
  local log=$1 classes=$2; shift 2
  timeout 1800 adb shell am instrument -w -r "$@" -e class "$classes" "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee "$log" || true
  if ! grep -Eq '^INSTRUMENTATION_CODE: -1' "$log" || grep -Eq 'INSTRUMENTATION_FAILED|shortMsg=' "$log"; then
    echo "$(basename "$log"): the test run did not finish"; return 1
  fi
}

run_tests() {
  local out=$1 status=0
  local apk=app/build/outputs/apk/debug/app-debug.apk
  if [ "$(adb shell getprop ro.boot.qemu | tr -d '\r')" != 1 ] && [ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]; then
    echo "The connected device is not an emulator; nothing was installed." >&2
    return 1
  fi
  sha256sum "$apk" > "$out/apk.sha256"
  adb install -r "$apk"
  adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
  adb logcat -G 16M || true
  adb logcat -c || true
  if [ "$part" = all ] || [ "$part" = rows ]; then
    instrument "$out/instrumentation.log" "$rows_1_to_7" -e notClass "$title_bar,$secret_window,$new_pane_sheet" || status=1
    # The signed release's own suite of composable and parser checks, here on the debug build.
    instrument "$out/instrumentation-composables.log" "$app.ui.ReleaseAcceptanceTest" -e releaseAcceptance true || status=1
  fi
  if [ "$part" = all ] || [ "$part" = cards ]; then
    instrument "$out/instrumentation-cards.log" "$rows_8_and_9" || status=1
    # The title bar once more with the phone's text set larger.
    adb shell settings put system font_scale 1.3
    instrument "$out/instrumentation-large-text.log" "$title_bar" || status=1
    adb shell settings put system font_scale 1.0
  fi
  if [ "$part" = all ] || [ "$part" = small ]; then
    # A small phone, where a card's options are closer together and fewer fit.
    adb shell wm size 320x640; adb shell wm density 160
    instrument "$out/instrumentation-small.log" "$rows_8_and_9" || status=1
    adb shell wm size reset; adb shell wm density reset
  fi
  if [ "$part" = all ] || [ "$part" = keyboard ]; then
    adb shell settings put secure show_ime_with_hard_keyboard 1
    # A phone of the usual width, about 411 dp: the new pane's sheet never settles there in the unit tests.
    adb shell wm density 420
    instrument "$out/instrumentation-411dp.log" "$secret_window,$new_pane_sheet" || status=1
    adb shell wm size 320x640; adb shell wm density 160
    instrument "$out/instrumentation-keyboard-small.log" "$secret_window,$new_pane_sheet" || status=1
    adb shell wm size reset; adb shell wm density reset
  fi
  adb logcat -d > "$out/logcat.txt" || true
  grep -ohE '(MOVING \[|SCROLL |TITLE |SECRET |SHEET |HUNG ).*' "$out/logcat.txt" > "$out/moving-cards.txt" || true
  for log in "$out"/instrumentation*.log; do
    case $log in *-small.log) results "$log" | sed 's/$/ (320x640)/' ;; *-large-text.log) results "$log" | sed 's/$/ (text 1.3)/' ;; *-411dp.log) results "$log" | sed 's/$/ (411 dp)/' ;; *) results "$log" ;; esac
  done > "$out/results.txt"
  verdict "$out/results.txt" | tee "$out/summary.txt" || status=1
  return "$status"
}

free_gb() { df -P -BG "$1" | awk 'NR == 2 { print $4 + 0 }'; }
need_space() {
  local free min=${EMULATOR_ACCEPTANCE_MIN_FREE_GB:-18}
  free=$(free_gb /sdk)
  echo "free disk: ${free} GB (floor ${min} GB)"
  [ "$free" -ge "$min" ] || { echo "Stopping: less than ${min} GB free." >&2; exit 1; }
}

# Inside the container: source on standard input, /sdk and /root/.gradle from the kept volumes.
container() {
  mkdir -p /work /out
  tar -x -C /work
  cd /work
  need_space
  export ANDROID_HOME=/sdk ANDROID_AVD_HOME=/avd AVD_NAME=acceptance
  export PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH
  export DEBIAN_FRONTEND=noninteractive
  apt-get -qq update
  apt-get -qq install -y --no-install-recommends curl unzip procps libpulse0 libnss3 libnspr4 libx11-6 libx11-xcb1 libxcb1 \
    libxcomposite1 libxcursor1 libxdamage1 libxi6 libxtst6 libxkbfile1 libasound2t64 libgl1 libdbus-1-3 > /out/apt.log
  if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
    curl -fsSL -o /tmp/tools.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
    unzip -q /tmp/tools.zip -d /tmp/tools
    mkdir -p "$ANDROID_HOME/cmdline-tools"
    mv /tmp/tools/cmdline-tools "$ANDROID_HOME/cmdline-tools/latest"
  fi
  yes 2>/dev/null | sdkmanager --licenses > /out/sdk.log 2>&1 || true
  # The same API level as the CI emulator job. That automated-test image is small and quick, but has no keyboard.
  local system="system-images;android-30;aosp_atd;x86_64"
  if [ "$part" = keyboard ]; then system="system-images;android-34;default;x86_64"; fi
  local packages=("platform-tools" "emulator" "platforms;android-34" "build-tools;34.0.0" "$system")
  # A download that breaks off is tried once more; a second failure shows why.
  sdkmanager "${packages[@]}" >> /out/sdk.log 2>&1 || sdkmanager "${packages[@]}" >> /out/sdk.log 2>&1 ||
    { tail -20 /out/sdk.log; return 1; }
  need_space
  local status=0
  # The build ends before the emulator starts, so the two never share the container's memory.
  if build 2>&1 | tee /out/build.log; then
    mkdir -p "$ANDROID_AVD_HOME"
    echo no | avdmanager create avd -n "$AVD_NAME" -k "$system" -d pixel_5 > /out/avd.log 2>&1
    local options="-no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -camera-back none -no-snapshot -no-metrics -memory 2048 -cores 2 -partition-size 2048"
    # shellcheck disable=SC2086
    emulator -avd "$AVD_NAME" $options > /out/emulator.log 2>&1 &
    EMULATOR_OPTIONS=$options EMULATOR_PORT=5554 bash tools/ci/emulator_boot.sh bash tools/ci/emulator_acceptance.sh test /out || status=$?
    adb emu kill > /dev/null 2>&1 || true
  else
    status=1
  fi
  du -sh /sdk /root/.gradle | tee /out/disk.txt
  need_space || true
  echo "exit $status" > /out/status.txt
  echo "$begin"
  tar -cz -C /out . | base64
  echo "$end"
  return "$status"
}

# The tracked and new files of this checkout. Ignored files (keys, builds), results and kept release APKs stay out.
source_tar() {
  git ls-files -z -co --exclude-standard | while IFS= read -r -d '' f; do
    case $f in release/*|out/*) ;; *) if [ -f "$f" ]; then printf '%s\0' "$f"; fi ;; esac
  done | tar -c --null -T -
}

on_docker_host() {
  # shellcheck disable=SC2086
  ${EMULATOR_ACCEPTANCE_RUNNER:-bash -c} "$1"
}

in_docker() {
  local out=$1 status=0
  if [ "$part" = all ]; then
    # The parts need different system images: one container after the other, each with its own results folder.
    for part in rows cards small keyboard; do mkdir -p "$out/$part"; in_docker "$out/$part" || status=1; done
    return "$status"
  fi
  source_tar | on_docker_host "docker run -i --rm --name \${DOCKRUN_NAME:-herdrdroid-emulator-\$\$} --device /dev/kvm --memory 5g --shm-size 1g \
-e EMULATOR_ACCEPTANCE_MIN_FREE_GB=${EMULATOR_ACCEPTANCE_MIN_FREE_GB:-18} -e EMULATOR_ACCEPTANCE_PART=$part -v $sdk_volume:/sdk -v $gradle_volume:/root/.gradle \
$image bash -c 'mkdir -p /src && cat > /src/src.tar && tar -xf /src/src.tar -C /tmp tools/ci/emulator_acceptance.sh && bash /tmp/tools/ci/emulator_acceptance.sh container < /src/src.tar'" \
    2>&1 | tee "$out/run.raw" | awk -v b="$begin" -v e="$end" '$0 == b { skip = 1 } !skip { print; fflush() } $0 == e { skip = 0 }' || status=1
  awk -v b="$begin" -v e="$end" '$0 == e { on = 0 } on { print } $0 == b { on = 1 }' "$out/run.raw" | base64 -d | tar -xz -C "$out" || status=1
  rm "$out/run.raw"
  { git rev-parse HEAD; git status --porcelain; } > "$out/source.txt"
  [ "$(cat "$out/status.txt" 2>/dev/null)" = "exit 0" ] || status=1
  return "$status"
}

mode=${1:-}
out=${2:-out/emulator-acceptance}
case $mode in
  docker|run|test) cd "$here/../.."; mkdir -p "$out"; out=$(cd "$out" && pwd) ;;
esac
case $mode in
  docker) in_docker "$out" ;;
  run) build; run_tests "$out" ;;
  test) run_tests "$out" ;;
  container) container ;;
  clean) on_docker_host "docker volume rm $sdk_volume $gradle_volume" ;;
  results) results "${2:?}" ;;
  verdict) verdict "${2:?}" ;;
  *) sed -n '2,19p' "${BASH_SOURCE[0]}" >&2; exit 2 ;;
esac
