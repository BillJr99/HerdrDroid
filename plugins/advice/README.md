# Coordinator recommendations

Install **Coordinator recommendations** on the server from the Plugins page. Herdr starts
the worker when it loads the plugin. The coordinator can then suggest answers while your
phone is off. You decide whether to send an answer.

The server needs Python 3.8 or later and Herdr. If the server also has an approval queue,
the worker can ask for advice on open requests. It uses only the list operation. It never
answers a request, submits a choice, or runs a command from a request.

## What the coordinator sees

With **Always**, the worker checks every four seconds. It asks about blocking dialogs first, then requests, then prose questions. It asks a second eligible adviser after a minute without an answer, or immediately when the coordinator cannot take a message. It prefers an idle adviser and leaves out private, held and public-only advisers. The first valid suggestion shown stays on the card. The app reports the times in Diagnostics.

For an unmasked, complete request, the worker can include the text of a short Python, shell or JavaScript file invoked directly under a worktree, repository or active work folder. It skips links, sensitive text and scripts that would not fit. It never runs them.

With **Only when idle**, the following timing applies.

The worker lists open requests every ten seconds while a pane works or requests
are open, and every thirty seconds otherwise. If the list fails, it keeps the last
result and still checks panes. It reads a pane when a turn ends or a dialog opens.
A dialog that is still drawing gets another look after one, three and ten seconds.
Quiet panes get another look every thirty seconds. The worker checks a visible
question every four seconds in Always mode or fifteen seconds in Only when idle mode.
It checks the question again before sending it for advice.

The worker reads the open menu and its choices together. For a permission request
it includes the command across all visible rows, masks sensitive commands and flags
missing or cut commands. A different command or list of choices needs new advice.
The worker ignores notes above the menu, quoted dialogs and tool output. A finished
message can still end in a question when no dialog is open. A blocked status alone
never creates a card.

Every message this plugin sends to a pane starts with `[FROM:herdrdroid] `, so a relay is never read as the user himself; the line after it still says the user switched this on in the app.

The worker collects items for three seconds and sends up to 8192 characters at once.
It sends the question, choices and command when shown, or the request
details the queue supplies. It skips questions and choices that look sensitive and
omits sensitive context. The coordinator writes suggestions in
`~/.local/share/user-suggestions/coordinator/`. The worker checks for a matching
ID and digest before asking again. After five minutes without an answer it can ask
once more. A delivery whose outcome is uncertain counts as an attempt. A sender
that refuses before delivery gets another try after thirty seconds. The plugin leaves
a sender running if it takes longer than two minutes.

## Privacy and availability

The private-pane list is one setting, per server, and it lives in the server's own pane
setup file `~/.config/herdr/agent-startup.json`: the optional `never_open` list names
agents this server keeps private, and the optional `private_panes` list names individual
tabs by their pane id, for a tab whose name does not say which one it is.

That file is read on every pass, so a change takes effect without a restart and the app
and this plugin always agree. With no file, or with neither list, every pane is public:
no server, agent, pane or app is private by itself, and Hermes and Copilot are ordinary
names here too. A private mark matches the agent, the pane label or the tab, ignoring
case, and a mark on a name covers its whole family (`hermes` covers `hermes-telegram`),
every session of it, a new session after `/new`, and a resume. A mark on a pane id covers
that tab only, and still holds when the tab is renamed, because the id stays the same.

A file that cannot be read is not "not set". Nothing is sent while it is unreadable: the
worker waits and says it is checking which panes are private. A broken list is reported
with a button to fix it. The other keys of the file are never printed anywhere.

The worker reads the current coordinator and order from `~/.herdrdroid/coordinator.json`.
It skips public-only recipients and checks for holds, drafts and dialogs. A coordinator
can suggest an answer to its own request or prose question. If a dialog blocks it,
the worker tries the next eligible advisor. Without a safe destination it waits.

## Commands and removal

`private-get` reports the two lists and their state; `private-set` changes one of them
and writes the file (a fresh read inside the lock, every other key kept in order, a
backup copy, a temp file and rename, then a read back):

```sh
python3 -I -B advice.py private-get < /dev/null
echo '{"name": "hermes"}' | python3 -I -B advice.py private-set
```

Run `python3 -I -B advice.py info` in the plugin folder for the process ID, last round
in Unix seconds, error and counts. The other commands take one JSON object on standard
input. Use `{}` for `start`, `stop`, or `config` to read the settings. Use `run` for
a foreground worker. A lock limits the server to one worker.

For example, this setting allows advice while the coordinator is idle.

```json
{"mode":"idle","agents":["lead","writer"],"private":["writer-private"]}
```

The other modes are `always` and `never`. Only a coordinator that accepts messages
during a turn can receive them while working. The limit then is one notice every ten seconds
for questions and one for requests.

Stop the worker before unlinking the plugin. Its settings, lock, process identity,
status and retry hashes are in `~/.local/state/herdr-advice`. The worker keeps question
and command text out of these files. Removing that folder clears the retry history.
The worker discards entries for closed items after seven days. A damaged history
starts over with a warning in the status. Starting an updated version asks the old
worker to stop first.

If you edit `advice.py`, the app cannot run it to stop the service. Removal
leaves the plugin installed and keeps your edits. Save a copy of your changes,
restore the app's version on the Plugins screen, then choose Remove again.

## Tests

Run `python3 -B -m unittest discover -s tests` from this folder. The simulator test
reads each agent’s sample screens and expected choices from the app test resources.
It excludes Hermes and checks that a new input prompt retires the previous menu. On Linux,
`python3 -I -B tests/measure.py` samples idle CPU use and peak resident memory.
Both use a temporary home and fake programs.
