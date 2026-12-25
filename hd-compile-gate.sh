#!/usr/bin/env bash
# hd235: the compile gate before every push (main, unit test, instrumented test sources).
# The Android SDK and the Gradle caches live in a folder that survives the throwaway container, so later runs are quick.
set -euo pipefail
WORK=/work
CACHE=/cache
mkdir -p "$CACHE"
export ANDROID_HOME="$CACHE/sdk"
export GRADLE_USER_HOME="$CACHE/gradle"
if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
  apt-get update -qq >/dev/null && apt-get install -y -qq unzip curl >/dev/null
  curl -fsSL -o /tmp/clt.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  rm -rf /tmp/clt && unzip -q /tmp/clt.zip -d /tmp/clt
  mkdir -p "$ANDROID_HOME/cmdline-tools" && mv /tmp/clt/cmdline-tools "$ANDROID_HOME/cmdline-tools/latest"
fi
# The licence files must exist before sdkmanager installs anything; the prompt form does not work non-interactively.
mkdir -p "$ANDROID_HOME/licenses"
printf '\n8933bad161af4178b1185d1a37fbf41ea5269c55\nd56f5187479451eabf01fb78af6dfcb131a6481e\n24333f8a63b6825ea9c5514f83c2829b004d1fee' > "$ANDROID_HOME/licenses/android-sdk-license"
printf '\n84831b9409646a918e30573bab4c9c91346d8abd' > "$ANDROID_HOME/licenses/android-sdk-preview-license"
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null 2>&1 || true
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-34" "build-tools;34.0.0" "platform-tools" >/dev/null
cd "$WORK"
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew --no-daemon --console=plain \
  compileDebugKotlin compileDebugUnitTestKotlin compileDebugAndroidTestKotlin
