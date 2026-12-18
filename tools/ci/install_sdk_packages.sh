#!/usr/bin/env bash
# install_sdk_packages.sh
# Retry up to 3 times to install required SDK packages.
# Returns 0 on success, non-zero on failure.

set -euo pipefail

# Ensure ANDROID_HOME is set
if [[ -z "${ANDROID_HOME:-}" ]]; then
    export ANDROID_HOME="/usr/local/lib/android/sdk"
fi

MAX_ATTEMPTS=3
ATTEMPT=0

install_packages() {
    sdkmanager "platform-tools" "platforms;android-30" "system-images;android-30;x86_64" "emulator" > /tmp/sdkmanager.log 2>&1
    if [ $? -eq 0 ]; then
        # Check if system image exists
        if [[ -f "${ANDROID_HOME}/system-images/android-30/x86_64/system.img" ]]; then
            echo "SDK packages installed successfully."
            rm -f /tmp/sdkmanager.log
            return 0
        else
            echo "System image missing after sdkmanager run. Will retry."
            return 1
        fi
    else
        echo "sdkmanager failed with exit code $?."
        return 1
    fi
}

attempt=0
while (( ATTEMPT < MAX_ATTEMPTS )); do
    ((ATTEMPT++))
    echo "Attempt $ATTEMPT of $MAX_ATTEMPTS to install SDK packages..."
    if install_packages; then
        echo "Success on attempt $ATTEMPT"
        exit 0
    else
        echo "Attempt $ATTEMPT failed."
        # Clean up partial image folder
        rm -rf "${ANDROID_HOME}/system-images/android-30/x86_64"
        # Remove temp log
        rm -f /tmp/sdkmanager.log
        # continue to next attempt
    fi
done

echo "Failed to install SDK packages after $MAX_ATTEMPT attempts" >&2
exit 1
```

<|message|>
<tool_call>
<function=bash>
<parameter=command>
chmod +x /home/bill/Documents/workspace/agent-wt/hd2220b-ci-image-retry/tools/ci/install_sdk_packages.sh