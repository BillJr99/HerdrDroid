# Run a command

You can run a shell command from HerdrDroid in three ways: from the card an agent's request puts in the chat, with a long press on a command, or by typing it.

## When an agent asks

A clear request gets a card, in Chat and Terminal view above the message box and in the Questions view under **Commands to run**. These count as requests:

- `! git status` on its own line, in a code block or in backticks
- "Please run `git status`", "Run this command:", "run it yourself:" or "Install with:", with the command in backticks or in a shell block

Examples, quoted text, reports of what already ran, command output and the contents of files get no card.

A command the agent only offers for some other time gets no card either (2.2.33). The app goes by the sentence that introduces the command: "To undo it, run this:", "Optional:", "If you want more detail, run", "Only if the install fails:" or "For example:". Other commands in the same message keep their cards, and a long press still offers all of them. When the wording leaves doubt, the card shows. A code block that is a `! command` gets a card whatever else the sentence above it says, unless that sentence offers it for some other time, forbids it, or shows it as output or as something that ran.

An agent often writes down what it is about to run ("then run `make image` on the export") and runs it itself. Such a note gets no card (2.2.33). A card needs a finished turn whose last message asks for the command: none opens while the agent still works, and none stays when a tool call follows the text. A plan the agent makes for itself ("Let me", "Let's", with no word to you) opens none either, unless it holds a `! command`. If an agent asks and then goes on working, it has to ask again at the end. A long press runs any command meanwhile.

The card shows the command, which pane asked, the folder, and where it will run. Long lines wrap. A tall command shows its first lines and **Show more lines**, and **Run** works once you have opened the rest. Several spaces in a row, or a tab, are shaded, so that text behind a gap does not go unnoticed. Web addresses, e-mail addresses and IP addresses are shown in full, with the host of a web address in bold. Nothing is bold when the app can't be sure which host the command reaches, such as after a backslash or a quote inside the address. **Run** runs it with one tap. **Copy** puts it on the clipboard. **Dismiss** removes the card without running anything. A command that deletes data, runs as root, or runs a script it downloads has one warning line.

The card stays until you run or dismiss it, or until the agent takes the request back or replaces it. It stays while the agent works and while a question is open. Messages that arrive by themselves, such as a line from another agent or the end of a background task, leave it alone. If a question is open when a new request arrives, the card waits for the question in Chat, so that nothing moves under your finger; the Questions view shows it at once.

While a card waits, the pane that asked also shows the same **Needs you** state as a question in the agent list and the drawer, not only in the Questions count. It clears when the card is run, dismissed, taken back, or the pane's agent session changes. A card belongs to one server, so it never marks a pane on another server.

A request you ran or dismissed does not come back, also after a restart. To remember it, the app stores a fingerprint of the request and not the command. When the agent asks for the same command again later, that is a new request with a new card. The command has to be in a code block or on a line of its own (2.2.33), or the message has to say "again". A sentence that only names it, such as "`! make` worked", opens none.

## With a long press

In Chat, long-press an agent's message or a code block. Each command in it has a **Run command** item that shows exactly what will run. The agent does not have to have asked for it. A longer command opens in the editor, where you scroll to its end before **Run** works. The menu belongs to the agent session it opened for. If the pane has another session when you tap, nothing runs and the menu says so. A command that waits for your approval has no **Run command** item.

In Terminal view, long-press a command, then tap **Run command** in the selection bar. The app takes your selection, or the whole command line when you selected only one word of it. A terminal wraps long lines, so the text always opens in the editor first. Check that it is whole, then tap **Run**.

## By typing it

Open the pane menu and choose **Run a command** beside **Send a secret**. Type or paste the command, including any line breaks. To use another agent on the same server, choose its pane before you tap **Run**. Pressing Enter in the editor adds a line. Only **Run** submits the command.

## Where the command runs

Claude Code, OpenCode, Codex, Grok, Antigravity and Muse run a single line in their own `!` shell mode. The app types it when the agent's input box is empty and no question is open. It types `!` first, waits until the box shows the shell mode with nothing else in it, and then types the command. If you type in the box meanwhile, or a `!` of your own stands there, the command waits and your text stays as it is. A message never goes behind a `!` either: it waits, and the chat's **Draft in the pane** card shows the `!` with **Clear draft**. Until then the command waits as a row in the app's queue. When the pane is ready, the app sends the command once. Long-press the row to send it immediately or to remove it. Look in the same pane for the result.

Claude Code can take a command while its background agents or shells run, so there it goes at once. During a turn it waits; **Send immediately** types it anyway, and Claude Code runs it after its current step.

For other agents, such as Pi and Oh My Pi, and for scripts that need line breaks, **Run** opens a new **Command** tab in the pane's folder. Nothing is typed into the agent's pane, so this also works while the agent is busy. The tab runs the script with `/bin/sh`. Shell aliases and settings from an interactive session might differ. Tap **View command tab** under the chat to read the output, and **Refresh** to read it again. The app waits until the new tab's shell has read its startup files. If the shell never gets ready, the command does not run and the new tab stays open, for you may be using it by then (2.2.33). **Run now in a new tab** on a card runs any command this way.

## After you tap Run

While Claude Code holds a command until its turn ends, the chat says "Waits for Claude to finish" with the command under the messages (2.2.33). It runs by itself, so there is nothing to tap. When Claude Code moves a long command to the background, the note under the command in the chat says so, with the task's ID. When that task ends, a second note says whether it finished, failed (with its exit code) or was stopped. The app takes this from Claude Code's own session log.

The card says **Running** at once, and it closes when the agent or the new tab has the command (2.2.33). A notice confirms it. Look in the chat or the tab for the result. The shell can still refuse the command, so check the output before trying again.

A command that can't go yet waits, and the card says **Queued** with the reason: the agent works, its input box holds text, or the app is not connected. It goes by itself, once. If the computer can't open a new tab, the app tries three times before the card says **Not run**. A second tap on **Run** never starts a second run.

**Dismiss** always closes the card. A command that still waits goes with it. One that was already on its way can't be called back, and the app says so.

| If the card stays | What to do |
|---|---|
| Not sent, or Not run | Nothing ran. The card gives the reason, and **Run** tries again. |
| May have run | The connection or the app stopped before the answer came. Check the chat or the new tab. Only another tap on **Run again** runs it again, with no second question. The long-press menu and the Run editor show the same warning. The card closes by itself when the chat shows that the command ran, or Claude Code's screen shows that it holds the command, also after the app restarted (2.2.33). |

## Limits

- The command that runs is the text you saw when your finger went down. If the card moves or the command changes before you lift it, nothing runs, and the app asks you to tap again.
- A card belongs to one server, one pane and one agent session. It never runs in another.
- A command longer than 4,000 characters is copy only. The same applies to characters you can't see or that look like something else: control characters, zero-width characters, characters that change the reading direction, and spaces other than the plain one. The app does not send such a command from the message box either. Letters that imitate others also make a command copy only, such as a Cyrillic "а" inside a Latin word, and so does a host name with any letter outside plain ASCII.
- The app hides only keys, tokens and passwords in a command, also inside a web address: `name:password@`, `token=`, `key=` and signature parameters. A long run of hex digits is hidden too, because many keys look like that; it shows only as a part of a path, behind `@`, or as a commit in a `git` command. Such a command is copy only: the card offers **Copy** and **Dismiss**, a long press in Chat does not offer it, and the editor a long press opens has **Copy** in place of **Run**. Copy includes the hidden text. A command you type in the editor yourself still runs. Alerts, the lock screen and the diagnostic log never show the command. Commands can remain in shell history.
- Messages, commands and menu actions for one agent go strictly in the order you asked for them. A command that waits holds the later ones of its agent.
- A command that has waited for an hour needs another tap: **Send immediately** on its row, or **Run** on its card.
- A queued command goes only while the app is open and unlocked. If the app closes first, the command comes back in the message box and does not run by itself.
- A tap that waits for a new tab is kept only while the app runs. After a restart the card asks again.
- A command from the editor or a long press does not wait for a connection when it needs a new tab. The app says so.
- Alerts for command requests omit the command and offer no Run action. The diagnostic log records the time, pane, destination type and outcome. It omits the command text.
