# Questions

A queue for questions an agent files while it keeps working. The agent writes a question file, gets an id at once,
and goes on. The app shows the question in Waiting for you. Bill answers there, and the answer is written back into
the question's file. An agent can read the answer with `show`, and acknowledge that it arrived with `ack`.

The tool runs nothing and types into no pane. A choice is recorded; no command is built from it. Answering is only
over an SSH login from outside Herdr, tmux and screen, so an agent can never answer its own question.

## Commands

```
user-question ask --file F
user-question list [--json] [--private]
user-question show ID [--json] [--private]
user-question withdraw ID
user-question ack ID
user-question answer ID --digest D --file F --via app
user-question info
```

`ask` reads a question file and prints `{"v": 1, "id": "QN-...", "digest": "...", "expires": ...}`. The same
question from the same pane, by content, keeps the same id. A pane has at most 8 open questions.

`list` prints the open questions oldest first, then the ones that ended recently. `--json` prints the whole list as
JSON. `show ID` prints one. `withdraw ID` takes back an open question, and only the pane that asked can withdraw it.
`ack ID` marks the answer of an answered question as read, and only that pane can acknowledge it.

`answer` is the app's path. `--via app` is required, and the caller must be an SSH login outside Herdr, tmux and
screen. It checks the digest, the option labels, the free text rule and the state, then records the choice. It
refuses a wrong digest, an option that is not there, text where none is allowed, a closed or expired question, and
any caller inside Herdr, tmux or screen or without an SSH login.

## The question file

```json
{
  "v": 1,
  "agent": "helper",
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
      "default": null
    }
  ]
}
```

One to four questions. Each has a header, text, one to eight options with a label and a description, whether any
number may be chosen, whether typed text is allowed, and a default option label or null. `holds_work` says the asking
agent cannot go on until this is answered; such a card sorts first and no default fires while it is true.

## The stored question

One JSON file per question, in the plugin's own state folder (a .local/state path). The folder is mode 700 and each
file mode 600; a file is written by a temporary name and renamed under a lock, so a reader never sees half of one.

Fields: `id`, `v`, `digest`, `pane`, `agent`, `card`, `private`, `holds_work`, `created`, `expires`, `state`,
`questions`, `answers`, `decided_by`, `delivered`, `acked`. The digest is over the whole question (version, pane,
agent, card, private mark, holds_work and the questions), worked out at each read and never saved in the file. It is
what `answer` checks, so an edited question gets another one.

`state` is `open`, `answered`, `withdrawn` or `expired`. When an open question passes `expires` it ends: if it has a
default and does not hold work, the default is recorded as the answer with `decided_by` set to `default`; otherwise it
becomes `expired`. Expired questions and answered questions whose answer was acknowledged go after seven days.

## Privacy

A question is private when the server's pane setup marks it: the `never_open` name list, the `private_panes` tab id
list, or `"private": true` for the whole server. A name matches an agent and that name with a suffix, ignoring case.
No file means every pane is public; a file that cannot be read closes everything.

`list --json` leaves a private question's pane, agent, card, questions and answers out, and keeps only its id and
status. `--private` prints them, and only from the app's SSH login, never from inside Herdr, tmux or screen.

## What is not here yet

This is slice 1a: the store and the tool. It does not deliver an answer to the asker (`delivered` stays false and
`ack` is the agent's own mark), it does not put questions into the app's Waiting for you list, and it is not wired
into the app's plugin list. Those come with the app slices. Nothing here runs a command, reads a secret, or writes
outside its own state folder.
