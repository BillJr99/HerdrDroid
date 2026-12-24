#!/usr/bin/env bash
# One part of the tour on the emulator that is running: emulator.sh 2/6 (docs/tour.md).
set -euo pipefail
adb shell wm size 720x1560
adb shell wm density 280
exec ./gradlew --no-daemon --console=plain connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.billmongan.herdrdroid.tour.TourTest \
  "-Pandroid.testInstrumentationRunnerArguments.tour=$1"
