# Coordinator recommendations

Install **Coordinator recommendations** on the server from the Plugins page. Herdr starts
the worker when it loads the plugin. The coordinator can then suggest answers while your
phone is off. You decide whether to send an answer.

Update the plugin to 1.5.0 on the Plugins page for permission recommendations and the automatic-answer settings below.
With 1.3.0 the app can still show advice on ordinary questions. For a permission
dialog, keep the phone connected. The phone matches the command and choices to
the current agent, terminal or session, and the open request in the question list,
log or tool call. It skips permission advice if it cannot identify that occurrence,
if the command is incomplete or if it may contain a secret. The server worker
handles queue requests and ordinary questions while the phone is away.

The server worker saves delivery history before sending a notice. Phones keep
separate histories for notices they send themselves. Two phones, or a restart
before a phone saves its history, can send a duplicate request for advice.
Save the recommendation file before replying in chat. If the turn ends without
a file, the user can tap **Ask again**. A recommendation never submits an answer.
If no connected phone can parse a permission dialog, nobody asks about it automatically.

Without a dialog, a question ending in a question
mark above a bulleted list gets a typed reply. The notice includes the question
alone. A list under a heading alone creates no request.

For an Oh My Pi Ask box, the worker joins wrapped lines and ignores the scroll bar.
Moving the highlight or resizing the terminal keeps the same request ID when the
question and choices still read the same. If only part of the box fits, the notice
lists the visible choices and warns that part of the question is not on screen.

The server needs Python 3.8 or later and Herdr. If the server also has an approval queue,
the worker can ask for advice on open requests. It uses only the list operation. It never
answers a request, submits a choice, or runs a command from a request.

## What the coordinator sees

With **Always**, the worker checks every four seconds. It asks about blocking dialogs first, then requests, then prose questions. If the coordinator cannot take a message, the worker tries another eligible adviser right away. After a minute without advice, it asks again and prefers someone who has yet to see the question. It then retries every five minutes while the item stays open. It groups new items in one notice and asks the coordinator right away. A working coordinator can receive a new question every ten seconds. A reminder can join a new notice. On its own, it waits at least a minute after the last notice to that pane. It skips private, held and public-only advisers. The first valid suggestion shown stays on the card. The app reports the times in Diagnostics.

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

The prefix `[FROM:herdrdroid]` identifies messages the plugin sends to a pane.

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

`"private": true` in the server's own pane setup file keeps the whole server private: the plugin
reads no screen there and sends nothing.

The private-pane list is one setting, per server, and it lives in the server's own pane
setup file `~/.config/herdr/agent-startup.json`: the optional `never_open` list names
agents this server keeps private, and the optional `private_panes` list names individual
tabs by their pane id, for a tab whose name does not say which one it is.

That file is read on every pass, so a change takes effect without a restart and the app
and this plugin always agree. With no file, or with neither list, every pane is public:
Hermes CLI and Copilot follow these settings. Hermes Telegram tabs always stay out. A private mark matches the agent, the pane label or the tab, ignoring
case, and a mark on a name covers its whole family (`hermes` covers `hermes-telegram`),
every session of it, a new session after `/new`, and a resume. A mark on a pane id covers
that tab only, and still holds when the tab is renamed, because the id stays the same.

A file that cannot be read is not "not set". Nothing is sent while it is unreadable: the
worker waits. Repair the file on the server, then tap **Try again**. The other keys of the file are never printed anywhere.

The worker reads the current coordinator and order from `~/.herdrdroid/coordinator.json`.
It skips public-only recipients and checks for holds, drafts and dialogs. A coordinator
can suggest an answer to its own request or prose question. If a dialog blocks it,
the worker tries the next eligible advisor. After a handoff, it skips the previous coordinator on new requests and retries. Without a safe destination it waits.

## Commands

Version 1.2.3 adds `private-get` to read both lists and `private-set` to change one
entry. The plugin locks the file, reads it again, keeps the other keys in order
and saves a backup with the suffix `.bak`. It renames a temporary file into place
and reads the result back.

```sh
python3 -I -B advice.py private-get < /dev/null
echo '{"name": "hermes"}' | python3 -I -B advice.py private-set
```

Run `python3 -I -B advice.py info` in the plugin folder for the process ID, last round
in Unix seconds, error and counts. The `status` command reports the same information. In Always mode,
`waiting` counts the items the coordinator can review and `oldest` gives the longest
wait in seconds. Both are zero when the list is empty or unavailable.
Check `waiting_error` for the reason if the list is unavailable. An empty string
means the list is current.

Run `python3 -I -B advice.py waiting` to see the oldest items first, including the
coordinator’s own questions. Each row gives the wait in seconds as `waited`. The
notice holds up to 8192 characters. Pull again after recommending answers to see
the next items. Masked requests omit the command text, folder, summary and reason. The command reads the worker’s saved
list without opening a pane or sending a message. It returns `{"ok": true, "waiting": 0}`
when the list is empty. If no complete item fits, the command returns the count
and IDs so you can open the pane. For example, one oversized request returns
`{"ok": true, "waiting": 1, "ids": ["R-1"],
"items": [{"id": "R-1", "pane": "writer", "tab": "writer"}],
"message": "too long for a notice, open the pane"}`. `items` names each item and the pane to open it
in, with no question or command text, and leaves out a pane the setup file marks private.

In Idle or Never mode, a running worker reports that the list
requires Always mode. In Always mode, a list older than 30 seconds is stale.
A stopped worker reports that it is not running.

When you open a card in Always mode, the phone can send its ID to `now` on standard
input, for example `{"id":"R-1"}`. The worker checks the item again on its next round.
It can ask again once a minute has passed since the last ask. If the coordinator
cannot take a reminder yet, the worker keeps the request until it can send one
or the item leaves the list. An unknown ID returns
`ok: false`. Only the worker supplies the text of the question.

The remaining commands take one JSON object on standard input. Use `{}` for `start`, `stop`, or `config` to read the settings. Use `run` for
a foreground worker. A lock limits the server to one worker.

For example, this setting allows advice while the coordinator is idle.

```json
{"mode":"idle","agents":["lead","writer"]}
```

The other modes are `always` and `never`. Only a coordinator that accepts messages
during a turn can receive them while working.

Version 1.5.0 adds two per-server settings, both off unless `true`:

```json
{"mode":"always","auto_answer_questions":true,"auto_answer_approvals":true}
```

With `auto_answer_questions`, the worker may answer an ordinary question with
the coordinator's recommended option. With `auto_answer_approvals`, it may
approve a command the coordinator recommends. The app asks for confirmation
before turning either on, with a separate warning for command approvals.
Neither answers the coordinator's own request, a request that needs your code,
a masked or cut command, a queue-tool request, or a question without exact
options. The worker records the choice; automatic sending lands in a later
slice, so these settings change nothing by themselves yet.

## Removal

Use **On** on the plugin page to turn recommendations off for one server.
Herdr remembers the choice across restarts. Updating the plugin keeps it.
If you run `stop` while the plugin is enabled, the next app check or Herdr
startup starts the worker again. The existing stop record identifies a command,
the switch or removal. The `stopped_by` field in `info` describes the last
worker and is empty while it runs. Only the server's enabled flag controls startup.

Stop the worker before unlinking the plugin. Its settings, lock, process identity,
status and retry hashes are in `~/.local/state/herdr-advice`. In Always mode the
`waiting` file also holds the current questions and request details. Only the account
running the worker can read it (mode 0600). Removing the folder clears the list
and retry history. The phone command and the worker briefly lock the state
directory to update `views`. Each entry pairs an item hash with the time of its last
ask. Only the worker writes delivery records. Once that time changes, the worker
ignores the earlier view.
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
