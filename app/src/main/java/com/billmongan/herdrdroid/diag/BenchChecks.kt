package com.billmongan.herdrdroid.diag

/** What the user recorded for one bench check. */
enum class BenchMark(val word: String, val label: String) {
    Untested("UNTESTED", "Untested"),
    Pass("PASS", "Pass"),
    Fail("FAIL", "Fail"),
}

/**
 * One manual phone check. [screen] is where it is done, [steps] how to do it and [pass] what a pass
 * looks like. The text comes from release-acceptance-cases.txt, plus the two 2.2.20 phone checks.
 */
data class BenchCheck(val id: String, val title: String, val screen: String, val steps: String, val pass: String)

/** The phone bench checks: every release acceptance case, plus the queued Codex reveal and the key toggle. */
val benchChecks: List<BenchCheck> = listOf(
    BenchCheck(
        "B01", "Chat send on each agent kind", "Chat",
        "Open chat for each supported agent. Send a distinct short message while idle, while it is working, after " +
            "answering a question, and after handling an approval. Verify each expected message reaches the agent once.",
        "Each expected message reaches the agent once.",
    ),
    BenchCheck(
        "B02", "Claude chat-view question cards", "Chat",
        "Open a Claude AskUserQuestion in chat. Switch question tabs, select multiple choices where offered, submit, " +
            "and try the Type something option with a short custom answer. Verify the agent receives the selections and typed text.",
        "The agent receives the selections and the typed text.",
    ),
    BenchCheck(
        "B03", "Terminal arrow keys", "Terminal",
        "Open Terminal view while a menu is visible. Tap each arrow and check the expected selection movement.",
        "Each arrow moves the selection as expected.",
    ),
    BenchCheck(
        "B04", "Approval allow and deny", "Chat",
        "In a disposable approval prompt, verify allow and deny in separate sessions.",
        "Allow and deny each reach the agent.",
    ),
    BenchCheck(
        "B05", "Subagent view", "Work",
        "Open a running subagent from chat and verify its own output loads.",
        "The subagent's own output loads.",
    ),
    BenchCheck(
        "B06", "Codex resume working-directory picker", "Chat",
        "In a disposable Codex pane on the phone, open /resume and verify the session list shows a known test session. " +
            "Select it and verify its previous conversation opens by checking for a message unique to that session.",
        "The session list and the selected conversation open.",
    ),
    BenchCheck(
        "B07", "Grok ghost text", "Chat",
        "Show Grok's ghost text. Verify it is neither offered as an existing draft nor sent. Type real text and verify " +
            "it still appears as a draft.",
        "Ghost text is not a draft and is not sent; real text stays a draft.",
    ),
    BenchCheck(
        "B08", "Codex queued question reveal", "Chat",
        "On a Codex pane whose queue indicator hides a question, press Shift+Left once. Verify the picker is revealed " +
            "once and no answer is sent.",
        "The queued question reveals once and nothing is sent.",
    ),
    BenchCheck(
        "B09", "Hide keys and Show keys", "Terminal",
        "In Terminal view, tap Hide keys and verify the key strip is gone. Tap Show keys and verify it returns. Check " +
            "the same in Chat view.",
        "Hide removes the keys and Show restores them in both views.",
    ),
)

/**
 * The plain-text bench report: a header with the app version, the build kind and the counts, then one
 * line per check with its mark, screen and recorded seconds. [localBuild] is the debug build, the one
 * made locally and safe to test; a release build says so. The text is run through [Redact], and it
 * holds no identifiers, no addresses and no chat or terminal content. It goes only when the user
 * shares it.
 */
fun benchReport(version: String, localBuild: Boolean, marks: Map<String, BenchMark>, seconds: Map<String, Long>): String {
    val counts = { m: BenchMark -> benchChecks.count { (marks[it.id] ?: BenchMark.Untested) == m } }
    return Redact.text(
        buildString {
            append(
                "HERDRDROID BENCH REPORT version=$version build=${if (localBuild) "local-safe" else "release"} " +
                    "pass=${counts(BenchMark.Pass)} fail=${counts(BenchMark.Fail)} untested=${counts(BenchMark.Untested)}\n",
            )
            for (c in benchChecks) {
                val mark = marks[c.id] ?: BenchMark.Untested
                append("${c.id} ${mark.word} screen=${c.screen.lowercase()} time=${seconds[c.id] ?: 0L}s\n")
            }
        },
    )
}
