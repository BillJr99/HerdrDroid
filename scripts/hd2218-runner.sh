#!/bin/bash
set -e
cd /work
git init -q /work 2>/dev/null || true
git -C /work add -A
git -C /work -c user.email=t@t -c user.name=t commit -q -m t
MODE=tests timeout 2400 bash tools/docker-test/docker-test.sh tests '*SimMatrixTest*' 2>&1 | tail -10
