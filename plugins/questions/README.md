# Questions

A queue for questions an agent files while it keeps working. The agent writes a question file, gets an id at once,
and goes on. The app shows the question in Waiting on you. The user answers there, and the answer is written back into
the question's file. An agent can read the answer with `show`, and acknowledge that it arrived with `ack`.

The tool runs nothing and types into no pane. A choice is recorded; no command is built from it. Answering is refused
inside Herdr, tmux or screen and outside an SSH login. That guard is **a convention, not a protection**: every
program here runs as your own user, so an agent could edit a question file by hand or call the tool over its own SSH
login. Nothing in this slice holds an app-side secret. A question also never authorizes anything. A command still
needs its approval in the approval queue, with its code, exactly as before.

## Commands

```
user-question ask --file F
user-question list [--json] [--private]
user-question show ID [--json] [--private]
user-question withdraw ID
user-question ack ID
user-question answer ID --digest D --stdin --via app
user-question answer ID --digest D --file F --via app
user-question info
```

`ask` reads a question file and prints the id, the digest, the expiry and the authorization reminder. The tool uses
`HERDR_PANE_ID` to look up the pane with Herdr from a fixed installation folder. It checks that the pane's
shell is an ancestor of the caller. If it cannot verify that link, it refuses the request. It never picks the
focused pane. A pane without a detected agent stays private. Repeating a question in the same session returns
the same id. If the terminal or session is missing, the tool cannot reuse, withdraw or acknowledge a question. Each pane can have eight open questions.

`list` prints the open questions oldest first, then the ones that ended recently. `--json` prints the whole list as
JSON. `show ID` prints one. `withdraw ID` takes back an open question, and only the pane that asked can withdraw it.
`ack ID` marks the answer of an answered question as read, and only that pane can acknowledge it.

`answer` is the app's path. `--via app` is required, and the caller must be an SSH login outside Herdr, tmux and
screen. The app checks for `"answer_stdin": true` in `info` and sends the answer file as JSON on standard input
with `--stdin`. The tool also accepts `--file F` on its own. Answer text stays out of command arguments.
The tool checks the digest, that
every question has one answer or an explicit skip, the option labels, the free text rule and the state, then
records the choice. It refuses a wrong digest, an unknown label, repeated labels, text
where none is allowed, a skip mixed with any other entry for that question, a partially answered set, a closed or expired question, and any caller inside Herdr, tmux or
screen or without an SSH login.

## The question file

```json
{
  "v": 1,
  "card": "example-card",
  "holds_work": false,
  "minutes": 1440,
  "questions": [
    {
      "header": "A choice",
      "text": "Which way?",
      "options": [{"label": "A", "description": "The first way."}],
      "multi": false,
      "free_text": true,
      "default": null,
      "recommended": "A",
      "recommended_reason": "The first way is the one this card is about."
    }
  ]
}
```

One to four questions. Each has a header, text, one to eight options with a label and a description, whether any
number may be chosen, whether typed text is allowed, and a default option label or null. A label may not contain the words
`Approve`, `Deny`, `Allow` or `Not now`: a question is not an approval. `holds_work` says the asking agent cannot go
on until this is answered.

`recommended` is the asking agent's own advice: one option label, or a list of labels when `multi` is true.
`recommended_reason` is up to 400 characters. Both are optional, and a file without them stays valid. They are advice
only: they are never an answer and never become a default on their own. The card shows them at once, and the user still
chooses.

An agent asks and goes on. It writes the question file, runs `user-question ask --file F`, and gets the id at once. It
notes the id on the card it is working on, does other work, reads the answer with `user-question show ID`, and
acknowledges that it arrived with `user-question ack ID`. `holds_work` is right only when the agent cannot take its next
step until the user answers; with it false the agent keeps working and reads the answer when it comes.

## The stored question

One JSON file per question, in the plugin's own state folder under `.local/state`. The folder is mode 700 and each
file mode 600; a file is written by a temporary name and renamed under a lock, and both the file and the folder are
fsynced, so a reader never sees half of one and a power cut does not lose a recorded answer.

Fields: `id`, `v`, `digest`, `pane`, `tab`, `agent`, `card`, `private`, `holds_work`, `created`, `expires`, `state`,
`questions`, `answers`, `decided_by`, `delivered`, `acked`. The digest is over the whole question (version, pane,
tab, agent, card, private mark, holds_work and the questions), stored when filed and checked when answered.
The store keeps the agent, terminal and session together in `occupant` when all three are available.
The app sees `delivery` and `delivery_note`. The session identifier stays in the store.

`state` is `open`, `answered`, `withdrawn`, `expired` or `defaulted`. When a question times out,
a default applies only if every question has one, the request does not hold work and the choices and
descriptions pass the safety checks. Otherwise it expires. A default leaves `answers` empty. The app receives
`default_choices`, a note explaining that the user did not answer and `is_user_answer: false`.

The store keeps finished records for up to seven days, with limits of 64 records per pane and 400 overall.
It keeps open questions and removes older finished records first, saving unread answers for last.
Commands that read the queue report unreadable records on standard error. `list --json` includes a
`skipped` count.

## Privacy

A question is private when the server's pane setup marks it: the `never_open` name list, the `private_panes` tab id
list, or `"private": true` for the whole server. A name matches an agent and that name with a suffix, ignoring case.
The mark is read again when a question is listed, so adding a pane later hides its open questions too. No setup file
means every pane is public; a file that cannot be read closes everything.

`list --json` leaves a private question's pane, tab, agent, card, questions and answers out, and keeps only its id
and status. `--private` prints them, and only from the app's SSH login, never from inside Herdr, tmux or screen.

## Answer delivery

When Herdr starts the plugin, a worker checks for answers every five seconds. If Herdr stops responding,
the worker waits and checks again. It stops when the plugin is disabled or removed. It sends one line through
`herdr agent prompt` to the agent that asked. For example, the agent might see
`Answer to QN-12345678: Which color? = Blue`. Several questions share one line. The worker escapes control
characters, folds whitespace and shortens long fields to fit 1,024 characters. Use `user-question show ID`
for the full answer. Question text and answers are data. A choice never authorizes a command.

The worker checks the terminal, session and visible editor twice. It waits if the agent is busy, a question
is open, the editor contains a draft or it cannot recognize an empty editor. It skips private questions,
acknowledged answers, withdrawals, defaults and unanswered questions that have expired.
If a pane becomes private, delivery stops with a note. The worker never redirects an answer to another pane.

An answer recorded before the question expires can wait up to 24 hours from the time you answered.
If the question's time limit passes while the agent is busy, the message starts with
`Answer to QN-12345678 (after the time limit):` so the agent can check whether it already used a default.
After 24 hours the worker marks delivery as failed and leaves a note for you.

The question stays `answered` so the agent can still acknowledge it with `user-question ack ID`.
The separate `delivery` field shows what happened.

- `answered` means the reply is waiting for the original agent.
- `sent` means the worker saved the attempt before calling Herdr.
- `delivered` means Herdr accepted the prompt. Only the agent can mark it read with `ack`.
- `failed` means you should read `delivery_note` and check the original pane. If the agent restarted,
  the terminal changed or the worker stopped during a send, the worker never tries that answer again.
  Check whether the answer arrived before passing it on yourself.

When the worker is stopped, you can check the queue once by running `python3 -I -B delivery.py once` in the plugin directory.

## In the app

The app polls enabled servers in parallel. Only the list command sets `HERDRDROID_QUESTION_CARDS=1`.
The app requests private questions over its SSH login. Private words stay out of the shared card title,
logs and advice. If the tool cannot accept answers over standard input, update the plugin before answering.

**Waiting on you** shows one set of questions and how many more are waiting. A new arrival leaves the open
card in place. **Answer later** opens the next set without sending anything. Your draft follows the request
across a rotation. A different server, request id or digest starts a fresh draft. Android can restore
a public draft after a restart once the queue confirms the request. Private drafts stay in memory only.

A failed poll keeps the last cards and choices on screen. Answering waits for a successful poll.
After two failures, the card shows when the last poll succeeded. Each poll reads the list once.
If the server refuses private requests, the next poll asks for the public list. The app remembers
that choice and the reply format for this connection. Approvals refresh independently.

Pick an option or type a reply where allowed. For multiple choices, you can also add text. Use **Skip**
for an individual question you choose to leave unanswered. Tap **Answer** once for the set. A question
needs no approval code. If the connection drops, the app checks the queue again without resending.
Answered, expired and withdrawn questions leave the list. The card distinguishes an agent’s default
from your own answer and says when the agent skipped a question.

The advice reader does not read this queue.

## Question hooks

Install or update **Questions** in the app and open **Waiting on you**. Claude Code can now
send an `AskUserQuestion` dialog to the phone and keep working. Only Claude Code queues
questions automatically. Codex, OpenCode, Gemini CLI, Pi and all other agents keep their usual dialogs.

Before you confirm, the app names the file it will edit on the server. It adds one
`^AskUserQuestion$` entry under `hooks.PreToolUse` in `~/.claude/settings.json`.
If the file exists, the app saves a dated copy beside it before replacing it. It keeps the
file permissions and the order of existing entries. A second install leaves the entry alone.
Turning Questions off or uninstalling it removes only the entry the app added.
If you added the example below yourself, remove it yourself when you no longer need it.

Check the Questions row for the current setting. [Claude Code watches for settings changes](https://code.claude.com/docs/en/hooks-guide).
If `/hooks` still does not list the new hook after a few seconds, restart Claude Code.
If the settings file contains invalid JSON, is a link or changed during the edit, the app
leaves it alone. Check the file on the server and follow the manual steps below.
The server reports the result without sending the settings to your phone.

The phone sets `HERDRDROID_QUESTION_CARDS=1` when its card reader calls `user-question list --json`
over SSH, with or without `--private`. The server records the poll time in `cards-ready`. The hook checks that the poll and the
delivery worker's last update are at most two minutes old and that the worker still holds `delivery.lock`.
A manual delivery check cannot turn on automatic filing.

The hook gives Herdr and the process lookup three seconds in total to verify the public pane,
terminal and agent session. If verification fails, time runs out or the queue is busy, the
original dialog stays open.
It also leaves the dialog alone when it cannot represent every question and choice, the queue is full,
or a write fails. It skips permission and approval prompts. A recommendation appears in the option
description and never becomes a default. After saving the question, the hook stops the live dialog
and tells the agent the queue id in one line. The answer arrives separately.

### Claude Code

For manual setup, add this entry to the existing [PreToolUse hooks](https://code.claude.com/docs/en/hooks#pretooluse).
Keep other hooks in place. Remove this entry to return to live questions.

```json
{
  "matcher": "^AskUserQuestion$",
  "hooks": [
    { "type": "command", "command": "\"$HOME/.local/bin/user-question\" hook" }
  ]
}
```

The hook reads one JSON event on standard input. Only a saved question produces a `deny` decision
for that specific tool call. For example, the agent sees
`Queued as QN-12345678. Continue other work while the user decides.`
