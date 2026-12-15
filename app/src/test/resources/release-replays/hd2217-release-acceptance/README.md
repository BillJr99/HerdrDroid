# Existing screen controls for release acceptance

The Claude pair came from the sanitized Claude 2.1.341 captures for the chat subagent view lane. Both show the same conversation text with the parent or helper selected. They establish the navigation state and do not contain a distinct helper transcript.

The Grok file preserves the ANSI styling of the composer and footer from the existing live Grok 4.7 empty-composer capture. It omits preceding terminal output. It is the empty control, and it does not show ghost text or a clear event.

The remaining capture and replay requirements are in release-acceptance-cases.txt at the repository root.

New ANSI captures came from seven disposable panes. The Claude pair records the Circle to Square selection change after Down in an AskUserQuestion with Template, Trim and Submit tabs. The parent capture records a real helper invocation and completion, but does not expose the helper's private view. Claude, Codex, Freehand, Pi, Omp and Junie idle sends have matched before/receipt frames. The Claude working pair preserves the busy footer before the follow-up was sent and the agent's later Green Kite Followup receipt.

Capture export removes rows with local paths or host addresses and trims terminal padding. The source snapshots used only public craft prompts.

A second Claude question trace shows the Shape menu before Down+Enter and the following Trim multiselect menu with Shape marked answered. It stops before a multiselect or typed answer was submitted. The Silver Lantern pair shows the parent view before Ctrl+O and the expanded transcript afterwards, with distinct helper and parent replies.

## Borrowed replay sources

| Acceptance case | Source | Evidence |
| --- | --- | --- |
| Claude checkbox Down and Space | hd2217-multiselect-question at f3b9943cba1c, captures/claude-2217-multiselect/q2-full.txt and q2-clipped.txt | Full and clipped views of the real four-option menu. The APK test checks the key sequence from each observed focus. |
| Codex resume directory | hd2217-codex-update-card at d18a0025588c, captures/hd2217-codex-update/dir-picker.txt | The real post-update working-directory prompt. Replaced both directory paths with workspace labels. The phone checklist verifies the session list and selected conversation. |
| Approval allowed | captures/hd2215-submit/vibe/probe-allow-once-before.ansi and probe-allow-once-after.ansi | The captured Allow once dialog and the matching shell completion. |
| Approval denied | captures/approval-receipts-2214/claude-approval.ansi and claude-denied.ansi | The captured No option and matching Did not run receipt. The test decodes the screens and never runs the captured command. |

These assets belong to release replay. The question corpus remains separately inventoried. Junie footer punctuation was normalized without changing the send or receipt text.
