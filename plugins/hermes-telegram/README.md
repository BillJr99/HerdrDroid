# Hermes Telegram (herdr plugin)

This plugin adds a herdr tab, "Hermes Telegram", for Hermes's messaging sessions (Telegram and
other platforms). In it you can:

- list the sessions;
- attach to one as a viewer and follow its transcript live;
- reply into that exact session;
- with the [herdr-bridge](../../plugins/herdr-bridge/README.md) Hermes plugin present,
  answer its approvals and clarify questions.

HerdrDroid shows the tab like any other terminal pane, so you can also use it from the phone.

It is a line-mode terminal program that uses only the Python 3 standard library. It reaches
Hermes the way Hermes supports for a client running as the same user:

1. `hermes gateway attach --json` prints the loopback WebSocket address and a single-use ticket.
   The ticket expires after 30 seconds and travels only as a WebSocket subprotocol, so it is never
   printed or stored.
2. The pane then uses the canonical session protocol over that socket.

## Commands

| Command | Does |
|---|---|
| `/list` | Messaging sessions, newest first (platform, last activity, title; no chat ids) |
| `/open N` | Attach to session N: recent transcript, live events, pending prompts |
| any text | Reply in the attached session (`prompt.submit` with a UUID `submission_id`, then "Sent") |
| `/pending` | Pending approvals and questions |
| `/approve [N] once` | Approve this one time |
| `/approve [N] session` | Approve for the rest of this session. You must type `approve for session` |
| `/approve [N] always` | Add the command to Hermes's permanent allowlist. You must type `always approve` |
| `/deny [N]` | Deny |
| `/answer [@N] TEXT` or `/answer [@N] #K` | Answer a question, by text or by choice number. `#1,#3` picks several on a multi-select question (sent as the JSON array of labels that Hermes decodes as separate selections). Typed text on a multi-select question is sent as a one-item JSON array, so text that looks like an array stays one answer. `/answer 42` answers "42"; pick question 2 with `@2` |
| `/skip [N]` | Skip a question |
| `/back` | Leave the session (plain detach) |
| `/reconnect` | Reconnect now |
| `/quit` | Detach and close the tab. The startup hook will not reopen it until you open it again |

`N` is the prompt's number in `/pending`. Without `N`, the command acts on the oldest pending
prompt of that kind.

## Behavior and safety rules

- **Plain detach only.** `/back`, `/quit`, switching sessions and closing the pane all send
  `session.detach` with only `session_id` and `subscription_id`. They never send an `end_reason`.
  An `end_reason` from the last viewer starts the gateway's session close
  (`gateway/session_authority.py:446-449`). On a messaging session, that close blocks the chat's
  async delegations until a viewer attaches again (`gateway/session_viewer_close.py:82-86`). With
  `tui_close` or `new_session` it can also reset the chat (`:45`, `:362-366`).
- **A real terminal for any answer.** Approve, deny, answer and skip are refused unless stdin and
  stdout are both a terminal. Piped or scripted input can read and reply but never answer.
- **The gate.** Approve and answer are offered only when the gateway answers
  `plugin.herdr-bridge.status`. Without the plugin, the pane says so and stays read and reply only.
- **The whole command.** An approval can be approved only when the pane shows the whole command,
  which Hermes has already redacted. The pane offers only Deny for an empty command, one
  longer than 6000 characters, or one containing a reserved prompt heading.
  Version 1.0.2 indents continuation lines in chat messages and displays the number sign in
  `== approval #` and `== question #` as `No. ` in outside text. This keeps a wrapped message
  from looking like a new request. Update the server plugin as well as the app.
  Each shown command ends with a marker row, `-- end of command #N --` (plain ASCII, N is the
  approval's number), printed after the last `  | ` row and before `reason:`. The marker starts
  with neither `  | ` nor `reason:`, so no command row can be it. A reader (the HerdrDroid card) uses
  it to tell a command row the pane hard-wrapped from a reason row, whatever the pane's width.
- **Typed confirmations.** `session` and `always` each need a typed phrase, and the pane first says
  what the choice does.
- **Prompt receipts.** A settlement, answer or skip names its prompt number. The phone keeps other open requests visible when messages or tool output arrive. Older unnumbered receipts clear all earlier cards.
- **Answered elsewhere.** `already_resolved` and `stale_generation` mean someone already answered,
  in Telegram or another client. The pane says so and removes the prompt.
- **Exact targets.** Each prompt gets a number when it is shown. The number is bound to the prompt's
  exact session, `prompt_id`, `execution_generation`, attachment, socket and a digest of what was
  shown: command, description, choices and question. Numbers grow for the whole pane session and
  are never reused, not even after a reconnect or a refresh. A number from before one is refused.
  If a prompt's body changes under the same id, its old number is retired and it gets a new one.
  `/approve 1` after #1 settled is refused, even when another prompt is pending. Before an answer is sent, the pane re-proves the binding three times: after any typed
  confirmation, before the mark and after the mark. It also re-asks `plugin.herdr-bridge.status`
  and requires `marked: true`. It never reconnects on this path: a replaced socket refuses. The
  answer is accepted only when Hermes replies with the same `prompt_id` and an explicit
  `resolved` / `already_resolved`. Anything else is reported as unconfirmed and not retried.
- **Attach checks.** `session.resume` must return exactly the chosen session id and a subscription.
  Otherwise the pane plainly detaches what Hermes returned and opens nothing. The same rule applies
  when reattaching after a reconnect.
- **Event continuity.** Prompt state changes only on sequenced control frames that name exactly
  the attached session and whose payload kind matches the frame. Events that arrive while a
  snapshot is being fetched are buffered. Only those
  past the snapshot's watermark are applied, in order. A changed `replay_epoch` pauses all prompt actions until `/pending` resyncs from a fresh
  snapshot. Hermes's own `session.replay_gap` (gateway/session_events.py:93-100) has no top-level
  `seq` and means this socket's event subscription ended. It is handled before the sequence check:
  prompt actions pause and the pane resubscribes at once with `session.resume`. Every snapshot fetch
  is pinned to its socket, session and a recovery generation. A result that comes back after Back,
  another Open, a reconnect or a newer refresh is discarded, and its subscription is plainly
  detached. The pane never detaches the subscription it holds now. Every recovery state change,
  including the cleanup after a mismatch or an error, happens under one lock and only while that
  same recovery is still current, so a newer session is never cleared or paused. A newer gap that
  arrives during a refresh triggers one more refresh. The refresh worker belongs to one
  attachment, and it checks for a pending gap and stops in a single step, so a gap that arrives as
  it finishes is never lost. If the worker hits an unexpected error, it changes state first, under one
  lock: it releases its slot and clears its recovery, and only if both are still its own (same
  socket, session and recovery counter). Then it writes one line to `errors.log` in the state
  directory (mode 0600: where, exception type and code locations, never the message text) and
  prints its notes, each guarded so a broken terminal cannot abort the cleanup. Prompt actions pause and it
  retries the resubscribe once. After that, `/pending` or the next gap refreshes again.
- **Clarify choices.** `#K` sends the choice text exactly as shown. It refuses when the label could
  have been altered by Hermes's display projection (`_redact_approval_command`): a secret mask, a
  `head...tail` mask, an escaped hidden character, or a `⟨…⟩` whitespace or blank-line marker. In
  that case, type the answer or use Telegram. The live check runs Hermes's own projection over
  altered labels to confirm this.
- **Transcript.** Only Hermes's display projection (`display_messages`) is shown, never the raw
  `messages`.
- **Connection.** Only a loopback `ws://` address is accepted, because the ticket travels in a
  header. CR, LF and NUL are refused in the address and in every header value. A replaced
  connection closes the old one, and a close the pane itself asked for starts no background retry.
  An unmark that could not be delivered is retried on the next connection or the next foreground
  action (a background reconnect never sends one), and the plugin expires marks after 15 seconds
  anyway.
- **Receipts.** "Sent" is shown only after `prompt.submit` returns a valid admission and
  `prompt.receipt` returns that same admission. A valid admission has an id, a known status and,
  when the receipt names one, this exact session. Anything less keeps the reply as unconfirmed.
  An exact retry (same id, same text) gets the original admission's receipt back. An
  `admission_conflict` means the id was admitted with other text, so it is reported as not
  confirmed, never as sent.
- **Replies.** A reply whose receipt was lost is retried with the same `submission_id`, but only
  into the session it was written for. Leaving or switching sessions drops it, with a notice.
- **Log.** Every outside answer is appended to `answers.log` in `HERDR_PLUGIN_STATE_DIR` (mode
  0600). Each line holds the time, kind, choice and result only: no command, no answer text, no ids.
- **Remembered chat.** A successful `/open` records that chat's session id in `last-chat.json` in
  `HERDR_PLUGIN_STATE_DIR` (mode 0600, written atomically with a temp file and `os.replace`; the id
  only, never message text, a title or a token).
- **Startup attach.** On every start the pane attaches to a chat whenever any messaging session
  exists, so it never sits on the numbered picker by default. The order is: (a) the remembered chat;
  else (b) the newest session whose source is `telegram`; else (c) the newest messaging session. It
  prints one line naming the pick and the reason, for example
  `reattached to <name> (the chat the pane was on last); /list to switch` or
  `attached to <name> (newest Telegram chat); /list to switch`. When the remembered chat is gone it
  says so and moves on to (b). An attach that fails (the chat vanished, the snapshot was refused or
  had no subscription) falls through to the next candidate, and only when none attaches, or there
  are no sessions, does the pane show the list. `--no-attach` / `HERMES_TELEGRAM_NO_ATTACH=1` lists
  without attaching. `/back` forgets the remembered chat; the detach on exit keeps it. Attaching at
  startup only resumes as a viewer: it sends no message,
  approval, answer, mark or unmark, and a reply whose receipt was lost stays kept.
- **Reconnects.** After a gateway restart the pane resubscribes (`session.resume` without the
  transcript) and replays what it missed with `session.events.since`. A reply whose receipt was
  lost is resent with the same `submission_id` when a command's reconnect (or `/reconnect`) does the
  resubscribe. Only the creator of a socket announces it and resubscribes, so a foreground command
  and a background retry can never both attach. An automatic refresh (a replay gap) never resends:
  it keeps the reply and reports it the same way a background reconnect does.
- **Background reconnect.** When the gateway closes the socket the pane says so once and retries in
  the background with bounded backoff (2, 5, 10, 30, then every 60 seconds), printing one line when
  it is back, so the prompt keeps working without typing a command first. A background reconnect
  sends nothing on its own: no message, approval, answer, mark or unmark, and an approve or answer
  that was waiting on the dropped socket refuses (see the rule above) instead of reconnecting and
  replaying. A reply whose receipt was lost is kept, never resubmitted, and shown as
  `not sent, resend by hand: ...` so you can send it again yourself. A replay gap reported while
  that resume is in flight keeps the reply too, because its refresh is automatic as well. If the
  replacement drops during its resume request, the worker waits its backoff and tries again instead
  of leaving the pane offline. A close that lands between the worker's last liveness check and its
  exit is not lost either: the worker clears its flag and re-checks the socket in one critical
  section, so a socket that is already gone starts a fresh attempt there. An unmark that could not
  be delivered stays queued for the next foreground action, which delivers it. Shutdown owns the
  worker: the thread is created and started under the lock, and a connect that was in flight when
  shutdown began is closed instead of published.
- **Messages typed in Telegram.** The event stream carries no user text for a turn someone else
  started, so on `message.start` of such a turn the pane reads the newest user row with
  `session.transcript` and shows it. The result is used only if it names exactly that session and
  the socket, subscription and attachment have not changed since the read began.
- **Server requests.** Requests the gateway sends to clients (sudo, secret, batch clarify) are
  declined at once. Those prompts stay with their own surfaces.

## Who can answer

Anything running as the gateway's Unix user can mint a ticket and answer prompts. The pane does not
change that. It adds the opt-in plugin gate, the terminal rule, typed confirmations and the log. The
herdr-bridge plugin adds the note in the chat ("Approved once from herdr").

## Install

```sh
herdr plugin link ./plugins/hermes-telegram
herdr plugin action invoke open --plugin herdrdroid.hermes-telegram
```

The app does both when you tap **Install** on its Plugins screen: its last step is the `initialize` action, which opens the
tab unless it is open already. **Remove** closes the plugin's own tab first.

The `[[startup]]` hook reopens the tab after herdr restores its session. It skips the reopen when a
tab titled "Hermes Telegram" is already open, or when you closed it with `/quit`. Set `HERMES_BIN` if
`hermes` is not on the PATH herdr gives plugins.

A reopened tab reattaches to the chat it was on last (else the newest Telegram chat, else the newest
messaging session); add `--no-attach` to the pane command (or set
`HERMES_TELEGRAM_NO_ATTACH=1` in herdr's environment) to open on `/list` instead.

## Uninstall

Close the tab, then run `herdr plugin unlink herdrdroid.hermes-telegram` (or disable it). The plugin
keeps only `answers.log`, `last-chat.json` and a `closed-by-user` flag in its state directory.

## Why a separate tab, not a switch inside the Hermes CLI pane

Switching the existing Hermes CLI pane into a Telegram session is not safe today, and a plugin
cannot make it safe:

- The classic CLI is a gateway viewer (`hermes_cli/gateway_session_store.py:1-14`). Its `/resume`
  attaches with `session.resume` (`hermes_cli/cli_commands_mixin.py:676-679`). Leaving the session
  ends it with `end_reason`:
  - another `/resume` sends `resumed_other` (`cli_commands_mixin.py:688`, then
    `gateway_session_store.py:372-391`);
  - `/new` sends `new_session` (`hermes_cli/cli_session_mixin.py:591`);
  - exiting sends `cli_close` (`hermes_cli/cli_shutdown.py:303`).
- If the CLI was the last viewer, the gateway runs `close_viewer_session`. That fences and
  interrupts the Telegram chat's async delegations by its route key
  (`gateway/session_viewer_close.py:82-86`). The fence lifts only when a viewer attaches again
  (`gateway/session_authority.py:398-399`).
- For `new_session` (and `tui_close`), the close lifecycle can also reset the route
  (`session_viewer_close.py:45`, `:362-366`). In the live check, detaching a Telegram session with
  `end_reason` `resumed_other` and then `new_session` did not end its row, store a close or reset
  the chat: the next Telegram turn kept the same session and history. A messaging session has no
  local creation receipt (`gateway/session_acp_lifecycle.py:44-47`), so `settle_viewer_close`
  stops at `:280-282`. The delegation fence above runs before that check, and it is in-process
  state that the live check could not observe.
- Plugin slash commands of the classic CLI run inside the gateway (`hermes_cli/gateway_plugin_commands.py:1-12`).
  A plugin `/telegram` or `/back` command therefore cannot change which session the CLI process
  views, or how it detaches.

Making the CLI switch safe would need a Hermes core change (detaching without `end_reason` when the
session being left is a messaging session). This project makes no core changes, so the separate tab is
the supported way in.

## Live check

The pane and the herdr-bridge plugin were run against a real `hermes gateway run`. The setup was a
throwaway container with a fresh Hermes home and the real Telegram adapter, pointed at Hermes's own
Telegram Bot API stand-in (`tests/fakes/platforms`) and its fake model (`tests/fakes/fake_llm_provider.py`).
No real credentials were involved. That run confirmed:

- a same-user ticket from `hermes gateway attach` can list and `session.resume` a Telegram session;
- the event names the pane relies on: `message.start`, `message.delta`, `message.complete`,
  `tool.start`, `tool.complete`, `approval.request`, `approval.settled`, `clarify.request`,
  `clarify.settled`;
- approvals raised by a Telegram-originated turn reach the pane and are answered with each of the
  four choices, and clarify questions are answered and skipped;
- a Telegram tap first makes the pane's answer come back `stale_generation`;
- a plain detach leaves no stored close, does not end the row, and the chat keeps its session and
  history;
- the outside user text is not echoed into Telegram. Only the agent's reply is delivered there.

## Tests

```sh
python3 -B -m unittest discover -s plugins/hermes-telegram/tests
```

The tests drive the pane with fake gateway frames and a fake loopback WebSocket gateway. They cover
listing, attaching, plain detach, events and dedupe, reconnect with `session.events.since`, replies
and retries, every approval choice, typed confirmations, `already_resolved`, `stale_generation`,
long or empty commands, refusal without a terminal, the absent-plugin gate, clarify answers, and the
startup hook.
