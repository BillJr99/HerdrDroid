# Loop

Install **Loop** on the server from the Plugins page. It types one prompt into one idle
pane every few minutes, and stops on a rule you set. It never answers a question or an
approval, and it never types over a draft.

A loop is one file in the plugin's state folder. The program holds one lock, so two
copies cannot run at once. The app starts a loop with a start token it makes at install;
a `start` without the token is refused. The token is never written to a loop file or a
log. The token lives in the state folder, so any program running as the same login can
read it.

The input box is the line that starts with `❯`, `›` or `>`. From the screen captures
this repository ships, the program reads that box on Claude, Antigravity, Copilot, Muse,
Vibe, pi, Kiro and Hermes Telegram. Codex, Grok, Oh My Pi, OpenCode and Junie draw their
box differently, so a loop there skips every round and the list says why.

## When a round types

A round types only when all of these hold:

- the pane is in the pane list, and its agent is the one the loop started for;
- the pane is not private (see below);
- the pane is idle or done, not working;
- no question or approval is open (herdr does not call the pane blocked);
- the input box on the screen is empty.

Otherwise the round is skipped and the loop waits for its next tick. The program looks at
the pane again right before it types, so an agent that changes between the check and the
prompt is not typed to. A pane that disappears stops its loop. A prompt that begins with a
slash is refused at start, because it is a command and not a message.

## Stopping

Set at least one stop rule: `rounds` (a positive whole number) or `phrase` (text that ends
the loop when the agent's newest reply has it on a line of its own, so ask for it that way). Both may be set. A loop
with only a phrase stops after 50 rounds, so it can never run forever. The interval between
rounds is at least five minutes.

## State and privacy

State lives in `~/.local/state/herdr/plugins/herdrdroid.loop/`, folder mode 0700 and files
mode 0600, with one lock file. The prompt text is never printed by a command or written to
a log. The folder is a leaf, so **Remove** finds it.

The private pane list is the same one the Coordinator recommendations plugin reads, in
`~/.config/herdr/agent-startup.json`: `never_open` names agents and `private_panes` names
tabs by pane id. A private pane is refused at start and skipped at every round. A setup
file that cannot be read is not "not set": nothing is typed while it is unreadable.

## Commands

Run `python3 -I -B loop.py info` in the plugin folder for the version, whether the runner
is up, the number of loops and whether a start token is present. `list` names each loop's
pane, agent, interval, stop rule, next round and its last round's reason (`last`), without
the prompt. `once` runs at most one due round per loop and exits. `run` is the runner,
started by herdr at install, and ticks once a minute. `start` and `stop` take one JSON
object on standard input. Starting a loop on a pane that already has one is refused unless
the request says `"replace": true`.

```sh
python3 -I -B loop.py info < /dev/null
echo '{"token": "T", "pane": "w1:p1", "prompt": "Status?", "rounds": 3}' | python3 -I -B loop.py start
echo '{"pane": "w1:p1"}' | python3 -I -B loop.py stop
```
