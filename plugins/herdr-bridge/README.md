# herdr-bridge (Hermes plugin)

herdr-bridge lets herdr's "Hermes Telegram" pane and HerdrDroid answer approvals and clarify
questions raised in Hermes messaging sessions, such as Telegram. Each outside answer is recorded in
the chat it came from. If the plugin is not installed and enabled on a Hermes gateway, both clients
stay read and reply only on that gateway.

The plugin answers nothing itself and grants no permission. Answers still go through the gateway's
own `approval.respond` and `clarify.respond` verbs, and those verbs still check the prompt id, the
execution generation and the caller's subscription.

## What it registers

| Name | Kind | Purpose |
|---|---|---|
| `plugin.herdr-bridge.status` | RPC | The presence gate. Returns `{"plugin": "herdr-bridge", "interface": 2, "outside_answers": true, "mark_tokens": true, "chat_note": true, "card_settle": false, "approval_choices": [...]}` |
| `plugin.herdr-bridge.mark` | RPC | `{session_id, kind: "approval"\|"clarify", choice, surface: "herdr"\|"herdrdroid", token, prompt_id?, execution_generation?}`, sent just before the client answers. Returns `{"marked": true, "ttl_s": 15, "token": "<the same token>"}` |
| `plugin.herdr-bridge.unmark` | RPC | `{session_id, token}` (both required) removes exactly that session's mark with that token, never another session's. The older `{session_id, kind, choice}` form still works. The client sends it when its answer did not land (`already_resolved`, `stale_generation`, unknown outcome) |

**Client contract (herdr pane and HerdrDroid).**

- Offer approve and answer only when `status` returns `interface >= 2`, `outside_answers: true` and
  `mark_tokens: true`.
- Generate a fresh token for each mark. A retried mark with the same token replaces the earlier
  one atomically, under the store's single lock, so retries never pile up. `token` is 8 to 64 characters of `[0-9A-Za-z_-]`.
- Answer only if `mark` returns `marked: true` and echoes exactly that token.
- A bridge with interface 1 leaves the client read and reply only.
| `post_approval_response` | hook | Uses up a matching approval mark and posts the chat note |
| `on_human_input_resolved` | hook | Uses up a matching clarify mark when the question was submitted, then posts the chat note |

Chat notes are fixed phrases:

- Approvals: "Approved once from herdr", "Approved for this session from herdr", "Always approved
  from herdr", "Denied from herdr".
- Questions: "Answered from herdr", "Skipped from herdr".

Notes name `HerdrDroid` instead when the answer came from the app. A note never contains the
command, its description, the answer text, secrets or any id. A surface name the plugin does not
know reads as "another app".

## Why a mark is needed

The gateway approval hook payload has no actor. It carries the command, the pattern keys, the
session key and the surface (`tools/approval_gateway_wait.py:184-189`). A Telegram tap and an
outside `approval.respond` therefore look the same to a plugin. The mark is how the client says
"this answer is mine". A Telegram tap leaves no mark, so it gets no note. Telegram already edits
its own card when it is tapped.

A mark lasts 15 seconds (the mark-to-answer window on a loopback socket) and is used once. It matches on the session, the kind and the choice.
Clients send a unique `token` with each mark and remove exactly that mark (`unmark` with the
`token`) when their answer did not land, or when the mark call's outcome is unknown.

Attribution is best effort. The hook names neither the prompt nor the actor, so in two cases a mark
can be used up by the wrong answer:

- a Telegram answer with the same choice lands first;
- a second prompt of the same kind is pending in the same session (clarify marks match any choice).

The answer itself is never affected, only which note the chat shows.

## Presence check (the gate)

Clients call `plugin.herdr-bridge.status` on the gateway socket after they connect. Any success
with `outside_answers: true` turns on approve and answer. An error (`-32601` / `unknown_method`
when the plugin is absent or disabled) keeps the client read and reply only. The answer comes from
the running gateway, so this check also covers a plugin that is installed but not loaded. To check
by hand, run `hermes plugins list`.

## Install

```sh
mkdir -p ~/.hermes/plugins
cp -r hermes-plugin/herdr-bridge ~/.hermes/plugins/herdr-bridge
hermes plugins validate ~/.hermes/plugins/herdr-bridge
hermes plugins enable herdr-bridge
```

Then reload the gateway's plugins (the `reload-plugins` verb, or a gateway restart at a quiet
moment) so that the RPC methods and hooks load.

## Uninstall

```sh
hermes plugins disable herdr-bridge
```

Move the directory out of `~/.hermes/plugins/` and reload plugins. Clients go back to read and
reply only the next time they connect.

## Security notes

- **Who can answer.** Any process running as the gateway's own Unix user can get a gateway ticket
  (`hermes gateway attach`). That process can answer any pending approval in any messaging session
  of that profile, including "always". This is true with or without this plugin. Hermes's per-chat
  approver rules do not apply to host surfaces (`gateway/approval_actor.py:20-23`). The plugin adds
  the opt-in gate and the record in the chat. The herdr pane adds a real-terminal requirement and
  typed confirmations for `session` and `always`.
- **No widening.** Marks never resolve anything. Only the gateway's verbs do, with their generation
  fence.
- **Isolation.** `ctx.post_message` is in-process only. Under `plugins.isolation: host` the note
  is not posted, and the answer itself is unaffected.

## Removing the Telegram buttons: not possible from a plugin today

When an approval is answered from outside, the Telegram card keeps its buttons. A later tap on it
resolves nothing and shows "expired". This plugin cannot edit the card, for two reasons:

1. **The plugin cannot learn the card's message id.** The Telegram adapter's `on_sent` callback
   keeps only a counter-to-session map and the request id. It drops the sent message
   (`plugins/platforms/telegram/adapter.py:3853-3857`). The message id goes back only to the turn
   runner, inside a closure (`gateway/run_turn_runner_approval_settle.py:27-60`). The id is not on
   the approval entry, in a hook payload, or behind any `ctx` method.
2. **The plugin has no supported way to edit another component's message.** `ctx.post_message` can
   edit only messages the plugin posted itself. `ctx.platform_actions` offers reactions and thread
   titles. `register_telegram_handler` receives the bot application but no card id.

The card is already edited in one case: the turn runner's settle hook edits it in place and drops
the buttons, but only when the wait timed out (`run_turn_runner_approval_settle.py:48-50`, edit at
`:103-114`).

This project makes no Hermes core changes, so the chat note is the record of an outside answer.
The stale buttons are harmless: a later tap resolves nothing and the card then shows "expired".


## Live check

The plugin was run in a real `hermes gateway run` in a throwaway container, with the real Telegram
adapter on Hermes's Bot API stand-in and its fake model. The herdr pane answered approvals (once,
session, always, deny) and clarify questions (answer, skip). Each answer produced exactly its note
in the Telegram chat. A Telegram tap produced no note. With the plugin disabled, `status` was absent
and the pane stayed read and reply only. Notes matched on the conversation's `session_id`: the hook
payload's `session_id` is the id the client attached to. The approval cards kept their buttons, as
described above.

## Tests

```sh
python3 -B -m unittest discover -s hermes-plugin/herdr-bridge/tests
```

The tests use fake hook payloads and a fake `ctx`. They need only the standard library.
