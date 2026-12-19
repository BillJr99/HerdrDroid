# HerdrDroid 2.2.17 phone acceptance

Use the candidate APK whose SHA-256 is recorded by the release acceptance job. Use disposable sessions for approval prompts and test messages. Stop the release if any check fails.

- Open chat for each supported agent. Send a distinct short message while idle, while it is working, after answering a question, and after handling an approval. Verify each expected message reaches the agent once.
- Open a Claude AskUserQuestion in chat. Switch question tabs, select multiple choices where offered, submit, and try the Type something option with a short custom answer. Verify the agent receives the selections and typed text.
- Open Terminal view while a menu is visible. Tap each arrow and check the expected selection movement. In a disposable approval prompt, verify allow and deny in separate sessions.
- Open a running subagent from chat and verify its own output loads.
- In a disposable Codex pane on the phone, open `/resume` and verify the session list shows a known test session. Select it and verify its previous conversation opens by checking for a message unique to that session. Record the result with the other phone checks.
- Show Grok's ghost text. Verify it is neither offered as an existing draft nor sent. Type real text and verify it still appears as a draft.
- Confirm the exact candidate digest, successful emulator receipt, and these phone results before announcing.

The build workflow's manual release acceptance input runs on main after the candidate APK is committed. It uses the existing signing route to build the separate test harness and verifies the installed app bytes before and after running it. The publisher requires a successful receipt for the exact commit and candidate digest. Rows marked REPLAY in release-acceptance-cases.txt count as covered after the exact-APK suite passes. Rows marked PENDING keep the receipt from being produced.

## Emulator proof and signed-file proof

Each row in release-acceptance-cases.txt starts with one state:

| State | What is proven | Counts for a release receipt |
| --- | --- | --- |
| PENDING | Nothing yet, on any device | No |
| EMULATOR | The row passed on an emulator with a normal debug build and a recording host in place of SSH | No |
| REPLAY | The exact-APK suite checks the row, so it counts once that suite passes on the signed file | Yes, after the suite passes |
| COVERED | The row passed on the exact signed file | Yes |

`tools/ci/emulator_acceptance.sh` runs the EMULATOR rows (see the README's "Release acceptance rows on an emulator"). An EMULATOR row still stops `tools/release-acceptance.sh` from writing a receipt. These need the signed file or a real phone, and an emulator pass says nothing about them: the release signature, installing over the signed app with its saved data, a real SSH connection, a real agent's own response, and how a phone maker's Android handles notifications and background work.
