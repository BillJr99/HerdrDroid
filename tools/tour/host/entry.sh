#!/usr/bin/env bash
# Starts sshd and each made-up user's stand-in herdr socket.
set -e
for user in harbor meadow; do
  su - "$user" -c 'mkdir -p ~/.tour && (setsid herdr serve >/dev/null 2>&1 </dev/null &)'
done
echo ready
exec /usr/sbin/sshd -D -e
