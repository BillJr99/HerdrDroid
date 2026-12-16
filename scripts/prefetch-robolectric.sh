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
# A jar that will not download is a warning, not a failed run: the tests still run, and the
# Gradle retry plus the restored cache still apply. Only a version this script cannot map,
# or a missing Robolectric version, is a hard error.
#
# Usage: bash scripts/prefetch-robolectric.sh
#   M2_REPOSITORY  local Maven repository (default ~/.m2/repository)
#   ROBOLECTRIC_REPO_URL  Maven base URL (default https://repo.maven.apache.org/maven2)
#   ROBOLECTRIC_MIRROR_URL  Maven Central mirror tried after each failed attempt on the base URL
#     (default Google's mirror, https://maven-central.storage-download.googleapis.com/maven2).
#     Maven Central answers 429 to busy GitHub runners, and the mirror serves the same files;
#     every jar is still checked against its published sha512.
set -euo pipefail

REPO=$(cd "$(dirname "$0")/.." && pwd)
cd "$REPO"

M2=${M2_REPOSITORY:-$HOME/.m2/repository}
BASE_URL=${ROBOLECTRIC_REPO_URL:-https://repo.maven.apache.org/maven2}
MIRROR_URL=${ROBOLECTRIC_MIRROR_URL:-https://maven-central.storage-download.googleapis.com/maven2}

ROBO_VERSION=$(sed -n 's/.*org\.robolectric:robolectric:\([0-9][0-9.]*\).*/\1/p' app/build.gradle.kts | head -1)
if [ -z "$ROBO_VERSION" ]; then
  echo "prefetch-robolectric: no org.robolectric:robolectric version in app/build.gradle.kts" >&2
  exit 1
fi

# Robolectric's preinstrumented-jar suffix for the version in use (DefaultSdkProvider).
case "$ROBO_VERSION" in
  4.13*) SUFFIX="i6" ;;
  4.14*) SUFFIX="i7" ;;
  *)
    echo "prefetch-robolectric: unknown Robolectric version $ROBO_VERSION; add its PREINSTRUMENTED_VERSION suffix" >&2
    exit 1
    ;;
esac

# The SDK levels the tests use: every level in an @Config(sdk = [N, ...]) in the unit and shared
# tests, plus targetSdk, which Robolectric uses for a test that names no sdk.
TARGET_SDK=$(sed -n 's/.*targetSdk[[:space:]]*=[[:space:]]*\([0-9][0-9]*\).*/\1/p' app/build.gradle.kts | head -1)
SDKS=$( { grep -rhoE 'sdk[[:space:]]*=[[:space:]]*\[[0-9, ]+\]' app/src/test app/src/sharedTest 2>/dev/null \
  | grep -oE '[0-9]+'; [ -n "$TARGET_SDK" ] && echo "$TARGET_SDK"; } | sort -un || true)
if [ -z "$SDKS" ]; then
  echo "prefetch-robolectric: no @Config(sdk = [N]) or targetSdk found; defaulting to 34" >&2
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
    curl -fsSL --connect-timeout 20 -o "$2" "$1"
  elif command -v wget >/dev/null 2>&1; then
    wget -q -O "$2" "$1"
  else
    echo "prefetch-robolectric: neither curl nor wget is available" >&2
    return 1
  fi
}

# fetch URL DEST with the same 5 attempts and growing sleep as the jars, trying the mirror after
# each failed attempt on the base URL; DEST is removed on every failed attempt so a partial file
# is never left behind.
fetch_retry() { # URL DEST
  local url=$1 dest=$2 attempt
  for attempt in 1 2 3 4 5; do
    if fetch "$url" "$dest"; then return 0; fi
    rm -f "$dest"
    if [ "${url#"$BASE_URL"/}" != "$url" ] && fetch "$MIRROR_URL/${url#"$BASE_URL"/}" "$dest"; then return 0; fi
    rm -f "$dest"
    [ "$attempt" -lt 5 ] && sleep $((attempt * 5))
  done
  return 1
}

# The sha512 of FILE, or empty when no tool can read it.
sha512_of() { # FILE
  if command -v sha512sum >/dev/null 2>&1; then sha512sum "$1" 2>/dev/null | cut -d' ' -f1
  elif command -v shasum >/dev/null 2>&1; then shasum -a 512 "$1" 2>/dev/null | cut -d' ' -f1
  else echo ""; fi
}

# True when FILE's sha512 matches the published SHA_FILE (a bare hex digest). A truncated or
# corrupted jar fails here, so it is never left where the tests will find it.
digest_ok() { # FILE SHA_FILE
  local file=$1 sha=$2 expected actual
  [ -f "$file" ] || return 1
  [ -s "$sha" ] || return 1
  expected=$(tr -d '\r\n' < "$sha" | awk '{print $1}')
  [ -n "$expected" ] || return 1
  actual=$(sha512_of "$file" || true)
  [ -n "$actual" ] && [ "$expected" = "$actual" ]
}

failed=0
warn() { echo "::warning::prefetch-robolectric: $*" >&2; failed=1; }

# True when the local Maven repository already has a complete, verified jar + pom pair for VERSION.
cache_entry_ok() { # VERSION
  local v=$1 d stem
  d="$M2/org/robolectric/android-all-instrumented/$v"
  stem="$d/android-all-instrumented-$v"
  digest_ok "$stem.jar" "$stem.jar.sha512" && digest_ok "$stem.pom" "$stem.pom.sha512"
}

# Print the newest locally cached, verified version matching PREFIX-robolectric-*-SUFFIX, if any.
find_cached_version() { # PREFIX
  local prefix=$1 root="$M2/org/robolectric/android-all-instrumented" candidate ver=""
  [ -d "$root" ] || return 1
  while IFS= read -r candidate; do
    [ -n "$candidate" ] || continue
    if cache_entry_ok "$candidate"; then
      ver=$candidate
    fi
  done < <(
    find "$root" -mindepth 1 -maxdepth 1 -type d -printf '%f\n' 2>/dev/null \
      | grep -E "^${prefix}-robolectric-.*-${SUFFIX}$" \
      | sort -V || true
  )
  [ -n "$ver" ] || return 1
  printf '%s\n' "$ver"
}

# Resolve every SDK locally first; during a Maven Central outage a complete warm cache must make
# zero network calls (not even maven-metadata.xml).
missing_sdks=()
for sdk in $SDKS; do
  prefix=$(android_version "$sdk")
  if [ -z "$prefix" ]; then
    warn "no android-all mapping for SDK $sdk"
    continue
  fi
  if cached=$(find_cached_version "$prefix"); then
    echo "prefetch-robolectric: $cached already present"
  else
    missing_sdks+=("$sdk")
  fi
done

if [ "${#missing_sdks[@]}" -eq 0 ]; then
  if [ "$failed" -ne 0 ]; then
    echo "::warning::prefetch-robolectric: some jars were not prefetched; the tests will download them" >&2
  fi
  exit 0
fi

META_URL="$BASE_URL/org/robolectric/android-all-instrumented/maven-metadata.xml"
META_TMP=$(mktemp)
if ! fetch_retry "$META_URL" "$META_TMP"; then
  rm -f "$META_TMP"
  warn "cannot read $META_URL; the tests will download the jars themselves"
  exit 0
fi
META=$(cat "$META_TMP")
rm -f "$META_TMP"

for sdk in "${missing_sdks[@]}"; do
  prefix=$(android_version "$sdk")
  version=$(printf '%s\n' "$META" | grep -oE '<version>[^<]+</version>' \
    | sed -E 's/<\/?version>//g' \
    | grep -E "^${prefix}-robolectric-.*-${SUFFIX}$" \
    | sort -V | tail -1 || true)
  if [ -z "$version" ]; then
    warn "no android-all-instrumented $prefix-*-$SUFFIX for SDK $sdk"
    continue
  fi

  dir="$M2/org/robolectric/android-all-instrumented/$version"
  jar="$dir/android-all-instrumented-$version.jar"
  sha="$dir/android-all-instrumented-$version.jar.sha512"
  mkdir -p "$dir"
  base="$BASE_URL/org/robolectric/android-all-instrumented/$version/android-all-instrumented-$version"

  if cache_entry_ok "$version"; then
    echo "prefetch-robolectric: $version already present"
    continue
  fi

  if ! fetch_retry "$base.jar.sha512" "$sha.tmp"; then
    rm -f "$sha.tmp"
    warn "cannot fetch the checksum for $version"
    continue
  fi
  mv "$sha.tmp" "$sha"

  if [ -f "$jar" ] && digest_ok "$jar" "$sha"; then
    echo "prefetch-robolectric: $version already present"
  else
    rm -f "$jar"
    ok=0
    for attempt in 1 2 3 4 5; do
      if fetch_retry "$base.jar" "$jar.tmp" && digest_ok "$jar.tmp" "$sha"; then
        mv "$jar.tmp" "$jar"
        ok=1
        break
      fi
      echo "prefetch-robolectric: checksum mismatch for $version (attempt $attempt)" >&2
      rm -f "$jar.tmp"
    done
    if [ "$ok" -ne 1 ]; then
      warn "giving up on $version after 5 attempts"
      rm -f "$jar"
      continue
    fi
    echo "prefetch-robolectric: fetched $version"
  fi

  # The pom (and its checksum) so the local repository is complete.
  if fetch_retry "$base.pom" "$dir/android-all-instrumented-$version.pom.tmp"; then
    mv "$dir/android-all-instrumented-$version.pom.tmp" "$dir/android-all-instrumented-$version.pom"
  else
    rm -f "$dir/android-all-instrumented-$version.pom.tmp"
    warn "cannot fetch the pom for $version"
  fi
  if fetch_retry "$base.pom.sha512" "$dir/android-all-instrumented-$version.pom.sha512.tmp"; then
    mv "$dir/android-all-instrumented-$version.pom.sha512.tmp" "$dir/android-all-instrumented-$version.pom.sha512"
  else
    rm -f "$dir/android-all-instrumented-$version.pom.sha512.tmp"
    warn "cannot fetch the pom checksum for $version"
  fi
done

if [ "$failed" -ne 0 ]; then
  echo "::warning::prefetch-robolectric: some jars were not prefetched; the tests will download them" >&2
fi
exit 0
