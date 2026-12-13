#!/bin/sh
# Install the repo-checks pre-commit hook in this clone (all of its worktrees share it).
# Usage: sh tools/repo-checks/install-hook.sh [--patterns FILE]
#   --patterns FILE  link your private patterns file (never committed) to
#                    <git common dir>/info/repo-checks-patterns.txt, where the checks look for it.
# An existing pre-commit hook is renamed to pre-commit.chained and run first; running this twice is a no-op.
set -eu
PATTERNS=""
while [ $# -gt 0 ]; do
  case "$1" in
    --patterns) [ $# -ge 2 ] || { echo "usage: $0 [--patterns FILE]" >&2; exit 64; }; PATTERNS=$2; shift 2 ;;
    *) echo "usage: $0 [--patterns FILE]" >&2; exit 64 ;;
  esac
done
COMMON=$(git rev-parse --git-common-dir)
case "$COMMON" in /*) ;; *) COMMON="$(pwd)/$COMMON" ;; esac
if [ -n "$PATTERNS" ]; then
  [ -f "$PATTERNS" ] || { echo "patterns file not found: $PATTERNS" >&2; exit 66; }
  case "$PATTERNS" in /*) ;; *) PATTERNS="$(pwd)/$PATTERNS" ;; esac
  mkdir -p "$COMMON/info"
  ln -sfn "$PATTERNS" "$COMMON/info/repo-checks-patterns.txt"
  echo "patterns linked: $COMMON/info/repo-checks-patterns.txt"
fi
HOOKS=$(git rev-parse --git-path hooks)
case "$HOOKS" in /*) ;; *) HOOKS="$(pwd)/$HOOKS" ;; esac
mkdir -p "$HOOKS"
HOOK="$HOOKS/pre-commit"
MARK="# repo-checks hook"
if [ -f "$HOOK" ] && grep -q "$MARK" "$HOOK"; then
  echo "already installed: $HOOK"; exit 0
fi
CHAIN=""
if [ -e "$HOOK" ]; then
  mv "$HOOK" "$HOOK.chained"
  CHAIN="$HOOK.chained"
  echo "existing hook kept and chained: $CHAIN"
fi
cat > "$HOOK" <<HOOKEOF
#!/bin/sh
$MARK
# Runs the previous hook (if any), then tools/repo-checks/repo_checks.py on the staged content.
CHAIN="$CHAIN"
if [ -n "\$CHAIN" ] && [ -x "\$CHAIN" ]; then "\$CHAIN" "\$@" || exit \$?; fi
TOP=\$(git rev-parse --show-toplevel)
KIT="\$TOP/tools/repo-checks/repo_checks.py"
if [ ! -f "\$KIT" ]; then
  echo "repo-checks: \$KIT not in this checkout, skipped" >&2
  exit 0
fi
exec python3 -I "\$KIT" --staged --repo "\$TOP"
HOOKEOF
chmod +x "$HOOK"
echo "installed: $HOOK"
