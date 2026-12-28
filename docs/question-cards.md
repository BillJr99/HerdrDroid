# Question cards: coverage

Every question or approval prompt the supported agents can show, as HerdrDroid reads it (1.4.9, with rows marked 2.2.7 added since). Each row is a screen in the screen library (`app/src/test/resources/screens/<agent>/`), checked on every build by `ScreenLibraryTest` (the options) and `CardCoverageTest` (keys, cautions, refusals). "Captured" screens were read from a live pane; "from the program" screens were built from the exact strings in the agent's own program, with demo content, where there is no live capture yet. Later captures of the same dialogs in other states (a moved highlight, a second question, a newer agent version) are in the library too but are not listed again here; the README's table counts every card screen, those included.

For every card: the options are read in screen order; the highlighted one is the one Enter picks; an option that grants standing permission carries a caution; a refusal ("No", "Deny", "Reject", "Never allow", a deny or block rule) never does; an option marked "(esc)", or a refusal where Esc rejects, sends Esc. A card counts only at the bottom of the screen with nothing of the agent's own after it, so an answered card left in the scrollback is not shown again (1.4.9), and a card answered from the phone is not answered twice (1.4.8).

Claude's question tabs bound the AskUserQuestion card: options are read only below that bar, and conversation after its footer makes it an old card. An echoed numbered message alone supplies no choices. If the dialog is visible but its selected option cannot be read, the app shows the screen fallback instead of borrowing a list from the conversation. The session-log reader takes options from each tool call's JSON and matches results by call id; user-message text is not parsed as options.

Claude Code 2.1.329 (2.1.1): Left on an empty composer ("← for agents") moves Claude's session to the background, and the terminal then shows its sessions list ("Needs input", "1 awaiting input") instead of the session. A question asked then has no dialog on screen, so Chat showed it from the session log with no card and the terminal did not show it. The app now reads that list as its own card: it says the session is in the background, offers **Return to the session (Esc)** (the list's own hint: "esc returns to it"), sends nothing until tapped, and keeps the open question in Chat. Once the session is back, its dialog becomes the usual card. While the list is open, messages wait instead of being typed into it, where they would start a new session. If Claude holds a question back behind a draft ("Claude has a question for you. It shows once you send or clear what you're typing."), the draft card says so. The 2.1.329 dialogs and the sessions list are captured under `app/src/test/resources/screens/claude/captured-2.1.329/`, rendered against a mock API with neutral text; the draft cue is taken from the 2.1.329 program, not yet captured.

When Claude displays a checkbox question's **Next** or **Submit** button, Chat shows it as a separate row after the checkboxes. Tapping a checkbox only toggles it. Tapping **Next** or **Submit** moves to that terminal button and presses Enter; if Claude opens a review, **Submit answers** there takes a separate tap. Chat does not infer a button from the Submit tab or keyboard hints alone. The checkbox fixture is reconstructed from Claude Code 2.1.326's renderer and input handler with sample labels, not captured from a live pane.

Card layout (2.1.1, after a report that question cards read as a wall of text and code): the question shows bold and first, with a short lead-in above it ("Question 1/2  Database") as a caption. Paragraphs wrap at the phone's width, lists show as lists, and "Reason:" style lines show their label in bold. Commands, scripts, paths and edits show in monospace blocks: a script keeps its lines and scrolls sideways, and an edit shows as a diff with its + and - lines coloured (2.2.8: no block wraps or folds any more; see below). A plan ("# Title" over a numbered list) shows as a title and a list. The line an agent draws under an option ("Mark 537 resolved now.") shows under that option's label, and a key hint such as "(esc)" reads quieter. This is display only: the layout finds each block's text on the pane's screen to get back the lines the parser joined, and when it can't, the block shows as before. The options, their keys and the answer checks are unchanged. **Show raw** under the question shows the parser's text exactly, and **Show terminal** shows the screen. `CardFormatTest` checks the layout of every library card against `app/src/test/resources/card-format/golden.txt`, and checks that the layout keeps every character of the parsed text.

Long questions and code (2.2.8, Bill: "improve the parsing of question boxes in agy and all panes, make sure all the question text is visible and well formatted especially code"): every agent's card shows the whole question, every paragraph, code block and command row, without losing any text. The card body takes at most 60% of the window; a taller body is cut there, shows its end next to the answers, and has one line, **Show the whole question**, that opens all of it in place (2.3.6: the card has no scroll box of its own, so a drag on it moves the chat). Every code block keeps its rows and indentation and scrolls sideways, a one-line command too; a tall command shows its first lines above **Show the whole command**. Code is found as a fenced block (between `` ``` `` rows), as rows indented past the text after a blank row (a terminal's Markdown), as a heredoc's body up to its terminator, and as a command's later rows. The question is read past blank rows next to code and blank rows inside the dialog's frame, up to 200 rows, and ends where the frame ends; Claude's question is read from its tab row however far up it is. `QuestionFormat228Test` checks one long question with two code blocks for each agent, from `screens/<agent>/derived-2.2.8-format/` (neutral fixtures built from each agent's layout; Antigravity's ask_question layout is inferred from its program's strings).

In 2.2.18, if a tap arrives while the agent redraws the question, the app makes one more attempt to read the same question in the same session. A timer in a recognized status row can advance. The question's own numbers, tab titles, option labels and keys, and command text must still match. For a named choice, the app calculates the keys from the live highlight. For a card with only the screen and generic keys, a changed highlight requires another tap. If the checks fail, the card explains why the app withheld the answer or offers the same choice on a new question for you to confirm. `QuestionCardRespond2218Test` covers these cases.

| Agent | Card | Source | Options | Answered by | Standing permission | Esc |
|---|---|---|---|---|---|---|
| Claude Code | bash permission | captured | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| Claude Code | multi question | captured | 3 | ↑/↓ + Enter, Enter | 0 | no |
| Claude Code | file edit create overwrite approval with | from the program | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| Claude Code | bash approval scope variants beyond the | from the program | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| Claude Code | webfetch domain approval | from the program | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| Claude Code | sandbox network request | from the program | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| Claude Code | mcp tool approval | from the program | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| Claude Code | use skill approval | from the program | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| Claude Code | exit plan mode ready to code | from the program | 4 | ↑/↓ + Enter, Enter | 2 | no |
| Claude Code | enter plan mode | from the program | 2 | ↑/↓ + Enter, Enter | 0 | no |
| Claude Code | askuserquestion multi select review and | from the program | 2 | ↑/↓ + Enter, Enter | 0 | no |
| Claude Code | askuserquestion multi select review and  2 | from the program | 4 | ↑/↓ + Enter, ↑/↓ + Space (toggle) | 0 | no |
| Claude Code | trust this folder | from the program | 2 | ↑/↓ + Enter, Enter | 1 | no |
| Claude Code | custom api key detected | from the program | 2 | ↑/↓ + Enter, Enter | 0 | no |
| Claude Code | usage and model limit dialogs | from the program | 4 | ↑/↓ + Enter, Enter | 0 | no |
| Codex | run command | captured | 3 | its letter shortcut, Esc | 1 | yes |
| Codex | edit approval | captured | 3 | its letter shortcut, Esc | 1 | yes |
| Codex | run command session only and skip varian | from the program | 4 | its letter shortcut, Esc | 1 | yes |
| Codex | network access real wording | from the program | 5 | its letter shortcut, Esc | 2 | yes |
| Codex | mcp app tool approval | from the program | 4 | ↑/↓ + Enter, Enter | 2 | no |
| Codex | grant additional permissions | from the program | 3 | its letter shortcut, Esc | 1 | yes |
| Codex | request user input multi question | from the program | 3 | ↑/↓ + Enter, Enter | 0 | no |
| Codex | request user input: submit with unanswered questions | from the program | 0 in Chat | Terminal only | 0 | no |
| Codex | plan mode implement this plan | from the program | 3 | ↑/↓ + Enter, Enter | 0 | no |
| Codex | rate limit model switch and workspace li | from the program | 3 | ↑/↓ + Enter, Enter | 1 | no |
| Grok | privacy banner | captured | 2 | its letter | 0 | no |
| Grok | ssh permission | captured | 3 | ↑/↓ + Enter, Enter | 1 | no |
| Grok | python approval | captured | 4 | ↑/↓ + Enter, Enter | 1 | no |
| Grok | scan approval | captured | 4 | ↑/↓ + Enter, Enter | 1 | no |
| Grok | file edit approval | from the program | 4 | ↑/↓ + Enter, Enter | 2 | no |
| Grok | mcp tool approval with scope | from the program | 5 | ↑/↓ + Enter, Enter | 2 | no |
| Grok | question card ask user question | from the program | 3 | ↑/↓ + Enter, Enter | 0 | no |
| Grok | plan approval | from the program | 4 | its letter | 0 | no |
| Grok | trust this folder startup | from the program | 2 | its letter | 0 | no |
| GitHub Copilot CLI | run command | captured | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| GitHub Copilot CLI | file create edit delete move | from the program | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| GitHub Copilot CLI | shell session approval and sandbox bypas | from the program | 3 | ↑/↓ + Enter, Enter, Esc | 1 | yes |
| GitHub Copilot CLI | mcp tool | from the program | 4 | ↑/↓ + Enter, Enter, Esc | 2 | yes |
| GitHub Copilot CLI | question ask user | from the program | 3 | ↑/↓ + Enter, Enter | 0 | no |
| GitHub Copilot CLI | exit plan mode | from the program | 4 | ↑/↓ + Enter, Enter | 1 | no |
| Antigravity | run command | from the program | 4 | ↑/↓ + Enter, Enter | 2 | no |
| Kiro CLI | shell approval | captured | 3 | ↑/↓ + Enter, Enter | 1 | no |
| Kiro CLI | default page label set | from the program | 4 | ↑/↓ + Enter, Enter | 1 | no |
| Kiro CLI | trust options page and scope page | from the program | 3 | ↑/↓ + Enter, Enter | 3 | no |
| Mistral Vibe | bash permission | captured | 4 | ↑/↓ + Enter, Enter, Esc | 2 | yes |
| Mistral Vibe | trust this folder | from the program | 2 | Enter, Esc | 0 | yes |
| Mistral Vibe | ask user question | from the program | 3 | ↑/↓ + Enter, Enter | 0 | no |
| pi | rm rsync delete gate local extension pi | from the program | 2 | ↑/↓ + Enter, Enter | 0 | no |
| pi | project trust | from the program | 5 | ↑/↓ + Enter, Enter | 3 | no |
| Oh My Pi | plan review exit plan mode | from the program | 5 | ↑/↓ + Enter, Enter | 0 | no |
| Oh My Pi | ask dialog questions tabs multi select | from the program | 4 | ↑/↓ + Enter, Enter | 0 | no |
| OpenCode | permission prompt all tools | from the program | 3 | ←/→ + Enter, Enter, Esc | 1 | yes |
| OpenCode | permission prompt all tools 2 | from the program | 3 | ←/→ + Enter, Enter, Esc | 1 | yes |
| OpenCode | always allow confirmation page | from the program | 2 | ←/→ + Enter, Enter | 0 | no |
| OpenCode | reject with feedback subagent requests | from the program | free text | the screen and a typed answer | 0 | yes |
| OpenCode | question tool | from the program | 3 | ↑/↓ + Enter, Enter | 0 | no |
| Hermes | dangerous command approval | from the program | 4 | ↑/↓ + Enter, Enter | 2 | no |
| Hermes | clarify multi question batch | from the program | 3 | ↑/↓ + Space (toggle) | 0 | no |
| Hermes | slash command confirm | from the program | 3 | ↑/↓ + Enter, Enter | 1 | no |
| Hermes | dangerous command approval, newer composer layout (2.2.7) | from the program | 4 | ↑/↓ + Enter, Enter | 2 | no |
| Hermes | dangerous command approval with the command cut short, newer layout (2.2.7) | from the program | 0 in Chat | Terminal only | 0 | no |
| Hermes | dangerous command approval, command still cut after Show full command (2.3.6) | from the program | 4 | ↑/↓ + Enter, Enter | 0 | no |
| Hermes | slash command confirm, newer composer layout (2.2.7) | from the program | 3 | ↑/↓ + Enter, Enter | 1 | no |
| Muse Code | command approval | captured | 3 | its letter shortcut, Esc | 1 | yes |
| Muse Code | proceed approval | captured | 2 | its letter shortcut, Esc | 0 | yes |
| Muse Code | other approval kinds | from the program | 4 | its letter shortcut, Esc | 2 | yes |
| Muse Code | workspace trust | from the program | 2 | ↑/↓ + Enter, Enter | 1 | no |
| Junie | command and file permission | captured | 4 | ↑/↓ + Enter, Enter, typed reason | 1 | no |
| Junie | ask user question | captured | 4 | ↑/↓ + Enter, Enter, typed answer | 0 | yes |
| Junie | project trust | captured | 3 | ↑/↓ + Enter, Enter | 2 | no |

Not verified on a live pane: every "from the program" row. Antigravity's layouts are inferred (its program gives the option text, not the row layout); OpenCode's and Vibe's button rows assume the first button has the focus when the prompt opens, since the focus is drawn only in colour.

In Chat and **Waiting on you**, HerdrDroid automatically expands a verified Grok approval when Grok shows only part of the command. The answer controls appear after the card reads the expanded command. If the card cannot expand it, open Terminal to inspect it.

## The approval queue

Since 2.2.33 the Questions view is called **Waiting on you**. Besides the cards above, it shows requests from a server's approval queue. They are not dialogs on an agent's screen: the agent filed the request and went on working.

The tool is `user-ask-queue`, unless you gave it another name in the settings. [approval-code.md](approval-code.md) says how the app finds it. Below it is `ask-queue` for short. The app reads the queue with `ask-queue list --json` over the connection it already has. It reads every five seconds while the list is open, about once a minute otherwise, and every five seconds for the server of the open chat. While the app watches in the background it reads every connected server that often. A shortened command is read in full with `ask-queue show ID --digest D --json` when you tap **Show the whole command**. A decision is `ask-queue decide ID approve|deny --digest D --via app`. The digest is the one of the card you answered, so the server can refuse a request that has changed (exit 3) or was already decided (exit 4). A server without the tool answers 127; the app then shows no rows and asks again only on a new connection.

A reply can carry `masked: true`: a part of the command is hidden even in the whole text. The form shows the text, says so, and has a button for a terminal instead of **Approve**. Anything but a plain `false` in that field counts as hidden; without the field, nothing is.

The app reads the lists again right before it sends your answers, and again before it sends a code. A request that changed or is gone gets no answer, and its card says so. When several answers go with one code and one of the requests changed, none of them goes.

The app sends no decision when it is locked, when the server is not connected, or when the request on the card is no longer the one in the latest list. It sends no approval for a command with a hidden part. **Run as me** ([run-as-me.md](run-as-me.md)) refuses a command or a script that names the approval tool or the code tool, because your own login may answer the queue.

If a card on an agent's screen asks for the same command in the same tab, only the card is shown, because the agent waits on it. When several agents share that tab and the request does not name the pane itself, both are shown. If the card goes and the request is still open, the request shows.

### The cards

Since 2.3.0 every open request is a card of its own, and all of them are in the list at once. The chat of the pane that filed a request shows the same card above the message box. It is built only from the queue's own list, never from chat or terminal text, so an agent can't fake or change one. Characters that don't show, or that turn text around, are written out, for example `‹U+202E›`.

A card has the choices **Approve**, **Deny** and **Not now**. One tap on **Approve** or **Deny** sends that answer, for the digest that is on the card. Since 2.3.1 that holds for every request: there is no second tap and no gate that asks you to read first. The card says whether the command can be undone when the server knows, and says nothing when it doesn't. A command that is very long or has hidden or look-alike characters has one quiet line that says so, and it blocks nothing. A card that has just come, moved or changed takes no tap for a moment, so a tap meant for one card never answers another. **Not now** is no answer: nothing goes to the server, the request folds to one line, and it is asked again when the page is opened again.

What came of an answer takes the place of its card and goes by itself. If the answer did not go through, the reason stays on the card until you answer again or the request is gone.

A long command shows its first lines, and **Show the whole command** opens the rest; **Approve** sends whether or not you opened it. If the server can't give the whole command, the card says that only its beginning is shown. The choices belong to the requests, so they are the same in the list and in the chat, and they stay when you leave. They are in memory only. Leaving ends the wait for a code, and no typed digit is kept; turning the phone or changing the theme does not count as leaving, and digits already typed stay (in memory only, until they are sent, you tap **Do not send** or the app locks). A request that changed has no choice any more.

| What happens | What the card says or does |
|---|---|
| The request changed (exit 3) | It shows the new one and says that it changed. Nothing was decided. |
| Already decided (exit 4) | It says how and where it was decided. |
| Not taken without a code (exit 5) | It asks for a code from your authenticator, for all answers to that server. |
| Needs a terminal (exit 6) | It offers **Approve in a terminal**. |
| The queue has a problem (exit 1) | It says so, reads again and keeps your choice. |
| No connection | In the chat it keeps your answer for up to ten minutes. It sends it when connected again if the digest is still the same. |
| The connection broke during an answer | It reads the list first. It repeats the answer only while the same request is still open, three times at most. An answer with a code is never repeated. |

The terminal is a program of its own over the app's SSH connection, not the agent's pane. It runs `ask-queue show ID --digest D`, asks for yes or no, and passes on only what you type.

### Suggested answers

An agent can suggest an answer to a request in a file, `~/.local/share/user-suggestions/` and the request's id with `.json`:

```json
{
  "v": 1,
  "id": "Q-1a2b",
  "digest": "the request's digest, exactly as the queue gives it",
  "answer": "yes",
  "reason": "It only deletes a local tag that the server still has.",
  "by": "helper"
}
```

The app reads these files over its own connection each time it reads the queue, only for the requests that are open, and never writes there. It takes plain files up to 4 KB with all six fields and ignores everything else. The digest has to be that of the request as it is now.

A suggestion only marks a choice. Your own choice always comes first, also when the suggestion arrives later. The mark sends nothing: you tap that answer or another one.

**Approve** is marked only for a short, plain command that the card shows whole: not for a long or shortened command, one with a hidden part, or one with characters that can't be seen or that look like others. It is also not marked when the command can't be undone, or when it looks risky and the server can't tell. The card then shows the suggestion, and neither answer is marked.

The name in the file is what the writer says it is. Every agent that runs as your user can write any name, so the card says that the app can't check it. When the name is that of the agent, pane or tab that filed the request, the card says "Suggested by the agent that asks".

### Choices that an agent recommends

A card for a dialog on an agent's screen sends the choice you tap, and its blue button is the row that the agent highlights. A Hermes question with an **Answer** button starts with the one choice marked "(Recommended)". With no such choice, or more than one, nothing is marked. The app never ticks a box in an agent's own dialog by itself, because that would press keys there.

### Coordinator recommendations

On the **Coordinator** screen, **Ask the coordinator for a recommendation** has three choices for each server: **Always** (the default), **Only when the coordinator isn't busy** and **Never**. With a coordinator set, the unlocked app waits until a question has been open for at least 20 seconds. It asks the coordinator once per question and digest: an idle one, or since 2.3.4 a Claude Code that is working, which keeps the message until its current step is done. You can answer sooner. A group can include several steps from the same menu, an ask tool, and questions at the end of a message. Each step shows its advice when you reach it.

The coordinator writes one file per question in `~/.local/share/user-suggestions/coordinator/ID.json`. Copy the id and digest from the notice. Use the exact option label, a list of labels for several choices, or a short written answer. Give one sentence explaining the choice. For example,

```json
{"v":1,"id":"ID","digest":"DIGEST","answer":"Blue","reason":"Blue matches the existing buttons.","by":"lead"}
```

When the coordinator asks a question, its trusted **(Recommended)** choice appears immediately. For a permission dialog or a dialog without a trusted choice, the app asks the next available eligible pane in the coordinator order. The app skips tabs listed in `settings.public_only` and sends nothing to a backup if it cannot verify the settings. That pane must put its own tab name in `by`. The reason names the pane. The app never sends a notice into the open dialog.

The filled choice with a border and the words **Coordinator recommends** shows the coordinator's recommendation. The terminal keeps its own highlight. A card with no advice says why in one line, for example **Waiting for the coordinator's advice.**, **The coordinator is busy. It is asked when it is idle.** or **No coordinator can be reached.** After five minutes it says **The coordinator has not answered yet.**, and the app asks once more. **Send recommended:** with the answer (2.3.4) sends that one option, the same as a tap on it. **Answer all with the coordinator's recommendations** requires a single eligible choice. It sends all the eligible answers, also those that run past the edge of the screen. It leaves out a yes that looks risky. It never sends a yes to an agent's own permission dialog. The coordinator is asked about such a dialog only with its whole command, and its advice counts for that command alone. Answer messages, checkboxes, written replies and lasting permissions individually. If an answer or its reason changes before you send, review it again. The `by` in the file must be the tab name of the coordinator that the server's coordinator file names now. This also holds for a suggested answer to an approval request, which is otherwise shown as "Suggested by" that name. The name is a label and not proof: every agent runs as the same user and can write these files.

The phone checks the server's pane setup before sharing a question. To keep every question on a server private, set `"private": true` in its `~/.config/herdr/agent-startup.json`. Use `never_open` for individual agents. If the phone cannot verify the settings, it skips the question.

### Answers with a code

If the tool refuses the app's login (exit 5), a box under the list asks for the code. Answers that you tap for the same server while the box is open join it, and one code sends them all. **Do not send** closes the box. With several servers the app asks for one code after the other and names the server each time. Until the connection to that server changes, the next answer asks for the code at once.

The code goes out with the sixth digit. The app runs `ask-queue answer - yes ID:DIGEST ... no ID:DIGEST ...` over its SSH connection and gives the code on standard input, so it is in no command line. Nothing is typed into a pane. The app sends a code once, clears the boxes, and keeps no copy. If the tool refuses the code (exit 7), the box shows the tool's own reason, also when codes are off for a while after too many wrong ones. Your answers stay, and it waits for the next code. If the connection breaks, the app reads the list again and says that it can't tell what arrived. If a request changed or ended while you typed, nothing goes out, and the code is not used.

### After a yes

The server's queue tells the agent about your answer. For a minute the app watches whether the agent goes to work. If it does not, a line in its chat and in the list says so, with a button that sends the agent one message. The message names the request, not the command. The app never runs an approved command itself.

### Which chats show a request

The cards come from the queue, not from the pane, so they work for every agent and for a plain shell, busy or not. A request shows in the chat of the pane that filed it. It also shows in a chat whose newest text names it, such as `Q-1a2b`, and the queue's own command on a line of its own or in backticks shows all of that server's requests. The text only chooses which requests to show; what a card says always comes from the queue. The command itself then has no **Run** card. It has one only while the app can't read the queue.

### Alerts for requests

A new request raises the same alert as a question when its chat is not in front of you. The alert says who asks and how many commands wait. It never shows a command and has no answer buttons. On the lock screen it says only that an approval is waiting.

## Waiting notifications

The **Waiting** Quick Settings tile shows **N waiting**, with the requests in the approval queues counted. The notification never names those requests and has no button for them. Tap the tile to open the list. The public lock-screen notification shows only the waiting count. While the vault is locked, the private notification hides the question text and offers no actions. Tap the notification body to open **Waiting on you**.

On Android 12 or later, expand the private notification. **Approve** answers one eligible low-risk question. When several questions appear, match the number on the button to the numbered line. Android allows three buttons, so they go to the first three questions that qualify, and each keeps its line's number. If you cannot see the whole request, open **Waiting on you** to review it. High-risk requests, standing permissions and questions without a verified destination have no approval button. Older Android versions open **Waiting on you** for review.

Android requires an unlocked device to send an approval. Each button works once. HerdrDroid checks the original server, live connection and pane session, then reads the pane again. It sends the answer only if the question and choices still match and the request still qualifies as low risk. A changed question, missing pane or reconnect stops the answer, and so does a newer alert for the same pane: tap that alert, or open **Waiting on you** to see what is waiting now.
