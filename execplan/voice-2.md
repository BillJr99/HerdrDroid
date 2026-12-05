# HerdrDroid 2.0 voice and responsiveness

This ExecPlan tracks progress, discoveries, decisions and release results.

## Purpose

The existing mic still dictates into the composer. Voice Control adds explicit commands. A separately enabled hands-free session listens for “Hey Herdr” while the phone is locked and speaks through normal Bluetooth media routing. Pane switches show the correct chat promptly and question answers get immediate feedback.

## Progress

- [x] Confirmed the existing transcript, dictation, question and signed release paths.
- [x] Implement voice controls, responsive question actions, drawer model labels, and a send menu for queued drafts.
- [x] Test the final combined branch after review (JVM suite and signed APK checks; release/2.0.0 merged as PR #1, cabe2789).
- [x] Document the release and publish a signed APK (GitHub release v2.0.0, 2026-11-19; README section Voice Control and Bluetooth).
- [x] (2026-12-05) Plan closed and retired from the repository; its history stays in git.

## Surprises & Discoveries

Another voice bridge app delegates its audio to Android Auto. HerdrDroid needs its own local listening path for plain Bluetooth. Phone and car testing will follow the build.

## Decision Log

Keep explicit session start, local recognition and manual tool approvals. Reuse the existing pane and question send paths. Keep the current signing key and application ID so the APK can upgrade the installed app.

## Plan of Work

Add voice parsing and a microphone foreground service in the voice package. Wire the composer mic and MainActivity to existing navigation, transcript and question operations. Improve transcript and answer responsiveness in AppViewModel and AgentScreen. Update the README and version only after the feature is ready for the signed test build.

## Validation and Acceptance

Run testDebugUnitTest in a throwaway Docker container. Review changes and verify the APK signature against 1.4.11. Use the GitHub release workflow for the APK. On a test phone, check upgrade, dictation, pane switches, single-tap answers and voice disabled. Then pair Bluetooth while parked, start hands-free with the app visible, lock the phone, and verify wake, command, readout and Stop. The hardware result remains pending until that test is run.

## Recovery and Ownership

Voice is opt-in. Stop the hands-free session from its notification to release the microphone. An ambiguous or stale question must never receive a retry automatically. Use the release's tracking card for handoff and evidence.

## Outcomes & Retrospective

The voice and question build passed the JVM suite and signed APK checks in Docker. A synthetic Vosk probe recognized the wake phrase, a read command and a restricted confirmation phrase. The final Steer menu build, second-model review and phone and car validation are pending.

Closed 2026-12-05. Voice Control, hands-free "Hey Herdr" and the Steer menu shipped in v2.0.0 (2026-11-19, signed APK through the release workflow) after release candidates rc.1 to rc.8, followed by v2.0.1 and v2.0.2. Later releases carried the work on: Bluetooth speaker and mic routes with car calls (README, Voice Control and Bluetooth), voice feedback bound to its answer callback (e5404248), Codex steering guards (9dff4d9e and follow-ups), and general server names with no voice guesses in 2.2.7 (fb7fb9d9, c0a969e0). No recorded result of the parked car hands-free test was found on the job board or in the release notes; any future hardware finding goes on a new card rather than this plan. The README is now the living description of voice behavior, so this ExecPlan is retired: the finished version is kept in git history (this commit), and the next commit removes the execplan folder.
