# Run a command

Open the pane menu and choose **Run a command** beside **Send a secret**. Type or paste the command, including any line breaks. The current pane is selected. To use another agent on the same server, choose its pane before you tap **Run**.

Read the pane, folder and destination above the preview. Check every line, including commands after a pipe or a conditional operator. Pressing Enter in the editor adds a line. Only **Run** submits the command.

## When an agent asks

A direct request like “Please run `git status`” in the newest reply can appear in Chat and Questions. An agent can also put a shell block after “Run:”. The card identifies the pane that proposed it. You can dismiss the card without sending anything.

An explicit `! git status` request keeps its **Approve** button. It runs only in that agent's own input box. If the agent lacks shell mode or the block contains separate commands, the card offers **Copy**.

## Where the command runs

Claude Code, OpenCode, Codex, Grok, Antigravity and Muse accept a single line through their `!` shell mode. Look in the same pane for the result.

For other agents and for scripts that need line breaks, **Run** opens a new **Command** terminal in the selected pane's folder. The terminal runs the script with `/bin/sh`. Shell aliases and settings from an interactive session might differ. Tap **View command tab** to read the output and **Refresh** to read it again.

## Before you run

- A command longer than 4,000 characters is copy only. The same applies to unsafe control characters.
- If the app hides part of a proposed command, the card offers only **Copy** and **Dismiss**. Copy includes the hidden text. Review the entire command in the editor before running it. Commands can remain in shell history.
- The app checks the connection, pane and session again. If the pane is busy, shows a question or has changed, check the pane before trying again. A composer must also be empty.
- A second tap does not resend the command. If the connection drops during submission, check the pane or the new tab before you try again.
- With no connection (2.2.20), a command for the agent's own shell mode waits in the chat as **Queued, waiting to connect** and runs once connected, in the same agent session and after the same checks. It waits the same way behind a message you sent to that agent before it. After an hour it waits for your tap. A script that needs a new terminal does not wait; run it once connected.
- Notifications for command proposals omit the command and offer no approval action. The diagnostic log records the time, pane, destination type and outcome. It omits the command text.
