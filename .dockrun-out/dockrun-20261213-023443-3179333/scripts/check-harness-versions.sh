#!/usr/bin/env bash
# Compare the installed agent CLI versions with the golden corpus manifest
# (app/src/test/resources/golden/harness-versions.json). Exit 1 and list every harness whose installed
# version differs (moved ahead) from the version its captures came from; exit 0 when all match.
# A harness that is not installed or prints no version is reported as SKIP and does not fail the check.
# Usage: bash scripts/check-harness-versions.sh [manifest.json]
set -u
HERE=$(cd -P "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
MANIFEST=${1:-$HERE/../app/src/test/resources/golden/harness-versions.json}
exec python3 -I - "$MANIFEST" <<'PY'
import json, re, subprocess, sys
m = json.load(open(sys.argv[1]))["harnesses"]
def key(v): return [int(x) for x in re.findall(r"\d+", v)]
ahead = []
for name, h in sorted(m.items()):
    try:
        out = subprocess.run(h["cmd"].split(), capture_output=True, text=True, timeout=30).stdout
    except (OSError, subprocess.TimeoutExpired) as e:
        print(f"SKIP  {name}: cannot run '{h['cmd']}' ({type(e).__name__})"); continue
    mm = re.search(h["re"], out, re.M)
    if not mm:
        print(f"SKIP  {name}: no version in output of '{h['cmd']}'"); continue
    have, want = mm.group(1), h["version"]
    if have == want: print(f"OK    {name} {have}")
    else:
        rel = "ahead" if key(have) > key(want) else "behind"
        print(f"MOVED {name}: installed {have} is {rel} of corpus {want}")
        ahead.append(name)
if ahead:
    print("harnesses to re-verify against the golden corpus before panes pick them up: " + ", ".join(ahead))
    sys.exit(1)
PY
