# Refusal registry

Every user-facing refusal message in the app (`Not sent ...`, `Not cleared ...`, `Not answered ...`, `Not stopped ...`, `Not submitted ...`) is listed here with its class and reason. `tools/refusal-registry/check_refusals.py` fails CI when the code has a refusal this table does not list, when a row has no class or reason, or when a row's message is gone from the code.

Policy (2.2.15, Bill 2026-12-04: "Really make 2.2.15 robust against these silly refusals I hate them"; see `app/src/main/java/com/billmongan/herdrdroid/herdr/RefusalPolicy.kt`):

- **A-guard**: a real safety guard only: (1) it would type over text the user is typing at the computer, (2) the pane holds a different agent, seen on two reads, (3) it would answer a different approval than the one shown, (4) an explicit setting; plus the user's own input being invalid, the target being gone, and errors after a write began. Where it applies, the user sees what was read and gets Send anyway or Show terminal.
- **B-soft**: the message shows, but the action is not dropped: re-read and went, queued with a visible status, Resend, or Send anyway.
- **B-open**: a heuristic refusal not converted yet. Allowed only with the card that owns its fix.
- **Withheld, not refused** (final review round 2): a card leaves out an approve option it cannot bind to one request, and says why on the card, with no refusal message. A regular Hermes approval whose command is cut ("… (choose Show full command)") offers only Deny and Show full command, since its hidden part is in no screen row and the panel has no request id: two commands with the same visible start would share a stale Allow once. Show full command expands the panel, and the whole command gets its usual card. A Hermes Telegram approval whose command row wraps at the pane's edge offers only Deny (the read trims the spaces at the cut), and names `/approve N once` for Terminal or Telegram.

| Message | Class | Reason |
|---|---|---|
| `Not answered` | B-soft | Not a refusal: Claude Code's own label for a step left unanswered on its review screen (2.2.19). The app reads it there and shows it in the chat history under that step; nothing is held or dropped, and Submit answers still goes. |
| `Not answered.` | B-open | Hermes gateway answer that did not land. Owned by hd2215-hermes-approval (approve button did nothing). |
| `Not cleared: a command or suggestion list shows in {}'s input box. Nothing was typed. Close it at the computer first.` | A-guard | Guard 3: Backspace with a command or suggestion list open acts on the list, not the draft. The draft card keeps Show terminal. |
| `Not sent by voice: approve the update on its card.` | A-guard | Guard 4: an update quits and restarts the agent; Bill's rule is that it is approved on its card, never by voice. The card is the way forward. |
| `Not sent by voice: it approves from now on. Use the card.` | A-guard | Guard 3: an approve-from-now-on answer changes the agent's permissions; voice cannot show the row, so the card answers it. |
| `Not sent from here` | A-guard | Title of the dialog for guard 3 answers (approve-everything rows the app cannot verify); the dialog offers the terminal. |
| `Not sent to the agent: {}. The capture stays on this phone in Pane reads.` | A-guard | A-error: the upload of a pane capture failed; the capture is kept on the phone, nothing is lost. |
| `Not sent to {}: {} before its input line was clear.` | B-soft | Auto-recover waited for a clear input line; the row keeps Resend, which sends it anyway. |
| `Not sent to {}: {} opens {}.` | A-guard | Guard 3: a slash command typed into another agent's chat would open that agent's own panel; the user is told which, nothing is lost (message stays in its row). |
| `Not sent to {}: {} waited ` | B-soft | A usage command waited the bounded 10 minutes (no-refusals lane) and keeps Resend. |
| `Not sent to {}: {}, for {} minutes. Tap Resend to send it anyway.` | B-soft | Auto-recover tried for its window and keeps Resend, which sends it anyway. |
| `Not sent to {} yet: {}. Nothing was typed. It will be tried again automatically until the proposal expires.` | B-soft | Cross-server proposal delivered without asking (2.2.19): a passing refusal (the destination busy) is tried again every 30 seconds until the proposal expires; the card keeps Retry and Cancel. |
| `Not sent to {}: {}. Nothing was typed. ` | B-soft | Cross-server proposal: Retry, and Force Send where the agent queues typed text; the proposal stays pending. |
| `Not sent to {}: {}. Nothing was typed. This proposal can't be sent; ask the agent for a new one.` | A-guard | Cross-server proposal whose target cannot take it (expired or bound to another pane); the agent is asked for a new one. |
| `Not sent to {}: {}. Tap Resend to try again.` | B-soft | Send failed before any key; the row keeps Resend. |
| `Not sent to {}.` | B-soft | Coordinator send was refused before anything was typed. The draft stays on screen so it can be sent again. |
| `Not sent yet: {}` | B-soft | Chat held note explaining why the oldest waiting (never typed) send is queued; the message is retained until delivery can proceed or the user removes it (force send is available only when the send guards allow it). |
| `Not sent yet: the pasted text couldn't be put on the computer whole ({}). Long-press for Send now to try again.` | B-soft | Paste failed; the message is queued with Send now on a long-press. |
| `Not sent.` | B-open | Bare refusal text of PromptRelay/Hermes gateway enums; the Hermes gateway part is owned by hd2215-hermes-approval, relay by hd2215-refusal-audit. |
| `Not sent. Choose one of the listed answers, or type one line for Other.` | A-guard | Guard 3: a Codex queued question takes only a listed row, Other with one line of text, or Skip; anything else would type into a dialog the card did not show. |
| `Not sent. Choose one of the permission buttons instead.` | A-guard | Guard 3: OpenCode's permission prompt requires a visible choice button and focus guard; unbound text+Enter could activate the focused permission (including Allow once). |
| `Not sent. Codex's picker did not show this same question and row. Check the terminal.` | A-guard | Guard 3: shift+Left opened a picker whose question, options or cursor row is not the card's; no further key is sent (the picker may still be open in the terminal). |
| `Not sent. The typed answer did not show on Codex's Other row. Check the terminal.` | A-guard | Guard 3: Enter on Codex's picker submits whichever row holds the cursor, so it goes only once a fresh read shows the typed text on the Other row. |
| `Not sent. Another agent or session is in this pane now.` | B-open | Card answer: another occupant per the computer's own check. Occupant rules owned by hd2215-background-occupant. |
| `Not sent. HerdrDroid is locked; unlock it and answer again.` | A-guard | Guard 4: the app is locked (Bill's lock setting), so no pane is read or written; a tap that reaches the answer path says so instead of "the question changed" (2.2.18, hd2218-question-card-respond). |
| `Not sent. The question is no longer on the screen; it may have been answered in the terminal.` | A-guard | The last check found no question in the pane. The app refreshes the card (2.2.18, hd2218-question-card-respond). |
| `Not sent. The question could not be verified. Wait for the card to refresh and try again.` | A-guard | The app needs a verified live question before sending an answer. Wait for the card's next refresh before tapping again. |
| `Not sent. The question on screen is different now. Choose an answer on the current card.` | A-guard | Guard 3 could not match the original card. Check the refreshed question before answering again (2.2.18, hd2218-question-card-respond). |
| `Not sent. Check that the destination is still connected and idle, with no question, draft, or queued message.` | B-open | Cross-pane relay refused on an idle/draft heuristic; to convert to queue or Send anyway in hd2215-refusal-audit follow-up. |
| `Not sent. Choose Other to type an answer.` | A-guard | A-input: Other must be chosen before typing an answer; the card shows the row. |
| `Not sent. Choose Type your answer and enter one line.` | A-guard | A-input: a typed answer needs its row and one line of text. |
| `Not sent. Choose Type your answer to type an answer.` | A-guard | A-input: Type your answer must be chosen before typing. |
| `Not sent. Choose an option for this question; Grok sends every answer when a typed answer is entered, so type yours on the last question.` | A-guard | Guard 3: Grok submits every answer on a typed answer, so a typed answer on an earlier question would answer the later ones too. |
| `Not sent. Choose the field or Skip to type.` | A-guard | A-input: the field or Skip must be chosen first. |
| `Not sent. I could not verify {} on its Fleet connection.` | A-guard | Guard 2: a Fleet voice target whose identity cannot be verified could be another agent; spoken back, the user can open it. |
| `Not sent. No server is open.` | A-guard | A-gone: no server is open. |
| `Not sent. Nothing was changed; check the current card before answering.` | B-open | Typed-answer field read mismatch after a clear; owned by hd2215-cards-all. |
| `Not sent. Open Chat to choose an answer.` | A-guard | A-input (voice): the answer must be chosen on the card. |
| `Not sent. Open the agent's chat and check that it is idle with no question, draft at the computer, or queued message.` | B-soft | Voice: now queued (VOICE_QUEUED) when the pane is on the open server; this text is only the fallback for another server. |
| `Not sent. This question has options: tap one instead.` | A-guard | Guard 3: typed text would go into the agent's dialog as raw keystrokes and can pick a row the card did not name; the card's option rows are the way forward (2.2.17). |
| `Not sent. Other already holds text: clear it in the terminal first.` | A-guard | Guard 1: Other already holds text the user typed at the computer. |
| `Not sent. Reconnect and check the question before trying again.` | A-guard | A-gone: no connection at the tap; nothing can be checked or sent. |
| `Not sent. Refresh the question before trying again.` | B-open | Card answer after a reconnect during the lane wait: the card target is bound to the old connection, so it needs a re-read of the card; owned by hd2215-cards-all. |
| `Not sent. Text is already typed in the agent's input box at the computer. Its chat shows the draft with Send draft and Clear draft.` | B-soft | Voice draft: now queued; the queue still holds for the draft (guard 1) and the chat shows Send draft / Clear draft. |
| `Not sent. Text is already typed in the destination's input box at the computer. Open that agent's chat to send or clear the draft, then try again.` | B-open | Cross-pane relay into a pane with a draft; guard 1 needs two reads and Send anyway. Follow-up on hd2215-refusal-audit. |
| `Not sent. The Hermes question or its connection is no longer current.` | B-open | Hermes gateway prompt no longer current; owned by hd2215-hermes-approval. |
| `Not sent. The SSH connection changed.` | B-soft | Voice on a changed connection: now queued; fallback text for another server only. |
| `Not sent. The agent shows only part of this command: wait for the full command or open Terminal.` | A-guard | Guard 3: the command is shown only in part, so the approval could be for another command; verified clipped Grok cards auto-expand without an extra expand button, and Terminal is offered. |
| `Not sent. The answer field already holds text: clear it in the terminal first.` | A-guard | Guard 1: the answer field already holds text typed at the computer. |
| `Not sent. The answer field may have changed; check the current card before answering.` | B-open | Typed-answer field may have changed (read mismatch); owned by hd2215-cards-all. |
| `Not sent. The check on the computer failed.` | B-open | Card check on the computer failed (B); owned by hd2215-cards-all. |
| `Not sent. The field holds other text now, so it was left as it is; check the current card.` | A-guard | Guard 1: the field holds other text typed at the computer; left as it is. |
| `Not sent. The previous answer is unchanged.` | A-guard | A-error: the answer was not changed; nothing was sent. |
| `Not sent. The previous answer was put back unchanged.` | A-guard | A-error: the previous answer was restored; nothing was sent. |
| `Not sent. The question belongs to another pane.` | A-guard | Guard 3: the question belongs to another pane than the card. |
| `Not sent. This answer needs a screen check the computer can't do here; answer in the terminal.` | A-guard | Guard 3: the computer cannot run the screen check this answer needs; the terminal is offered. |
| `Not sent. This pane is closing.` | A-guard | A-gone: the pane is closing. |
| `Not sent. This question is already answered.` | A-guard | Guard 3: the question is already answered; a second answer would go to the next prompt. |
| `Not sent. This server doesn't report which session is in the pane, so a voice message can't be checked against the one read back.` | B-soft | Voice with no session id: now queued; fallback text for another server only. |
| `Not sent. Type one line of text.` | A-guard | A-input: the answer must be one line of text. |
| `Not sent. Type your answer for this choice.` | A-guard | A-input: this choice needs a typed answer. |
| `Not sent. Use the Type to deny and steer row to type into this approval.` | A-guard | Guard 3: typing into an approval goes through its steer row. |
| `Not sent. Voice control stopped or the pane closed.` | A-guard | A-gone: voice control stopped or the pane closed. |
| `Not sent: Claude no longer shows queued messages behind a running turn.` | B-open | Claude Send now queued-offer flow; owned by hd2215-background-occupant. |
| `Not sent: Claude now runs a different command than the one you picked. Nothing was sent.` | B-open | Claude Send now queued-offer flow; owned by hd2215-background-occupant. |
| `Not sent: Claude's queued messages changed since you were asked. Nothing was sent.` | B-open | Claude Send now queued-offer flow; owned by hd2215-background-occupant. |
| `Not sent: Claude's queued messages couldn't be read whole.` | B-open | Claude Send now queued-offer flow; owned by hd2215-background-occupant. |
| `Not sent: Claude's screen changed (a different or second task, text in the input box, or a dialog).` | B-open | Claude Background flow; owned by hd2215-background-occupant. |
| `Not sent: Claude's screen changed (its queued messages, a task, text in the input box, or a dialog).` | B-open | Claude Send now queued-offer flow; owned by hd2215-background-occupant. |
| `Not sent: Enter could pick a highlighted command or suggestion instead, or {} isn't idle. Nothing was typed.` | A-guard | Guard 3: Enter with a highlighted command or suggestion would pick it instead of sending the draft; the draft card offers the terminal. |
| `Not sent: Hermes has not confirmed that session yet.` | B-open | Hermes session not yet confirmed; the draft is kept. To convert (re-read, then go) in hd2215-refusal-audit follow-up. |
| `Not sent: another action on this pane is still running. Check the pane.` | B-open | Claude Background lane busy; owned by hd2215-background-occupant. |
| `Not sent: another agent or session is in that pane now. Your message is back in the message box.` | B-open | Queued behind a question, another occupant; owned by hd2215-background-occupant. |
| `Not sent: the app couldn't confirm that question is still open. Your reply is in the message box.` | A-guard | Guard 3: a reply to a question asked in a message (2.2.19) goes out only while a fresh read shows that same question and its choices; otherwise "Yes" could answer something else. The reply is kept in that agent's message box, one tap from being sent. |
| `Not sent: the pasted text couldn't be put on the computer whole ({}). It is back in the message box.` | B-soft | The file for a long reply to a question (2.2.19) could not be written, and the queue cannot check the question again. The whole text is back in the message box to send again. |
| `Not sent: another agent or session is in that pane now. Send it to the new one, or keep your draft.` | B-soft | Guard 2 for a typed answer draft: the draft is kept, and the chat offers Send anyway (one tap, to the agent now in the pane) or Keep draft. |
| `Not sent: not connected.` | A-guard | A-gone: not connected at the tap; the queued message stays queued. |
| `Not sent: not connected. The message stays here until the link is back.` | A-guard | Force send immediately on a held message with no connection (2.2.19). Nothing can reach the pane; the held row stays, and goes when the link is back. |
| `Not sent: {} takes no input while it works. The message stays here.` | A-guard | Force send immediately on a held message while an agent that reads no input mid-turn works (2.2.19). Typing would be lost; the held row stays and goes when the pane is idle. |
| `Not sent: the pane has another agent now. The message stays here.` | A-guard | Force send immediately after the pane's occupant changed (2.2.19). The message was meant for another agent; it stays held. |
| `Not sent: HerdrDroid is locked. The message stays here.` | A-guard | Guard 4: the app locked (the lock setting) while Send immediately or Force send immediately was reading the pane (2.2.19). Nothing is typed behind the lock; the message stays and can be sent after unlocking. |
| `Not sent: Claude's log couldn't be read to check for this message. The message stays here.` | A-guard | Send immediately on a greyed Claude message when the log read made at the tap failed (2.2.19). Claude may already have the message, so sending it again could type it twice; it stays, and the next tap reads the log again. |
| `Not sent: answer {}'s question first. The message stays here.` | A-guard | Force send immediately when a read made at the tap still shows a question or dialog (2.2.19). Typing would answer it; the held row stays. A stale blocked status alone no longer refuses. |
| `Not sent: {} can't take it just now (not connected, working, or a question is open). The message stays here.` | A-guard | Resend on an unconfirmed message when the pane can't take input (2.2.19: the button is no longer greyed, so the refusal says why). The row keeps Resend. |
| `Not sent: Claude's screen couldn't be read. The message stays in its queue.` | A-guard | Send immediately on a greyed Claude message when the read made at the tap failed (2.2.19). Without a screen the send-now key can't be checked; the message stays in Claude's own queue. |
| `Not sent: that pane isn't open on the computer just now.` | A-guard | A-gone: the pane is not in the computer's list; the message stays in its row. |
| `Not sent: the app can't select this row with keys. It switches the agent to approve everything; use the terminal if you really mean to.` | A-guard | Guard 3: the row switches the agent to approve everything and the app cannot select it with keys. |
| `Not sent: the app can't tell which keys pick this option. Use the terminal.` | A-guard | Guard 3: the app cannot tell which keys pick the option, so they could pick another. |
| `Not sent: the check on the computer failed.` | B-open | Claude Background check failed; owned by hd2215-background-occupant. |
| `Not sent: the connection changed since you were asked. Nothing was sent.` | B-open | Claude Send now flow; owned by hd2215-background-occupant. |
| `Not sent: the connection changed while this was shown. Tap the action again.` | A-guard | A-gone: a Send anyway choice is bound to its server, connection and the app lock; after a switch, lock or reconnect it never acts on what may be another pane, and the toast says so instead of a dead button. Tapping the action again re-reads and asks afresh. |
| `Not sent: a newer request replaced this one. Check the dialog now shown.` | A-guard | Guard 3: a Send anyway or Show terminal button acts only on the request its dialog drew; when a newer request replaced it before the dialog redrew, the tap does nothing to the newer one (which could be another pane) and the newer dialog stays up for its own choice. |
| `Not sent: the pane cut this option's label off, so it could be the one that approves everything. Widen the pane, or use the terminal.` | A-guard | Guard 3: a cut-off label could be the approve-everything row. |
| `Not sent: the pane occupant changed. No key went to its new occupant.` | B-open | Claude Background occupant; owned by hd2215-background-occupant. |
| `Not sent: the send was cancelled before it reached the computer.` | A-guard | A-error: the send was cancelled (pane closing or app locked) before it reached the computer. |
| `Not sent: the view changed. Try again.` | B-open | Claude Background flow; owned by hd2215-background-occupant. |
| `Not sent: this pane is closing.` | B-open | Claude Background flow, pane closing; owned by hd2215-background-occupant. |
| `Not sent: {}` | B-open | Claude Background flow error text; owned by hd2215-background-occupant. |
| `Not sent: {} Still queued.` | B-soft | Queued message: still queued with its note; Send now stays. |
| `Not sent: {} has a question open. Answer it first.` | B-open | Claude Background / Send now with a question open; owned by hd2215-background-occupant. |
| `Not sent: {}'s screen couldn't be read.` | B-open | Claude Background screen unreadable; owned by hd2215-background-occupant. |
| `Not sent: {}.` | B-open | Claude Send now offer refused; owned by hd2215-background-occupant. |
| `Not sent: {}. Still queued.` | B-soft | Queued message: still queued with its note; Send now stays. |
| `Not stopped: the app locked or the server changed before it went.` | A-guard | Guard 4 / A-gone: the app locked (Bill's lock setting) or the server changed during the read. |
| `Not stopped: the connection changed. Tap Stop again.` | B-soft | Stop: a changed connection is now retried once by itself; this text only when the retry also met a new connection. |
| `Not stopped: {} isn't connected just now.` | A-guard | A-gone: no connection at the tap; Stop is never kept for after a reconnect (2.2.7). |
| `Not submitted. The typed text could not be read back in the answer field, so Enter was not pressed; check the terminal.` | A-guard | Guard 1 / 3: the typed text could not be read back, so Enter could submit something else; check the terminal. |
| `{}: the draft changed at the computer. Nothing was typed. Check the new text and try again.` | B-open | Draft changed at the computer (draft race, vibe); owned by hd2215-background-occupant. |
| `{}: {} isn't ready (a question, a scrolled-back screen, another send, or a screen that couldn't be read). Nothing was typed.` | B-soft | Send draft / Clear draft: read again once, then a dialog with what was read and Show terminal (a bare Enter could pick a question's row, so no Send anyway). |
| `Not sent to {}: another agent is in the pane` | A-guard | Guard 2: title of the Background / Ctrl+Enter dialog when two reads ([bindKey]) show another agent; it lists both readings and offers Show terminal (a key to another agent is never sent blind). |
| `Not sent: another agent is in this pane now. No key went to it.` | A-guard | Guard 2: Background / Ctrl+Enter key, another agent seen on two fresh reads (KeyOccupant.bindKey, the same rule as RefusalPolicy.harnessChanged); the dialog shows both readings and Show terminal. A new folder, session, tab or terminal of the same agent is not a change. |
| `Not sent: the pane couldn't be read just now. Try again.` | B-soft | Background / Ctrl+Enter: three reads failed and the pane is still in the computer's list; the dialog offers Show terminal, plus Try again (the whole checked action again, never a bare key) for Claude's Background and Send now; a queued message stays queued. |
| `Not sent: {} couldn't be read` | B-soft | Title of the dialog for the unread key case above: Try again and Show terminal. |
| `Not sent: the pane is scrolled back at the computer. Scroll it to the bottom and try again.` | A-guard | Guard 1: a pane scrolled back at the computer means someone is reading it there, and the key's screen check cannot see the live bottom; read three times first, then the dialog offers Show terminal. No longer said as "couldn't be read" in the Background flow (Outcome.SCROLLED). |
| `Not sent: {} is scrolled back at the computer` | A-guard | Title of the dialog for the scrolled key case above, with Show terminal. |
| `Not sent: open {}'s chat to run it there.` | A-guard | A-input: a `!` command card runs only from the open chat or Questions view of its pane, so the guarded write can check the occupant; the card stays. |
| `Not sent: the app is still sending to this pane. Try again in a moment.` | B-soft | Run a command and the `!` card share this check when another guarded write to the pane is in flight; the card stays with Approve. |
| `Not sent: the pane could not be checked, or a message to it is still waiting in the app. Nothing was typed.` | B-soft | `!` command card: the fresh read failed or a queued message comes first; the card stays with Approve. |
| `Not sent: this pane is on another server. Open it there.` | A-guard | A-gone: the `!` card belongs to another server; it never types into a pane on the current one. |
| `Not sent: {} is working or showing a question. Tap Approve again once it is idle.` | A-guard | Guard 3: a `!` command typed while the agent shows a question could answer it; the card stays with Approve. |
| `Not sent: {} did not show its shell mode after the ! key, so the command was not typed. Clear any ! left in its input box in Terminal, then try again.` | A-guard | A-error after a write began (2.2.19, hd2219-run-as-command): Execute types `!` alone and types the command only once a fresh read shows the agent's shell mode; otherwise the command could reach the model as a message. The `!` may be left in the box, so the message says where to clear it. |
| `Not sent: {}'s input box has text in it. Send or clear that first, then tap Approve again.` | A-guard | Guard 1: the agent's input box holds text typed at the computer; the card stays, and the chat offers Send draft / Clear draft. |
| `Not sent: Claude Code is showing a helper's view, not the main session; switch it back to main in Terminal first.` | A-guard | Guard 1: Claude Code is focused on a subagent helper's view, so a `!` command would queue to the helper rather than the main session; switch back to main in Terminal first. |
| `{}: the draft changed at the computer ({}). Nothing was typed. Check the new text and try again.` | A-guard | Guard 1: other words are in the input box than the draft shown (compared by words, so a rewrap is not a change); the note says what changed and the chat shows the new draft (no re-read: the words really differ; Send draft on the new card sends them). |
| `{}: the draft is unchanged, but the computer's last check of {}'s input box didn't pass (the screen moved, or it couldn't be checked there). Nothing was typed. Try again; if this repeats, use the terminal view.` | B-soft | Draft reads the same but the computer's input-box check (DRAFT_REGION_CHECK) did not pass; re-read once, then Show terminal; the draft card stays with Send draft. |
| `Not sent: {}'s model command takes no typed name, or that isn't a model name.` | A-guard | A-input: the agent's model command does not take a typed name, or the entered name failed ModelSwitch.freeTextCommand validation; pick a valid model name or use Terminal. |
| `Not sent: that isn't a model name.` | A-guard | A-input: the OpenCode model choice failed ModelSwitch.guidedQuery validation; pick a listed model or use Terminal. |
| `Not sent: OpenCode's screen could not be read, so the model list's state is unknown. Nothing was selected.` | A-guard | Guard 3: OpenCode's terminal frame could not be read before typing, so typing could land outside the model list; check the pane in Terminal. |
| `Not sent: OpenCode's model list is not open any more.` | A-guard | Guard 3: OpenCode's model list closed before the search was typed, so typing would go to the prompt instead; reopen /models or use Terminal. |
