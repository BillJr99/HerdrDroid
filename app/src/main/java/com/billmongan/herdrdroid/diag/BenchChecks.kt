package com.billmongan.herdrdroid.diag

import com.billmongan.herdrdroid.BuildConfig

/** What the user or an automated check recorded for one bench case. */
enum class BenchMark(val word: String, val label: String) {
    Unrun("UNRUN", "Unrun"),
    Unavailable("UNAVAILABLE", "Unavailable"),
    Passed("PASS", "Passed"),
    Failed("FAIL", "Failed"),
}

/**
 * One bench case. [screen] is where it is done, [steps] how to do it and [pass] what a pass
 * looks like. [manual] means a human must do it on a device; automated diagnostics never mark it.
 * [pendingPreloaded] means the case is preloaded from release acceptance work and starts unrun.
 */
data class BenchCheck(
    val id: String,
    val title: String,
    val screen: String,
    val steps: String,
    val pass: String,
    val manual: Boolean = true,
    val pendingPreloaded: Boolean = false,
    val automated: Boolean = false,
)

/** Safe local automated diagnostics (A*) plus pending/manual release checks (B*). */
val benchChecks: List<BenchCheck> = listOf(
    BenchCheck(
        "A01", "Report redaction", "Diagnostics",
        "Run safe local diagnostics. Build a report containing a fake secret, host and path and verify redaction removes them.",
        "Secrets, host names and paths are redacted from the shared report.",
        manual = false,
        pendingPreloaded = false,
        automated = true,
    ),
    BenchCheck(
        "A02", "Report shape and counts", "Diagnostics",
        "Run safe local diagnostics. Verify report header/counts/IDs are stable and every line has safe fields.",
        "Report includes version/build/elapsed/counts and one safe line per case ID.",
        manual = false,
        pendingPreloaded = false,
        automated = true,
    ),
    BenchCheck(
        "B01", "Chat send on each agent kind", "Chat",
        "Open chat for each supported agent. Send a distinct short message while idle, while it is working, after " +
            "answering a question, and after handling an approval. Verify each expected message reaches the agent once.",
        "Each expected message reaches the agent once.",
        pendingPreloaded = true,
    ),
    BenchCheck(
        "B02", "Claude chat-view question cards", "Chat",
        "Open a Claude AskUserQuestion in chat. Switch question tabs, select multiple options, submit the answer " +
            "and type a free-text answer. Confirm the answer reaches the agent.",
        "Tabs move, selections stick, submit works and the typed answer reaches the agent.",
        pendingPreloaded = true,
    ),
    BenchCheck(
        "B03", "Terminal arrow keys", "Terminal view",
        "Open Terminal view on a screen with a menu or list. Press the arrow keys and Enter. Confirm the selection moves and the action runs.",
        "Arrow keys and Enter reach the agent and the selection changes.",
        pendingPreloaded = true,
    ),
    BenchCheck(
        "B04", "Approval allow and deny", "Chat",
        "Trigger an approval. Tap Allow once and confirm the action continues. Trigger another approval, tap Deny and confirm it stops.",
        "Allow reaches the agent once; Deny reaches the agent once.",
        pendingPreloaded = true,
    ),
    BenchCheck(
        "B05", "Subagent view", "Chat or Running under",
        "Open a pane with a subagent. Open the subagent view and confirm its transcript/output is distinct from the parent.",
        "The subagent view opens and shows that subagent's own output.",
        pendingPreloaded = true,
    ),
    BenchCheck(
        "B06", "Codex resume working-directory picker", "Sessions / History",
        "Open Codex resume/session picker with a working-directory choice. Pick a directory and confirm the selected session opens in that context.",
        "The picker shows directories, selection works, and the chosen session opens.",
        pendingPreloaded = true,
    ),
    BenchCheck(
        "B07", "Grok ghost text", "Chat",
        "Open Grok with an empty composer and observe ghost/suggestion text. Clear it, type a real draft, and confirm the draft is sent/kept as real text (not ghost text).",
        "Ghost text is distinct from a real draft; clearing/typing leaves only the real draft.",
        pendingPreloaded = true,
    ),
    BenchCheck(
        "B08", "Codex queued question reveal", "Chat",
        "While Codex is answering, send a message, then let Codex ask a question. Confirm the question is revealed instead of staying hidden behind the queue.",
        "The waiting question card appears so it can be answered.",
        pendingPreloaded = true,
    ),
    BenchCheck(
        "B09", "Hide keys and Show keys", "Chat and Terminal view",
        "In Chat, open the composer menu and tap Show keys, then Hide keys. Open Terminal view and confirm the strip shows by default; Hide keys hides it and Show keys brings it back.",
        "The key strip follows Show/Hide in Chat and Terminal view, and a held modifier is released when hidden.",
        pendingPreloaded = true,
    ),
    BenchCheck(
        "B10", "Warning hide/show under load", "Chat / Warnings",
        "With warning badges present and the pane busy/updating, hide a warning from the Warnings card, continue using the app under load (scrolling/refreshes), then reopen Warning details. Confirm hidden warnings stay hidden in-app and counts/details remain consistent; no approval/command is sent.",
        "Hiding a warning keeps it hidden in-app under load, warning details remain readable, and no command/approval is triggered.",
        pendingPreloaded = true,
    ),
)

data class BenchDiagnosticResult(
    val marks: Map<String, BenchMark> = emptyMap(),
    val evidence: Map<String, String> = emptyMap(),
    val ran: Set<String> = emptySet(),
)

/**
 * Safe automated diagnostics. These checks never read panes, never send keys/commands/approvals, and
 * never use the network. They only validate local redaction/report invariants.
 */
fun runSafeBenchDiagnostics(version: () -> String = { BuildConfig.VERSION_NAME }): BenchDiagnosticResult {
    val marks = linkedMapOf<String, BenchMark>()
    val evidence = linkedMapOf<String, String>()
    val ran = linkedSetOf<String>()

    fun record(id: String, pass: Boolean, detail: String) {
        ran += id
        marks[id] = if (pass) BenchMark.Passed else BenchMark.Failed
        evidence[id] = detail
    }

    // A01: report redaction removes secrets/host/path and keeps only safe fields.
    run {
        val id = "A01"
        val secret = "sk-" + "live_" + "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val rawEvidence = "token=$secret user@host /Users/someone/private https://x.test"
        val report = benchReport(version(), false, mapOf("B01" to BenchMark.Passed), mapOf("B01" to 1L), mapOf("B01" to rawEvidence), 1L)
        val pass = !report.contains(secret) && !report.contains("user@host") && !report.contains("/Users/someone/private") && !report.contains("https://x.test") &&
            report.contains("B01 PASS") && report.contains("evidence=")
        record(id, pass, if (pass) "redaction removed secret/host/path" else "redaction leaked sensitive text")
    }

    // A02: report shape/counts are deterministic and include case IDs.
    run {
        val id = "A02"
        val report = benchReport(version(), true, emptyMap(), emptyMap(), emptyMap(), 0L)
        val lines = report.trim().lines()
        val hasHeader = lines.firstOrNull()?.contains("HERDRDROID BENCH REPORT version=") == true
        val caseLines = lines.drop(1)
        val ids = caseLines.map { it.substringBefore(' ') }
        val pass = hasHeader && ids == benchChecks.map { it.id } && caseLines.all { it.contains(" time=") && it.contains(" evidence=") }
        record(id, pass, if (pass) "report shape/counts stable (${caseLines.size} cases)" else "report shape/count mismatch")
    }

    return BenchDiagnosticResult(marks = marks, evidence = evidence, ran = ran)
}

/** Redact and bound evidence text so reports carry no secrets/hosts/device IDs/raw logs. */
fun safeBenchEvidence(text: String, max: Int = 120): String {
    val redacted = Redact.text(text)
        .replace(Regex("""\b[\w.+-]+@[\w.-]+\b"""), "[host redacted]")
        .replace(Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b"""), "[host redacted]")
        .replace(Regex("""(/[^\s]+)"""), "[path redacted]")
        .replace(Regex("""\s+"""), " ")
        .trim()
    val bounded = if (redacted.length <= max) redacted else redacted.take(max - 1).trimEnd() + "…"
    return bounded.ifBlank { "none" }
}

private fun markWord(mark: BenchMark): String = when (mark) {
    BenchMark.Unrun -> "UNRUN"
    BenchMark.Unavailable -> "UNAVAILABLE"
    BenchMark.Passed -> "PASS"
    BenchMark.Failed -> "FAIL"
}

/**
 * Plain-text bench report for sharing with agents. Includes app version, build kind, elapsed time,
 * counts, and one line per case with ID, mark, screen, time and redacted evidence. No raw logs,
 * host names, device IDs, or pane content.
 */
fun benchReport(
    version: String,
    localBuild: Boolean,
    marks: Map<String, BenchMark>,
    seconds: Map<String, Long>,
    evidence: Map<String, String> = emptyMap(),
    elapsedSeconds: Long = 0L,
): String {
    val counts = { m: BenchMark -> benchChecks.count { (marks[it.id] ?: BenchMark.Unrun) == m } }
    return Redact.text(
        buildString {
            append(
                "HERDRDROID BENCH REPORT version=$version build=${if (localBuild) "local-safe" else "release"} " +
                    "pass=${counts(BenchMark.Passed)} fail=${counts(BenchMark.Failed)} unavailable=${counts(BenchMark.Unavailable)} unrun=${counts(BenchMark.Unrun)} elapsed=${elapsedSeconds}s\n",
            )
            for (c in benchChecks) {
                val mark = marks[c.id] ?: BenchMark.Unrun
                val ev = safeBenchEvidence(evidence[c.id].orEmpty().ifBlank {
                    when (mark) {
                        BenchMark.Unrun -> "not run"
                        BenchMark.Unavailable -> "unavailable"
                        BenchMark.Passed -> "passed"
                        BenchMark.Failed -> "failed"
                    }
                })
                append("${c.id} ${markWord(mark)} screen=${c.screen.lowercase()} time=${seconds[c.id] ?: 0L}s evidence=$ev\n")
            }
        },
    )
}
