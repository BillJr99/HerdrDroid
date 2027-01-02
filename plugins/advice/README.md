# Coordinator recommendations

Install **Coordinator recommendations** on the server from the Plugins page. Herdr starts
the worker when it loads the plugin. The coordinator can then suggest answers while your
phone is off. By default you decide what to send.

Update the plugin to 1.7.7 on the Plugins page so the coordinator's own approval request goes to the stand-in adviser at once, and a question that already carries the asker's own recommendation asks for no advice.
Update the plugin to 1.7.6 on the Plugins page so the previous coordinator can advise on the coordinator's own question. A question quoted in a progress update no longer opens a card or requests advice. A closing question can still include a quotation.
Update the plugin to 1.7.4 on the Plugins page so an ordinary word no longer hides a command and only a real secret value in a command is masked.
Update the plugin to 1.7.3 on the Plugins page so a question mark inside a web address is not read as a question.
Update the plugin to 1.7.2 on the Plugins page for the retry-after-two fix, the spacing-stable question identity and the outcome record.
Update the plugin to 1.6.0 on the Plugins page for the event-driven notice, the busy card and the permission recommendations and automatic-answer settings below.
Use HerdrDroid 2.3.23 or later with 1.6.0 for the busy coordinator line and the final Submit answers page. You decide whether to submit unless you enable automatic answers to questions.
With 1.3.0 the app can still show advice on ordinary questions. For manual permission advice, keep the phone connected. The phone matches the command and choices to
the current agent, terminal or session, and the open request in the question list,
log or tool call. It skips permission advice if it cannot identify that occurrence,
if the command is incomplete or if it may contain a secret. The server worker
handles queue requests and ordinary questions while the phone is away.

The server worker saves delivery history before sending a notice. Phones keep
separate histories for notices they send themselves. Two phones, or a restart
before a phone saves its history, can send a duplicate request for advice.
Save the recommendation file before replying in chat. If the turn ends without
a file, the user can tap **Ask again**. Only explicitly enabled automatic answers can send a choice.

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

With **Always**, the worker checks every four seconds, including when a blocked pane is still drawing its menu. Diagnostics shows counts for unread menus, phone permissions, working panes, excluded panes and skipped requests. It asks about blocking dialogs first, then requests, then prose questions. If the coordinator cannot take a message, the worker tries another eligible adviser right away. After a minute without advice, it asks again and prefers someone who has yet to see the question. It then retries every five minutes while the item stays open. It groups new items in one notice and asks the coordinator right away. A working coordinator can receive a new question every ten seconds. A reminder can join a new notice. On its own, it waits at least a minute after the last notice to that pane. It skips private, held and public-only advisers. The first valid suggestion shown stays on the card. The app reports the times in Diagnostics.

Every open item is asked again until it has a file, an answer or a clear reason: in Only when idle mode
the first try goes at once, the second after 300 s and each later one 600 s after the last, so a question is
never dropped after two tries. A question's id and digest ignore spacing and a trailing timer, so a wrapped
or rewrapped screen keeps its place. A file that exists under another name still counts as a file in the
outcome record; the record keeps only hashes, times and outcomes (answered, file, asked or none), no question
text. Only an answer the app accepts ends an item; an unusable or rejected file is recorded as a file and the
item is asked again. The asker is never sent its own menu question: a stand-in takes it, and with no stand-in the card says
why nothing will come.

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
the worker tries the next eligible advisor. After a handoff, it skips the previous coordinator on new requests and retries, except while the
current coordinator has its own dialog open: then the previous one may advise if it has quota left. Without a safe destination it waits.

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

## When the coordinator is busy

On a server with herdr's event socket, the worker wakes on a pane status change instead of
waiting for its next round, so a notice goes out as soon as the coordinator can take it. On
an older server it keeps its timed wait; the round count does not rise either way.

If no eligible coordinator can take a notice for a minute (the lead is in its own menu, is
busy, or none is set), the question card says which one and for how long, and the worker
asks the next eligible coordinator once. Private panes stay private and a free pane is never
asked. The first valid recommendation file still answers, digest checked, and the worker
never sends an answer itself.

## Automatic answers

Version 1.5.0 offers **Answer ordinary questions automatically** and **Approve commands automatically**. Both start off. Confirm each switch separately for each server. Cancel leaves it off. Installation never turns either on.

**Allow automatic command approvals on this server?** The server can approve a command the coordinator recommends without asking you again. A mistaken approval could delete files or publish work. Requests that need your code will still wait for you.

The server waits 10 minutes by default. Choose 1 to 1440 minutes. It also waits at least two minutes after seeing the exact recommendation. Changing the recommendation restarts that second timer. **Keep waiting** stops one countdown. **Turn off automatic answers on all servers** requests both switches off, including switches another phone enabled. A disconnected server can keep answering until it receives your change. Check the server confirmation when you reconnect.

The worker recognizes a limited set of numbered preferences such as color, language and file format. For a complete Claude review, it can send **Submit answers** only when ordinary automatic answers are enabled and the coordinator recommends submitting the displayed answers. Changing an answer invalidates that recommendation. For commands it needs a complete command and a direct one-time key in a Claude, Codex or OpenCode menu. It never presses Enter on a highlighted option. A menu that needs navigation, a standing grant, a text field, job delegation, a code prompt, a gateway request or an approval queue entry needs you.

The worker gives the current coordinator a one-time word for the blocked pane. Only an exact recommendation carrying that word can start a countdown. The worker checks the coordinator, privacy, holds, terminal, screen, draft and recommendation again before sending. A process with access to the same account may be able to read the word. Turn this feature on only if you trust the other processes and agents on the server. The coordinator can be wrong.

The phone records automatic answers in history. If the server cannot confirm that the prompt cleared, the entry stays unconfirmed and the worker does not retry that input. The server keeps up to 100 recent attempts under its private state directory. A reboot invalidates pending words. The phone's foreground timed default remains a separate setting.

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

## Coverage, failover and named reasons (1.7.0)

- **Coordinator's own questions and menu failover:** When the asking pane is the lead
  coordinator, the worker skips the lead and asks the next eligible subscription adviser
  immediately (no wait). When the lead is in a menu for another pane's question, failover
  happens after 10 seconds (instead of 60). While the lead is in a menu, every eligible
  subscription adviser in order counts, including busy stand-ins (using `--allow-busy` for
  Claude or `--queue` for other harnesses), never the asker itself. When the lead returns
  and an item still has no file, the lead is asked at once.
- **Worker-side permission dialogs:** The worker asks on non-restricted permission dialogs
  using the same `id` and `digest` as the phone so there is never a second notice. Masked,
  cut, or secret commands are not sent and record a fixed reason code.
- **Named reasons and rejection feedback:** Every skipped or dropped item records a fixed
  reason code (never the question's words) in `info` (`reasons` and `asked_by`). A rejected
  recommendation file triggers one short correction to the adviser immediately. Version 1.7.6 accepts up to
  400 characters for both request and question reasons, including timed answers.
  The question card shows the full reason.
- **Partial batch delivery and prose questions:** A stale item in a batch drops only itself
  and sends the rest in the same round. Prose questions take the last question sentence up
  to 1,000 characters while preserving code-block and list guards.

- **Multi-question sets:** When an agent opens a set of 2 to 4 questions, the worker reads
  all unanswered questions from the agent's session record (read-only, only for non-private
  panes, never opened for panes marked private): `~/.claude/projects`, `~/.codex/sessions`,
  and `~/.omp/agent/sessions`. For screen-only agents (including OpenCode and Agy) it caches
  each question as seen without pressing keys. All questions in the set go out in one notice
  with per-question digests (question text, options, multi flag, agent, session, call id),
  skipping the Submit summary page.
- **Event socket backoff and drain:** Failed event-socket subscriptions retry with growing
  backoff (2 s up to 60 s) even when the pane set has not changed; `wait()` drains all
  available socket bytes in one go and wakes at most once per second.

## Tests

Run `python3 -B -m unittest discover -s tests` from this folder. The simulator test
reads each agent’s sample screens and expected choices from the app test resources.
It excludes Hermes and checks that a new input prompt retires the previous menu. On Linux,
`python3 -I -B tests/measure.py` samples idle CPU use and peak resident memory.
Both use a temporary home and fake programs.
