#!/usr/bin/env bash
# Regression check for the Robolectric prefetch wiring (card hd2218-ci-robolectric).
#
# Fails (exit 1, one line per problem) when a workflow:
#   - does not call scripts/prefetch-robolectric.sh before the step that runs testDebugUnitTest
#   - keys the Robolectric cache without the Robolectric version
#   - saves the Robolectric cache without if: always()
#   - has two cache steps for the same Robolectric path
#
# Run from the repo-checks job in build.yml and lane-gate.yml, before any Gradle work.
set -uo pipefail

problems=0

check_workflow() {
  local wf=$1
  if [ ! -f "$wf" ]; then
    echo "$wf: missing"
    problems=$((problems + 1))
    return
  fi

  # The prefetch script must be called before the Tests step. Comments are cut first: build.yml and
  # lane-gate.yml both document "Every testDebugUnitTest call must pass ..." above the Tests step, and
  # reading that comment as a call reports a correctly ordered workflow as late.
  local prefetch_line test_line
  prefetch_line=$(grep -n 'prefetch-robolectric\.sh' <(sed 's/#.*$//' "$wf") | head -1 | cut -d: -f1)
  test_line=$(grep -n 'testDebugUnitTest' <(sed 's/#.*$//' "$wf") | head -1 | cut -d: -f1)
  if [ -z "$prefetch_line" ]; then
    echo "$wf: scripts/prefetch-robolectric.sh is not called before testDebugUnitTest"
    problems=$((problems + 1))
  elif [ -n "$test_line" ] && [ "$prefetch_line" -gt "$test_line" ]; then
    echo "$wf: scripts/prefetch-robolectric.sh (line $prefetch_line) is called after testDebugUnitTest (line $test_line)"
    problems=$((problems + 1))
  fi

  # The cache key must carry the Robolectric version, so a version change refills the cache.
  local keys
  keys=$(grep -nE '^[[:space:]]*key:.*robolectric' "$wf")
  if [ -z "$keys" ]; then
    echo "$wf: no Robolectric cache key found"
    problems=$((problems + 1))
  else
    while IFS= read -r line; do
      if ! printf '%s\n' "$line" | grep -qE 'steps\.robolectric\.outputs\.version'; then
        echo "$wf: Robolectric cache key does not contain the version: $line"
        problems=$((problems + 1))
      fi
    done <<< "$keys"
  fi

  # The save step must run even when the prefetch or tests failed, so a partial download is kept.
  local save_line
  save_line=$(grep -n 'uses: actions/cache/save@' "$wf" | head -1 | cut -d: -f1)
  if [ -z "$save_line" ]; then
    echo "$wf: no actions/cache/save step found"
    problems=$((problems + 1))
  else
    start=$((save_line > 4 ? save_line - 4 : 1))
    if ! sed -n "${start},$((save_line + 8))p" "$wf" | grep -q 'if: always()'; then
      echo "$wf: the Robolectric cache save step lacks if: always()"
      problems=$((problems + 1))
    fi
  fi

  # One restore and at most one combined cache step for the Robolectric path.
  local restores caches
  restores=$(grep -c 'uses: actions/cache/restore@' "$wf")
  caches=$(grep -c 'uses: actions/cache@' "$wf")
  if [ "$restores" -gt 1 ]; then
    echo "$wf: $restores actions/cache/restore steps for the same Robolectric path"
    problems=$((problems + 1))
  fi
  if [ "$caches" -gt 1 ]; then
    echo "$wf: $caches actions/cache steps for the same Robolectric path"
    problems=$((problems + 1))
  fi
}

check_workflow .github/workflows/build.yml
check_workflow .github/workflows/lane-gate.yml

if [ "$problems" -gt 0 ]; then
  exit 1
fi
echo "robolectric-prefetch: workflows OK"
