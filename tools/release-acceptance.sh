#!/usr/bin/env bash
# Both inputs are already signed. Test the supplied app bytes, never a rebuild.
set -euo pipefail

apk=${1:?Pass the exact release APK}
test_apk=${2:?Pass its signed instrumentation APK}
app=com.billmongan.herdrdroid
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
suite="$app.ui.ReleaseAcceptanceTest"
receipt=out/release-acceptance

mkdir -p "$receipt"
test ! -e "$receipt/accepted.sha256"
sha256sum "$apk" | tee "$receipt/apk.sha256"
adb install "$apk"
adb install "$test_apk"

assert_exact_install() {
    local target
    target=$(adb shell pm path "$app" | tr -d '\r')
    [[ "$target" == package:*/base.apk && "$target" != *$'\n'* ]]
    if ! adb pull "${target#package:}" "$receipt/device.apk" >/dev/null 2>&1; then
        adb exec-out cat "${target#package:}" > "$receipt/device.apk"
    fi
    cmp "$apk" "$receipt/device.apk"
    rm "$receipt/device.apk"
}
assert_exact_install
adb shell am instrument -w -r -e releaseAcceptance true -e class "$suite" "$runner" | tee "$receipt/instrumentation.log"
assert_exact_install
grep -Eq '^OK \([1-9][0-9]* tests?\)[[:space:]]*$' "$receipt/instrumentation.log"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=' "$receipt/instrumentation.log"; then
    exit 1
fi

# A partial suite must never produce an acceptance receipt.
test -s release-acceptance-cases.txt
if grep -qvE '^(COVERED|REPLAY) [^[:space:]]' release-acceptance-cases.txt; then
    cat release-acceptance-cases.txt | tee "$receipt/cases.txt"
    exit 1
fi

# A replay counts as covered only in the report generated after instrumentation passes.
sed 's/^REPLAY /COVERED /' release-acceptance-cases.txt | tee "$receipt/cases.txt"
cut -d' ' -f1 "$receipt/apk.sha256" > "$receipt/accepted.sha256"
