# repo-checks

Leak and house-style checks for this repository, run before each commit (pre-commit hook) and in CI
(the `repo-checks` job in `.github/workflows/build.yml`). Python 3.10 or later, standard library only,
safe under `python3 -I`.

## Files

- `repo_checks.py`: the checker.
- `install-hook.sh [--patterns FILE]`: installs the pre-commit hook in this clone.
- `test_repo_checks.py`: unit tests (`python3 -I tools/repo-checks/test_repo_checks.py`).

## Modes

    python3 -I tools/repo-checks/repo_checks.py --staged           # staged (index) content: the hook
    python3 -I tools/repo-checks/repo_checks.py --all              # every tracked file in the working tree
    python3 -I tools/repo-checks/repo_checks.py --all --rev main   # a revision's tree, read-only
    python3 -I tools/repo-checks/repo_checks.py --range A..B       # files changed between A and B

Options: `--repo PATH` (another checkout), `--brief` (file:line and rule only), `--generic-only` (skip
the private patterns), `--patterns-file FILE`, `--suggest` (print draft allowlist entries as JSON instead
of the report). Exit 0 clean, 1 findings, 2 usage or config error.

## Rules

| Rule | What it flags |
|---|---|
| `private-pattern` | Lines matching a regex in the private patterns file. |
| `ip` | Private addresses (10.x, 172.16-31.x, 192.168.x), except those in `ip_allow`. |
| `email` | Email addresses, except noreply addresses, the reserved `example`, `test`, `invalid` and `localhost` names, `name@2x.png` style file names, Kotlin labels such as `this@Outer.member`, and `email_allow` globs. |
| `home-path` | `/home/<user>` and `/Users/<user>`, except placeholder users and `home_users_allow`. |
| `private-key` | Private key headers. |
| `token` | `ghp_`/`gho_`/`github_pat_`, `sk-` and `AKIA` shapes. |
| `em-dash` | The U+2014 character. |
| `readme-path` | Relative links and backticked paths in `README*.md` and `docs/*.md` that are not in the tree (fenced code is skipped). |
| `size-budget` | Files over their budget: `size_budget_kb` (default 500), or the first matching `size_budgets` entry (0 means no budget). |
| `test-idle-rule` | Like `ComposeRuleGuardTest`, this check scans Kotlin files under `app/src/test/java` and `app/src/sharedTest/java`. Robolectric tests need `IdleMainLooperRule()` or `idleMainLooperRule()` with no arguments. Compose tests must put `@get:Rule(order = OUTERMOST_RULE)` on the idle rule. Full scans require at least 40 Robolectric and 15 Compose test classes. Staged and range scans check individual files only. |
| `loop-key` | Compose loops under `app/src/main/java` (`forEach`, `for`, `items`) whose body can be tapped (a click modifier, an `on...` callback or one of the app's own buttons named in `LOOP_TAP`) and that give their rows no `key`. Without one, a press held while a row goes acts on the row that takes its place. A loop that cannot change while it is shown goes under `loop_key_exceptions`, by name and with its reason. Full scans also report an exception that matches no loop any more, and one whose reason says `TODO` and the version in `app/build.gradle.kts`: that version can't go out with it. |

Matched values print masked (two characters, stars, length). Env-style files (a dot, then `env`, except
the `.example` one) are never read. Binary files and files over 2 MB are not text-scanned; the size budget
still applies.

## Private patterns

One regex per line, `#` comments, optional `NAME :: regex`; `(?i)` at the start for case-insensitive. The
file is looked up in this order: `--patterns-file`, `REPO_CHECKS_PATTERNS`, then
`<git common dir>/info/repo-checks-patterns.txt` (`install-hook.sh --patterns FILE` links it there).
Never commit it. Without one, only the generic rules run and a note goes to stderr.

## Configuration: `.repo-checks.json`

    {
      "checks": {"em-dash": true},
      "home_users_allow": ["lab"],
      "ip_allow": ["10.0.2.2"],
      "email_allow": ["*@mydomain.example"],
      "exempt_spans": [{"regex": "com[./][a-z]+[./]app\\b", "reason": "..."}],
      "size_budget_kb": 500,
      "size_budgets": [{"paths": ["release/*.apk"], "kb": 65536, "reason": "..."}],
      "loop_key_exceptions": [{"file": "Keys.kt", "loop": "arrows.forEach", "reason": "a fixed list"}],
      "allowlist": [
        {"paths": ["app/src/test/resources/screens/"], "rules": ["em-dash"], "reason": "..."},
        {"paths": ["app/src/test/X.kt"], "rules": ["token"], "lines": ["0123456789abcdef"], "reason": "..."}
      ]
    }

- `checks` turns rules off (`generic` switches off ip, email, home-path, private-key and token together).
- `exempt_spans` blanks text matching a regex before the private patterns run, so only that span is
  exempt and the rest of the line is still checked.
- An `allowlist` entry needs `paths` (globs, or a folder ending in `/`), named `rules` (rule names or a
  private pattern's NAME; `*` is refused) and a `reason`. With `lines`, it covers only the occurrences
  with those fingerprints (16 hex characters of a SHA-256 of the file path, rule and trimmed line text),
  so a line can move but a new one is still caught. `token` and `private-key` need `lines`.
- A `loop_key_exceptions` entry needs the `file` name, a piece of the `loop`'s own line and a `reason`.
- `--suggest` prints entries with fingerprints for the current findings; fill in each `reason`.
  `--all` with the private patterns notes fingerprints that matched nothing (stale entries to remove).

## Limits

Regex checks only: a leak that matches no pattern passes. `git commit --no-verify` skips the hook, which
is why CI runs the generic rules too. History is not scanned, only the chosen files.
