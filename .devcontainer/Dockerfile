# HerdrDroid build image for GitHub Codespaces and local dev containers: JDK 17 and the Android SDK
# packages CI installs (platforms;android-34, build-tools;34.0.0, platform-tools), baked into the image so
# the first Gradle run does not download them. Gradle itself comes from ./gradlew.
FROM mcr.microsoft.com/devcontainers/base:ubuntu-24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-17-jdk-headless unzip curl \
    && apt-get clean && rm -rf /var/lib/apt/lists/*
ENV ANDROID_HOME=/opt/android-sdk ANDROID_SDK_ROOT=/opt/android-sdk
RUN curl -fsSL -o /tmp/clt.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip \
    && mkdir -p "$ANDROID_HOME/cmdline-tools" && unzip -q /tmp/clt.zip -d /tmp/clt \
    && mv /tmp/clt/cmdline-tools "$ANDROID_HOME/cmdline-tools/latest" && rm -rf /tmp/clt /tmp/clt.zip \
    && (yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses > /dev/null) \
    && "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-34" "build-tools;34.0.0" "platform-tools" > /dev/null \
    && chown -R vscode:vscode "$ANDROID_HOME"
ENV PATH="${PATH}:/opt/android-sdk/platform-tools:/opt/android-sdk/cmdline-tools/latest/bin"
