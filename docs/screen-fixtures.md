# Screen fixtures

`app/src/test/resources/screens/<agent>/<name>.ansi` holds the screen fixture corpus: real
agent pane screens, saved as ANSI so the parsers see the same styles the app sees. Each
screen has a sibling `<name>.expect.json` saying what the app must make of it.
`ScreenCorpusTest` walks `app/src/test/resources/screens/`, runs the app's own parsers
(`detectPrompt(forPhone(screen), blocked, agent)` and `paneDraftOf(screen, agent)`) over
every corpus fixture, and compares the result with its expect file. Claude, Codex,
OpenCode, Grok, Agy and Vibe are covered now, two or more screens each; other agents
join the same way.

Older captures live deeper, under `screens/<agent>/<version>/`, and stay covered by
`ScreenLibraryTest`. The corpus here is the flat, scrubbed set a new capture joins.

## The simulation matrix

`SimMatrixTest` replays the `actions` rows of every `screens/<agent>/sim/*.expect.json`. Two guards
keep that corpus honest: every such file needs a non-empty `actions` array (a typo such as `action`
or `Actions` fails instead of being skipped) and a folder named for an agent the app knows. Agents
whose rows have not merged yet are listed in `SimMatrixTest.PENDING_SLICES`. When you add an agent's
rows, delete that agent's names from `PENDING_SLICES` in the same commit; leave names whose rows are
not on your branch.

## Naming

One screen per file, named for its state: `idle.ansi`, `working.ansi`, `approval.ansi`,
`question.ansi`, `menu.ansi`. Add a suffix when an agent needs a second screen of the same
kind (`approval-edit.ansi`).

## The expect file

```json
{
  "agent": "claude",
  "kind": "approval",
  "blocked": true,
  "card": "card",
  "options": ["Yes", "No"],
  "question_contains": "allow editing",
  "draft_null": true
}
```

Fields:

- `agent`: herdr agent name. Must match the folder.
- `kind`: `idle`, `working`, `approval`, `question` or `menu`. Recorded for humans; the test
  does not branch on it.
- `blocked`: herdr status when the screen was captured. Defaults to false. The test passes it
  to `detectPrompt` the way the app passes the pane status.
- `card`: `none` (no prompt), `card` (a prompt with choices), `fallback` (a prompt with no
  choices) or `terminal-review` (a prompt the app will not answer from its buttons).
- `options`: choice labels in order. Required when `card` is `card`.
- `question_contains`: optional substring the parsed question must contain.
- `draft_null` / `draft`: optional expectation for `paneDraftOf`: true means no draft,
  a string means the draft text.

## Adding a screen

1. Capture from a pane you own, or any claude, codex or opencode pane, with nothing secret
   on screen:

   ```sh
   herdr pane read <pane> --format ansi > /tmp/capture.ansi
   ```

   Read-only. If the screen shows anything private, drop it and capture another screen.
2. Scrub it before it touches the tree. The scrubber replaces emails, user@host strings,
   home paths, IPv4 addresses, local hostnames, tokens and key-like strings, and your user
   name. It prints replacement counts by category, never the values:

   ```sh
   python3 scripts/scrub-screen.py /tmp/capture.ansi \
       app/src/test/resources/screens/<agent>/<name>.ansi
   python3 scripts/scrub-screen.py --check \
       app/src/test/resources/screens/<agent>/<name>.ansi
   ```

   `--check` exits 1 if anything scrub-worthy remains. A name the defaults miss can be
   scrubbed too: `python3 scripts/scrub-screen.py --name <name> ...`.
   Never commit an unscrubbed capture.
3. Write `<name>.expect.json` from the fields above. Run the corpus test once: a mismatch
   prints the options or question the parser actually found, which is the point of the
   corpus. If that output is wrong, the parser has a bug to fix, not an expect file to bend.
4. Run the corpus test through your build host's container runner, then check the scrub:

   ```sh
   grep -rIE '[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+|/home/|10\.0\.' \
       app/src/test/resources/screens/<agent>/<name>.ansi
   ```

   The grep must print nothing. Run the unit tests through your build host's container
   runner; never run Gradle directly on the agent host.
