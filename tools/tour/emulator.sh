#!/usr/bin/env bash
# One part of the tour on the emulator that is running: emulator.sh 2/10, its memory, half the widths each: emulator.sh
# memory-1 or memory-2, or its times beside those of the version in the folder "before": emulator.sh speed, or whether a
# card keeps its place, half the cards each: emulator.sh still-1 or still-2 (docs/tour.md).
set -uo pipefail
# The emulator's screen is 320 by 640 and can be at most doubled: at this density that is 411 by 822 dp.
adb shell wm size 640x1280
adb shell wm density 249
adb logcat -c
out=app/build/outputs/connected_android_test_additional_output
# A run that was cut off or failed: what each thread of the app was doing, and the log.
why() {
  adb root >/dev/null; adb wait-for-device
  adb shell 'for p in $(pidof com.billmongan.herdrdroid); do debuggerd -j $p; done' > "$out/stacks-$1.txt" 2>&1
  adb logcat -d -v time | tail -n 6000 > "$out/logcat-$1.txt"
}
if [ "$1" = speed ]; then
  # Two versions take turns on the same emulator, because two runners are not equally fast.
  app=com.billmongan.herdrdroid
  on=/sdcard/Android/media/$app/additional_test_output
  mkdir -p "$out"
  status=0
  before_ok=0
  reports=()
  for run in 1 2; do
    for version in before now; do
      apks=app/build/outputs/apk
      [ $version = before ] && apks=before/$apks
      adb uninstall $app >/dev/null; adb uninstall $app.test >/dev/null
      adb install -g $apks/debug/app-debug.apk && adb install -g $apks/androidTest/debug/app-debug-androidTest.apk || exit 1
      adb shell mkdir -p $on
      timeout 9m adb shell am instrument -w -e class $app.tour.SpeedTest -e tour speed -e additionalTestOutputDir $on \
        $app.test/androidx.test.runner.AndroidJUnitRunner | tee run.txt
      result=("${PIPESTATUS[@]}")
      if [[ $version == before && ${result[0]} == 124 && ${result[1]} == 0 ]]; then
        echo "Comparison run before-$run timed out after 9 minutes." >&2
        why "$version-$run"
        continue
      fi
      report=speed-$version-$run.txt
      if [[ ${result[*]} == "0 0" ]] && grep -q '^OK' run.txt && adb pull "$on/speed.txt" "$report" && [[ -s $report ]]; then
        reports+=("$report")
        if [[ $version == before ]]; then before_ok=1; fi
      else
        status=1
        why "$version-$run"
      fi
    done
  done
  if (( ! before_ok )); then echo "No comparison run finished." >&2; status=1; fi
  python3 -I tools/tour/speed.py "${reports[@]}" | tee "$out/speed.txt" || status=1
  exit $status
fi
if [[ "$1" = still-* ]]; then
  # With the animations of a real phone: without them a scroll there and back is over within one frame.
  for scale in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $scale 1; done
  app=com.billmongan.herdrdroid
  on=/sdcard/Android/media/$app/additional_test_output
  apks=app/build/outputs/apk
  mkdir -p "$out"
  adb install -g $apks/debug/app-debug.apk && adb install -g $apks/androidTest/debug/app-debug-androidTest.apk || exit 1
  adb shell mkdir -p $on
  timeout 30m adb shell am instrument -w -e class $app.tour.StillTest -e tour "$1" -e additionalTestOutputDir $on \
    $app.test/androidx.test.runner.AndroidJUnitRunner | tee run.txt
  adb pull $on "$out/"
  grep -q '^OK' run.txt || { why "$1"; exit 1; }
  exit 0
fi
class=TourTest
[[ "$1" = memory-* ]] && class=MemoryTest
timeout 28m ./gradlew --no-daemon --console=plain connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class="com.billmongan.herdrdroid.tour.$class" \
  "-Pandroid.testInstrumentationRunnerArguments.tour=$1"
status=$?
# A run that was cut off has not copied its pictures yet.
if [ -z "$(find "$out" -name '*.jsonl' 2>/dev/null)" ]; then
  mkdir -p "$out"
  adb shell 'ls -d /sdcard/Android/media/*/additional_test_output' | tr -d '\r' | while read -r dir; do adb pull "$dir" "$out/" </dev/null; done
fi
mkdir -p app/build/reports/androidTests
adb logcat -d -v time '*:W' | tail -n 4000 > app/build/reports/androidTests/logcat.txt
exit $status
