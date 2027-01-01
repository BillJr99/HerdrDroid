# Questions

A queue for questions an agent files while it keeps working. The agent writes a question file, gets an id at once,
and goes on. The app shows the question in Waiting for you. The user answers there, and the answer is written back into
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
user-question answer ID --digest D --file F --via app
user-question info
```

`ask` reads a question file and prints the id, the digest, the expiry and the authorization reminder. The tool uses
`HERDR_PANE_ID` to look up the pane with Herdr from a fixed installation folder. It checks that the pane's
shell is an ancestor of the caller. If it cannot verify that link, it refuses the request. It never picks the
focused pane. A pane without a detected agent stays private. Repeating a question in the same session returns
the same id. Each pane can have eight open questions.

`list` prints the open questions oldest first, then the ones that ended recently. `--json` prints the whole list as
JSON. `show ID` prints one. `withdraw ID` takes back an open question, and only the pane that asked can withdraw it.
`ack ID` marks the answer of an answered question as read, and only that pane can acknowledge it.

`answer` is the app's path. `--via app` is required, and the caller must be an SSH login outside Herdr, tmux and
screen. It takes the choices from `--file F` or from `--answers JSON`, never both. It checks the digest, that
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
      "default": null
    }
  ]
}
```

One to four questions. Each has a header, text, one to eight options with a label and a description, whether any
number may be chosen, whether typed text is allowed, and a default option label or null. A label may not contain the words
`Approve`, `Deny`, `Allow` or `Not now`: a question is not an approval. `holds_work` says the asking agent cannot go
on until this is answered.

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

## In the app

The app reads this queue in the same round as the approval queue, only where the plugin is installed, and shows one
card per question set in **Waiting on you**, beside the chat and dialog cards. A card carries every question of the
set, marks the recommended option, allows typed text where it is allowed and several choices where it allows them,
and gives each question an explicit skip. A card that holds an agent's work sorts first, then oldest; Answer later
never answers. A default is shown as `If you do not answer: ...`, and a defaulted card never looks answered.

An answer is one call of `answer` with the id and digest, sent once and accepted only after the tool confirms it.
A lost connection keeps the picks, marks the card not sent and never sends a second answer; a changed or closed
question is named. A choice needs no code, and nothing on the card reads like an approval of a command. Private
questions are shown on the phone and go to no log, report or adviser.

## What is not here yet

The cards are in the app, but the server does not deliver an answer to the asker yet (`delivered` stays false and
`ack` is the agent's own mark), the harness hooks that file a question from a live prompt are not built, and the
advice reader does not read this queue. Those come with the later slices. Nothing here runs a command, reads a
secret, or writes outside its own state folder.
