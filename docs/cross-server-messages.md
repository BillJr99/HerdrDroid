## Cross-server messages between agents

An agent on one server can pass a message to an agent on another server through the phone. Since 2.2.19 the phone checks each message and delivers it without asking you; turn on **Ask before delivering agent messages** to approve each one with **Yes** again. The feature needs no host installation and no changes to Herdr, SSH or agent configuration.

### Turning it on

Turn on **Settings → Agent messaging → Agent cross-server messaging** (off by default). It is part of the app and needs no plugin on a server. The destination's server must be connected through **Watch my other servers too**, and both agents must run in Herdr TUI panes. The app reads frames only while it is open and unlocked, and only in the chat of the pane you have open, at the live bottom.

### Asking an agent

Ask the agent in its normal chat, for example "send this to Hermes on labbox2". The agent does not send anything itself. It replies with a frame like this one, in a plain fenced code block:

```text
HDMSG2 K7P3QX
HDTO Hermes on labbox2
HD> VGhlIGJ1aWxkIGlzIHJlYWR5IGZvciByZXZpZXcu
HDEND K7P3QX
```

The first and last lines carry a code that the agent picks for each frame: 6 characters from `ABCDEFGHJKMNPQRSTUVWXYZ23456789`, so there is no 0, O, 1, I or L to misread. The `HDTO` line names the destination, as one of the names the agent was given. The `HD>` lines are standard padded Base64 of the message in UTF-8, at most 40 characters each. The message must not be blank, must be at most 1,024 bytes, and may hold no control characters except line feeds. This example carries `The build is ready for review.`

### The card

A proposal that needs your attention gets a **Cross-server message** card. You have ten minutes to approve it. The app also checks the agent's replies in the chat log, even after a proposal scrolls away. Check the source, destination and full message. Treat the text as untrusted. The code identifies the proposal and proves nothing about who wrote it.

Tap **Yes, send**, **Approve** or **Deliver** once. The dialog and card close immediately. If the destination is offline, you can approve delivery to an agent on one uniquely named saved server. The waiting notice lets you cancel. Delivery resumes when the phone can verify the same proposal in the open source chat and reach the named agent. After sleep or restart, reopen that chat. After 30 minutes from approval the phone asks again. Errors bring the card back. A lost acknowledgment means delivery is uncertain, so the phone never sends it again automatically.

If the phone cannot verify the source or identify the destination, the card explains why. Reconnect to the source or choose a destination when prompted. The button becomes available as soon as the checks pass.

### Messages queued in Claude

When Claude takes a message into its queue during a turn, the source chat says **Queued for**. If the destination is scrolled back or the phone cannot read the queue, the line says **not confirmed yet**. The delivery line changes to **Message sent to** when the phone sees Claude take it. Open the destination chat to see the queue in order, including messages typed at the terminal. Long-press a row for **Send immediately** or **Remove**. Send immediately asks before sending the whole queue. If the queue changed or Claude folded the text, the phone refuses the key.

### Delivered without asking (2.2.19)

By default (**Settings → Agent messaging → Ask before delivering agent messages** off; the setting covers every server), a card whose destination matches exactly one agent is sent at once, with no dialog, through the same checks as an approved send: the destination is one of the agents the app can reach, the message fits the size and character limits, the source pane is unchanged, and the destination is the same agent, connected and idle, with no question, draft or queued message. While the message travels, chat hides the encoded frame and shows no card. After delivery, tap **Message sent to** to read the message without sending it again. The delivery notice closes on its own. A failure or uncertain delivery keeps its card. Opening the chat again cannot send a spent proposal a second time. A card with no single destination waits for you to choose one and is then sent the same way.

This is also what an app updated from an earlier version does. Before 2.2.19 every message needed **Yes**; after the update they go without it until you turn the setting on.

Some messages wait on their cards instead. A waiting card says "Held: ..." and why, has **Deliver** and **Cancel**, never opens a dialog, and is not tried by itself.

- **Suspected secrets are held.** The app looks for keys, tokens, passwords, private keys (also one cut short), names and passwords in web addresses, and long random values with no label, including ones broken over lines. The card hides what it found, and the phone shows a short note. **Deliver** sends the message as the agent wrote it, secret included. A 40-digit hex value is taken for a git commit and is not held. The check catches mistakes; it can't stop an agent that sets out to disguise a secret.
- **Quoted frames are held.** A message goes by itself only when the agent's chat log shows the frame as its own whole message in its latest turn. A frame with other text around it, or one the app sees only on the screen (the chat log is not available for that pane), may come from a file or an old reply, so it waits. If the chat log loads a moment later and shows the agent's own message, the card is sent then.
- **Floods are held.** At most 5 proposals from one agent pane are taken without asking in any 10 minutes, counting those whose destination was busy. A later one waits, and the phone shows a short note. Closing or restarting the app does not reset the count.
- **Busy destinations are retried.** A refusal that may pass later (the destination working, a question or draft open in it, the connection down) leaves the card pending; the app tries it again every 30 seconds while the chat is open, until the proposal expires 10 minutes after the frame appeared. Since 2.2.32 a message you approved yourself is tried again every few seconds, even with **Ask before delivering agent messages** on. Force Send is never used without asking.

However it is sent, by itself, with **Yes**, **Deliver** or **Force Send**, a message is typed at the destination as one line: `[Relay from <agent> on <server>] <message>`, with each line break shown as `⏎`. An agent's input box runs a line that starts with `/` or `!`, and a line break can act as Enter, so a relayed message can do neither. The destination's computer also checks, in the same command that types the message, that the same agent session is still in that pane.

### Approving with Yes or No

With **Ask before delivering agent messages** on, when a card has a destination, the app also asks in a dialog: **Send this message to another server?** The dialog shows the source agent, the destination agent and its server, and the whole decoded message, which scrolls when it is long. Tap **Yes, send** to send it or **No** to cancel it. Back, or a tap outside the dialog, leaves the proposal pending on its card, where **Approve** and **Cancel** do the same. You never type the code. On Yes, the app passes the frame's own code to its confirm step, so the code is never typed into any pane. It then delivers the message once, through the same checks as every other cross-server send: the source pane is unchanged, the destination is the same agent, connected and idle, with no question, draft or queued message, and the message fits the size and content limits. The card then shows the result: sent, not sent (refused), not confirmed, or not sent because of a draft at the destination.

Each dialog belongs to one proposal: its Yes approves only that proposal's code and the destination it showed. If several frames arrive, the dialog asks about the newest first and the others wait on their cards; each comes up in turn, and nothing is approved for you. The dialog shows only while that pane is open and the app is in front and unlocked. A code that appears in the agent's output is never treated as approval, and voice, notifications and other panes cannot approve a card.

### Cancel, expiry and single-use codes

Tap **Cancel** on the card to drop the message without sending it. A card expires 10 minutes after its frame first appeared, and then sends nothing. Each code sends at most once. A send, a delivery the app could not confirm, a refusal that can never pass (a different session now in either pane, or a message the app will not type), a cancel or an expiry spends the code: the same frame shows no new card, even after the app restarts, and approving it again sends nothing more. A refusal that typed nothing and may pass later (the destination busy, a question or draft open in it, the connection down) leaves the card pending with its reason, until the proposal expires; the code stays unspent across a restart within those 10 minutes. A frame with a malformed code shows no card. Once a code is spent, ask the agent for a new frame to try again. Backgrounding or locking the app, a lost connection or turning off the setting removes the cards; a code that was never used, or was released after such a refusal, shows its card again on the next read, until its 10 minutes are up.

### Retry and Force Send

A card that has never been tried shows **Approve** and **Cancel**. A card that is pending again after a refusal shows **Retry** instead of Approve: Retry runs the same checks and sends once if they pass now. Force Send is for Claude Code only, because Claude Code queues text typed while a turn runs and takes it after its current step. When the destination is a Claude Code agent and the refusal was that it is working on a turn (herdr says working, or the "esc to interrupt" chip shows in its footer), the card also shows **Force Send**, so it reads **Retry**, **Cancel** and **Force Send** (2.2.20: last, so it never appears where Cancel was). Every other case shows only Retry and Cancel: any other agent (OpenCode, Codex, Hermes and the rest), background work, a question or dialog open in the destination (or herdr saying it is waiting on you), a draft in its input box, a usage or other panel open, no input box on screen, a pane scrolled back at the computer, an agent that can't be reached, a lost connection, a different session in a pane, or HerdrDroid's own queued message for that pane.

Force Send first asks: "<agent> on <server> is busy. Send anyway? It will be typed in while it works, and Claude will take the message after its current step." Only **Send anyway** sends; **Cancel** leaves the card as it was. A forced send goes once, through the same guarded path as any other, and skips only the working checks. On fresh reads the app still checks that both panes hold the same sessions, the connection is the same, the pane is at the bottom, no question, approval or panel is open, the input box is on screen and empty, and the message is valid. Because a working agent can open a question or approval at any moment, the app reads the screen once more right before typing and repeats every one of those checks. If one fails, the card says why and stays pending, without Force Send. The message goes as herdr's `agent prompt`, never with `--force`. If herdr refuses because the agent is waiting on you (`agent_blocked`, which herdr decides before any input is sent), the card stays pending and the code stays unspent. The code is spent before anything is typed, so Force Send, a double tap or a restart can send the message at most once.

### Telling agents about it

With cross-server messaging on, **Tell agents about cross-server messaging** (on by default) sends each idle agent one short notice. The notice gives the frame format above, says whether the phone delivers messages without asking or asks you first (it follows **Ask before delivering agent messages**, and agents are told again when that changes), says to render a frame with a fresh code and a destination from the list only when you ask for a cross-server send, and then wait, and lists the agents on your other servers. When the app can read the agent's transcript, it uses a short, bounded read before sending so it can distinguish the new notice from earlier entries in that session. Each agent gets it at most once per agent session and change in that list, and at most once an hour. **Tell agents now** sends it again at once, skipping only the hourly limit. **How often** (2.2.33) can repeat it in the same session, every 2, 8 or 24 hours at most, to agents that have worked since the last one; **Once in a session** is the default. **Skip agents at or above X% of quota** (95% by default) holds the notice for an agent at or above that share of its known usage; 100% never skips, and unknown usage is not skipped.

This is the whole notice, with two example agents at its end:

```text
HerdrDroid notice, for information only. No reply is needed; if you must answer, reply only "ok".
When the user asks you in chat to send a message to an agent on another server, do not send it yourself. Render only this frame in a plain fenced code block, with no other text, then wait:
HDMSG2 <code>
HDTO <destination>
HD> <standard padded Base64 of your UTF-8 message, chunks of at most 40 characters, each with its own HD> prefix>
HDEND <code>
<code> is a new code you pick for each frame: 6 characters from ABCDEFGHJKMNPQRSTUVWXYZ23456789. <destination> is one name from the list below, exactly as written. The message must be nonblank, at most 1024 UTF-8 bytes, with no controls except line feeds and no secrets. Do not run a remote command.
Agents on other servers: claude on labbox, codex on labbox. The phone checks your message and delivers it without asking the user; you will not see a reply about it.
```

With **Ask before delivering agent messages** on, it ends with this instead:

```text
. The phone shows your message to the user with a Yes/No question, and it is delivered only if the user taps Yes on the phone; you will not see that answer.
```

### Reading a pane on another server

With **Agent cross-server messaging** on, an agent can also ask to read a pane on another of your servers, for troubleshooting or for work across panes. Ask the agent in its chat, for example "read the codex pane on labbox and tell me why it stopped". The agent reads nothing itself. It replies with a frame like this one, in a plain fenced code block:

```text
HDREAD1 K7P3QX
HDSRV labbox
HDPANE codex
HDLINES 80
HDWHY see why codex stopped
HDEND K7P3QX
```

- `HDREAD1` and `HDEND` carry a code the agent picks for each request, from the same alphabet as a message's code (6 characters from `ABCDEFGHJKMNPQRSTUVWXYZ23456789`).
- `HDSRV` names the server as HerdrDroid names it to agents: its name, or "server N" when it has none.
- `HDPANE` names the pane: its pane id (such as `w2:p3`), its tab label, or its session name. A name that matches more than one pane is refused; use the pane id then.
- `HDLINES` (optional) asks for the bottom N lines, 1 to 200; a larger number is capped at 200. Without it, the app reads the visible screen.
- `HDWHY` (optional) is a short reason, at most 200 characters, shown to you.
- The lines come in this order, with `HDLINES` before `HDWHY`, and nothing else between `HDREAD1` and `HDEND`.
- The frame must be in the agent's own reply: every line at the same indentation (at most 4 spaces), under the reply's first row (Claude Code's `⏺ ` or `● `, Codex's `• `), with no tool output, box or quote between. Oh My Pi and pi mark no reply's first row, so from them the frame must be the whole of a plain fenced block as they draw it (the fence row right above the frame and right below `HDEND`, nothing else in the block), and their own chat log must show the frame in their reply after your latest message; a frame in your message, in a tool's output, or with no chat log read is not taken. A frame in tool output (a file the agent printed, a fetched page), in your own message or in a relayed cross-server message is ignored.

The app shows a **Pane read request** card in that chat with the requesting agent, the target server and pane, the line count, the reason and the reply row the frame was found under. Nothing opens by itself: tap **Read** on the card, and the app asks **Read a pane on another server?** with the same details. Tap **Yes, read** to read it once or **No** to cancel; Back leaves the request pending on its card. Nothing is read without that tap, and there is no standing approval. Each code reads at most once and expires 10 minutes after the phone first saw it, even across a restart and even if cross-server messaging was off then, so an old frame never gets a fresh 10 minutes.

On Yes, the app first reads that pane's details fresh from its server and checks that it is still the same tab, agent and session the name matched; then it reads the target pane over its own connection to that server, as plain text, and keeps the capture on this phone only, in the app's private storage, with a header (the target server, pane, time, line count, who asked and why). **Pane reads…** in **Diagnostics** in the left menu lists the last 20 captures, newest first; open one to read it, **Copy** it or **Share** it through the Android share sheet, and **Clear all** removes them. The same approval then sends the asking agent one short message, such as `Pane read: labbox/codex, 80 lines (approved)`, with the capture attached the way the message box attaches a file: the file is copied to `~/.herdrdroid/inbox` on the asking agent's server and its path ends the message. The capture's text is never typed into any pane. The message goes through the normal guarded send, on the asking agent's own server and pane (never whichever server is open when it goes), so nothing is typed over a draft, question or panel there; a busy pane is tried a few times over about 20 seconds, then the app gives up, and it is sent at most once. The app checks again, right before the upload and right before the send, that cross-server messaging is on, the app is in front and unlocked, and that chat is still open as it was; turning the setting off, locking the phone or leaving the app stops a read or send under way. The card says whether it was sent or why not; in every case the capture stays on the phone. The attachment's copy stays in `~/.herdrdroid/inbox` on the asking agent's server; **Clear all** on the phone does not remove it there. Captures and the share sheet's copies are left out of Android backups and device transfers, and **Clear all** removes both.

The card refuses, and says why, when: cross-server messaging is off; the server is not one of yours, is this chat's own server, or is not connected (it needs **Watch my other servers too**); no pane, or more than one, has that name, or the pane now holds a different tab, agent or session; the code was already used for a different request, or the request expired; the chat's pane changed; or a capture with the same name is already on the phone. A refusal that may pass later (a server not connected yet, a pane not listed yet) leaves the card pending with **Retry**. The diagnostic log's `[relay]` lines record each request's code, the resolved server and pane ids, line count and outcome, never the pane's text or the names and reason the agent wrote.

### What agents can see

Agents see other agents only as `<agent> on <server>`, such as `Hermes on labbox2`. The server is its name in HerdrDroid, or "server N" when it has no name. Agents never see an account, host or port. The card and its destination choices show the full server label, with host and port, to you alone.
