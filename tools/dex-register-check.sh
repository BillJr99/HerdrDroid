#!/usr/bin/env bash
# Fails when a method in the app's own code needs more than MAX dex registers (default 255).
#
# Why (2.2.12): the phone's ART verifier rejected AgentScreenKt.AgentScreen ("register v257 has type
# Reference ... but expected Boolean") and the app crashed when a pane opened. The method had grown past
# 256 registers. Robolectric runs on the JVM and never runs the ART verifier, so the unit tests stayed
# green. This check reads the built APK itself, so it catches the same growth before a release.
#
# Usage: bash tools/dex-register-check.sh APK [MAX] [CLASS_PREFIX]
#   APK           the built APK (debug or release)
#   MAX           the largest register count allowed (default 255)
#   CLASS_PREFIX  the classes checked, as a dex descriptor prefix (default Lcom/billmongan/herdrdroid/)
# Needs dexdump from the Android build-tools: $DEXDUMP, else the newest under $ANDROID_HOME or
# $ANDROID_SDK_ROOT. Needs unzip or the JDK's jar to unpack the APK.
# DEXCHECK_TOP=N also lists the N methods with the most registers (to see the margin).
# Exit: 0 every method is within MAX; 1 some method is over MAX (each is listed); 2 usage or tool error.
set -euo pipefail
APK=${1:-}; MAX=${2:-255}; PREFIX=${3:-Lcom/billmongan/herdrdroid/}
[ -n "$APK" ] && [ -f "$APK" ] || { echo "usage: $0 APK [MAX] [CLASS_PREFIX]" >&2; exit 2; }
case "$MAX" in ''|*[!0-9]*) echo "MAX must be a number: $MAX" >&2; exit 2 ;; esac
DEX=${DEXDUMP:-}
if [ -z "$DEX" ]; then
  for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}"; do
    [ -n "$sdk" ] && [ -d "$sdk/build-tools" ] || continue
    DEX=$(ls -d "$sdk"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1 || true)
    [ -n "$DEX" ] && break
  done
fi
[ -n "$DEX" ] && [ -x "$DEX" ] || { echo "dexdump not found: set DEXDUMP or ANDROID_HOME" >&2; exit 2; }
WORK=$(mktemp -d "${TMPDIR:-/tmp}/dexcheck.XXXXXX")
trap 'mv "$WORK" "$WORK.done" 2>/dev/null || true' EXIT
APK_ABS=$(cd "$(dirname "$APK")" && pwd)/$(basename "$APK")
if command -v unzip >/dev/null; then unzip -q -o "$APK_ABS" 'classes*.dex' -d "$WORK"
else (cd "$WORK" && jar xf "$APK_ABS" $(jar tf "$APK_ABS" | grep -E '^classes[0-9]*\.dex$')); fi
ls "$WORK"/classes*.dex >/dev/null 2>&1 || { echo "no classes*.dex in $APK" >&2; exit 2; }
OUT="$WORK/over.txt"; : > "$OUT"; : > "$OUT.all"
checked=0
for d in "$WORK"/classes*.dex; do
  # dexdump's method headers: "(in Lpkg/Class;)", then "name : 'm'", "type : '(...)V'", "registers : N".
  "$DEX" "$d" 2>/dev/null | awk -v max="$MAX" -v prefix="$PREFIX" -v out="$OUT" '
    /^ *#[0-9]+ *: \(in L/ { cls = $0; sub(/.*\(in /, "", cls); sub(/\).*/, "", cls); name = ""; type = ""; next }
    /^ *name *: / { name = $0; sub(/^ *name *: /, "", name); gsub(/'\''/, "", name); next }
    /^ *type *: / { type = $0; sub(/^ *type *: /, "", type); gsub(/'\''/, "", type); next }
    /^ *registers *: / {
      if (index(cls, prefix) != 1) next
      n = $3 + 0; checked++
      printf "%d %s.%s\n", n, cls, name >> (out ".all")
      if (n > max) printf "%d %s.%s%s\n", n, cls, name, type >> out
    }
    END { print checked }' >> "$WORK/counts.txt"
done
checked=$(awk '{ s += $1 } END { print s + 0 }' "$WORK/counts.txt")
if [ "${DEXCHECK_TOP:-0}" -gt 0 ] 2>/dev/null; then
  echo "largest methods under $PREFIX (registers):"
  # Sorted to a file first: under pipefail, head closing the pipe early would end the script.
  sort -rn "$OUT.all" > "$OUT.sorted"
  head -n "$DEXCHECK_TOP" "$OUT.sorted" | sed 's/^/  /'
fi
[ "$checked" -gt 0 ] || { echo "no methods under $PREFIX were found in $APK" >&2; exit 2; }
if [ -s "$OUT" ]; then
  echo "dex register check FAILED: $(wc -l < "$OUT") method(s) need more than $MAX registers ($checked checked):"
  sort -rn "$OUT" | sed 's/^/  /'
  echo "Split the method (extract smaller functions or @Composable blocks) until each is at or under $MAX."
  exit 1
fi
echo "dex register check passed: $checked methods under $PREFIX, none over $MAX registers"
