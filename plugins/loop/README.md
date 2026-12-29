# Loop

Install **Loop** from the Plugins page and choose a pane. The worker checks once a
minute. You set the prompt, the interval in minutes (at least five), and a round
limit or a stop phrase. With only a phrase, the loop ends after 50 rounds. Or
turn on **Resume board work** and the loop reads the server's board instead of a
fixed prompt.

## Resume board work

A loop can resume the work already on the server's board instead of repeating a
prompt you type. Turn on **Resume board work** in the app and start the loop as
you would any other. You may leave the card choice on **Oldest card** or pick one
doing card. The loop reads the board each round and types the next step of that
card.

The card must be doing, owned by the pane's label, and have a next step. A card
that is blocked, waiting, done or owned by another pane is left alone. A card
with no next step, or with a dependency that is not done, is left alone too. With
**Oldest card** the loop picks the one that has waited longest. The app sends the
label its card menu already filtered by, so the page and the worker match on the
same string. It types:

    Continue card <id> (<title>).
    Goal: <goal>
    Next step: <step>

The goal line appears only when the card has a goal. The prompt is read from the
board each round and is never stored in the loop file, a log or a reply. It goes
through the same text guards as a typed prompt: a control character or an oversize
card makes the round skip, never type. When no card qualifies, the round is
skipped and the last result says so. If the board cannot be read, the round is
skipped for the same reason. A selected card that stops qualifying is skipped too,
so a card that is done or blocked mid-loop is never typed again.

The same checks and stop rules apply. A draft, an open question or approval, a
private pane, a busy agent or a changed session skips the round. The round limit
and stop phrase still end the loop. The loop only reads the board when the pane
is ready to receive the step, and it reads the pane once more after the board, so
a draft or a question that appears during the board read is still not typed over.

## When a round runs

The pane must be idle or done. The worker checks its agent, terminal and session
against the ones recorded at Start. A missing terminal or session id prevents a
start. A closed pane ends the loop.

Loop recognizes Claude, Codex, Antigravity (agy), Pi, Oh My Pi (omp), OpenCode,
Muse, Copilot, Kiro and Vibe. It uses the agent name reported by herdr to choose
how to read the input box. It skips unknown agents, incomplete boxes, drafts
including continuation lines, blocked panes and visible question controls.
Pi needs a visible inverse cursor.

Loop treats a known placeholder as empty only for its own agent. It checks the
text style when available. On a plain screen, typed text identical to a known
placeholder can look empty too. Other hints and unfamiliar layouts can cause
Loop to skip a round.

The worker repeats the checks immediately before asking herdr to deliver the
prompt. Herdr reads and sends in separate calls, so a change after the last read
can still race delivery.

The worker reads the same private pane settings as Coordinator recommendations
from `~/.config/herdr/agent-startup.json`. A private pane cannot start a loop.
If the pane becomes private or the list becomes unreadable, the worker skips the
round.

Use ordinary text. You can include line breaks. No line may begin with `/`, `!`
or `#` after leading spaces. Other control characters are refused. The entire
JSON request must fit in 64,000 bytes.

A missed interval leads to at most one catch-up round. The worker records each
round before sending. If delivery is uncertain, that round still counts. The
worker never retries it. A clock change can bring the next scheduled round
forward or delay it.

## Stopping

Ask the agent to put the stop phrase on a line of its own in the newest reply.
When both rules are set, the first one reached ends the loop. Stop applies to
the loop id shown by the last list request. If the loop has changed, refresh
the list before stopping its replacement.

The app calls `shutdown` before updating, disabling or removing Loop. This clears
pending loops, waits for the worker lock and refuses starts until the next
worker starts. A prompt already delivered cannot be recalled.

## State and commands

State lives in `~/.local/state/herdr/plugins/herdrdroid.loop/`. Directories use
mode 0700 and new files use 0600. The phone keeps the random start token. The
server file `token` must contain only the lowercase SHA-256 hex digest of the
64 ASCII hex characters the phone sends on standard input. A copy of the
verifier cannot authorize a start. Programs with write access under that same
login can change state. The server stores the prompt in the loop file while the
loop exists. The plugin leaves it out of status, list and error replies.

Run `python3 -I -B loop.py info` in the plugin folder for the version, worker
status and loop count. Use `list` for pane ids, loop ids, stop rules, due times
and the last result. Herdr calls `ensure` at startup. It starts a detached worker only for the enabled installation. The worker checks that installation before each pass. While the app monitors a connection, it checks about once a minute and retries if the lock is free. The Loop page checks every 30 seconds and reads the lock again after a start. Worker status and active loops are separate. Offline servers have no confirmed status. An operator can use
`once` to check due loops when the worker is absent. Both use the same lock.

The app sends JSON on standard input. The list includes the supported public
panes and their agent, terminal and session identifiers. Start requires that
same three-part occupant, the token, pane id and stop rule, plus a prompt or a
goal. A goal loop sends `goal` instead of a prompt, either `"board"` for the
oldest actionable card or one card id, and an `owner`: the label the app's card
menu filtered by, which the worker matches on. A blank owner falls back to the
pane's own label. A replacement also requires the current loop id and explicit
replacement consent. Stop requires the pane and loop id. Stop all
checks the entire map of pane ids to loop ids for that server. If the list
changed, refresh and confirm again. A prompt beginning with a dash goes to Herdr
as literal text.

For maintenance, resolve conflicts first. Wait for shutdown to report success
and a stopped worker before changing files. If the installed script has changed,
the phone can send its bundled shutdown code over standard input. The edited
file stays on the server.
