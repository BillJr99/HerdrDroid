#!/usr/bin/env bash
# One part of the tour on the emulator that is running: emulator.sh 2/6, or its times: emulator.sh speed (docs/tour.md).
set -uo pipefail
# The emulator's screen is 320 by 640 and can be at most doubled: at this density that is 411 by 822 dp.
adb shell wm size 640x1280
adb shell wm density 249
adb logcat -c
class=TourTest
[ "$1" = speed ] && class=SpeedTest
timeout 28m ./gradlew --no-daemon --console=plain connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class="com.billmongan.herdrdroid.tour.$class" \
  "-Pandroid.testInstrumentationRunnerArguments.tour=$1"
status=$?
# A run that was cut off has not copied its pictures yet.
out=app/build/outputs/connected_android_test_additional_output
if [ -z "$(find "$out" -name '*.jsonl' 2>/dev/null)" ]; then
  mkdir -p "$out"
  adb shell 'ls -d /sdcard/Android/media/*/additional_test_output' | tr -d '\r' | while read -r dir; do adb pull "$dir" "$out/" </dev/null; done
fi
mkdir -p app/build/reports/androidTests
adb logcat -d -v time '*:W' | tail -n 4000 > app/build/reports/androidTests/logcat.txt
exit $status
