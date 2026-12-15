#!/usr/bin/env bash
# Prefetch Robolectric's android-all jars before the tests (card hd2218-ci-robolectric).
#
# Robolectric downloads its android-all jars from Maven Central at test time. A failed
# download fails every Robolectric test at once, and the Gradle retry waits only 20 s. This
# script downloads the jars for the SDK levels the tests actually use, with retries and
# backoff, into the local Maven repository the tests read. It is called by build.yml and
# lane-gate.yml before the Tests step, and the workflows cache the result keyed by the
# Robolectric version (saved even when the tests fail).
#
# Usage: bash scripts/prefetch-robolectric.sh
#   M2_REPOSITORY  local Maven repository (default ~/.m2/repository)
#   ROBOLECTRIC_REPO_URL  Maven base URL (default https://repo.maven.apache.org/maven2)
set -euo pipefail

REPO=$(cd "$(dirname "$0")/.." && pwd)
cd "$REPO"

M2=${M2_REPOSITORY:-$HOME/.m2/repository}
BASE_URL=${ROBOLECTRIC_REPO_URL:-https://repo.maven.apache.org/maven2}

ROBO_VERSION=$(sed -n 's/.*org\.robolectric:robolectric:\([0-9][0-9.]*\).*/\1/p' app/build.gradle.kts | head -1)
if [ -z "$ROBO_VERSION" ]; then
  echo "prefetch-robolectric: no org.robolectric:robolectric version in app/build.gradle.kts" >&2
  exit 1
fi

# Robolectric's preinstrumented-jar suffix for the version in use (DefaultSdkProvider).
case "$ROBO_VERSION" in
  4.13*) SUFFIX="i6" ;;
  4.14*) SUFFIX="i7" ;;
  *) SUFFIX="i6" ;;
esac

# The SDK levels the tests use, from @Config(sdk = [N]) in the unit and shared tests.
SDKS=$(grep -rhoE '@Config\(sdk = \[[0-9]+' app/src/test app/src/sharedTest 2>/dev/null \
  | grep -oE '[0-9]+' | sort -un)
if [ -z "$SDKS" ]; then
  echo "prefetch-robolectric: no @Config(sdk = [N]) found; defaulting to 34" >&2
  SDKS=34
fi

# Robolectric's AndroidVersions: SDK level -> ro.build.version.release, as used in the
# android-all artifact name (Robolectric 4.13's DefaultSdkProvider).
android_version() {
  case "$1" in
    34) echo "14" ;;
    33) echo "13" ;;
    32) echo "12.1" ;;
    31) echo "12" ;;
    30) echo "11" ;;
    29) echo "10" ;;
    28) echo "9" ;;
    27) echo "8.1.0" ;;
    26) echo "8.0.0_r4" ;;
    25) echo "7.1.0_r7" ;;
    24) echo "7.0.0_r1" ;;
    23) echo "6.0.1_r3" ;;
    22) echo "5.1.1_r9" ;;
    21) echo "5.0.2_r3" ;;
    *) echo "" ;;
  esac
}

# The GitHub runner has curl; a bare ubuntu container may not, so install it when neither
# curl nor wget is present.
if ! command -v curl >/dev/null 2>&1 && ! command -v wget >/dev/null 2>&1; then
  if command -v apt-get >/dev/null 2>&1; then
    apt-get update -qq && apt-get install -y -qq --no-install-recommends curl ca-certificates
  fi
fi

fetch() { # fetch URL DEST
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL --retry 2 --connect-timeout 20 -o "$2" "$1"
  elif command -v wget >/dev/null 2>&1; then
    wget -q -O "$2" "$1"
  else
    echo "prefetch-robolectric: neither curl nor wget is available" >&2
    return 1
  fi
}

META_URL="$BASE_URL/org/robolectric/android-all-instrumented/maven-metadata.xml"
if command -v curl >/dev/null 2>&1; then
  META=$(curl -fsSL --retry 2 --connect-timeout 20 "$META_URL")
elif command -v wget >/dev/null 2>&1; then
  META=$(wget -q -O - "$META_URL")
else
  echo "prefetch-robolectric: neither curl nor wget is available" >&2
  exit 1
fi

failed=0
for sdk in $SDKS; do
  prefix=$(android_version "$sdk")
  if [ -z "$prefix" ]; then
    echo "prefetch-robolectric: no android-all mapping for SDK $sdk" >&2
    failed=1
    continue
  fi
  version=$(printf '%s\n' "$META" | grep -oE '<version>[^<]+</version>' \
    | sed -E 's/<\/?version>//g' \
    | grep -E "^${prefix}-robolectric-.*-${SUFFIX}$" \
    | sort -V | tail -1)
  if [ -z "$version" ]; then
    echo "prefetch-robolectric: no android-all-instrumented $prefix-*-$SUFFIX for SDK $sdk" >&2
    failed=1
    continue
  fi

  dir="$M2/org/robolectric/android-all-instrumented/$version"
  jar="$dir/android-all-instrumented-$version.jar"
  if [ -f "$jar" ]; then
    echo "prefetch-robolectric: $version already present"
    continue
  fi
  mkdir -p "$dir"

  ok=0
  for attempt in 1 2 3 4 5; do
    rm -f "$jar.tmp" "$jar.sha512.tmp" \
      "$dir/android-all-instrumented-$version.pom.tmp" \
      "$dir/android-all-instrumented-$version.pom.sha512.tmp"
    base="$BASE_URL/org/robolectric/android-all-instrumented/$version/android-all-instrumented-$version"
    if fetch "$base.jar" "$jar.tmp" \
       && fetch "$base.jar.sha512" "$jar.sha512.tmp" \
       && fetch "$base.pom" "$dir/android-all-instrumented-$version.pom.tmp" \
       && fetch "$base.pom.sha512" "$dir/android-all-instrumented-$version.pom.sha512.tmp"; then
      mv "$jar.tmp" "$jar"
      mv "$jar.sha512.tmp" "$jar.sha512"
      mv "$dir/android-all-instrumented-$version.pom.tmp" "$dir/android-all-instrumented-$version.pom"
      mv "$dir/android-all-instrumented-$version.pom.sha512.tmp" "$dir/android-all-instrumented-$version.pom.sha512"
      echo "prefetch-robolectric: fetched $version"
      ok=1
      break
    fi
    rm -f "$jar.tmp" "$jar.sha512.tmp" \
      "$dir/android-all-instrumented-$version.pom.tmp" \
      "$dir/android-all-instrumented-$version.pom.sha512.tmp"
    if [ "$attempt" -lt 5 ]; then
      sleep $((attempt * 5))
    fi
  done
  if [ "$ok" -ne 1 ]; then
    echo "prefetch-robolectric: giving up on $version after 5 attempts" >&2
    failed=1
  fi
done

exit "$failed"
