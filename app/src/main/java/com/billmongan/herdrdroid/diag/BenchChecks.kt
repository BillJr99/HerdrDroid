package com.billmongan.herdrdroid.diag

import com.billmongan.herdrdroid.BuildConfig
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardEditKind
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.board.string
import org.json.JSONObject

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
            "answering a question, and after handling an approval. Verify each expected message reaches the agent once. " +
            "In busy Codex, long-press a grey bubble and choose Send when ready. Leave a real draft in the pane, " +
            "check it stays intact, then clear it yourself. Queue two offline messages, restart the app, reconnect and review them in order. " +
            "If an account is held, check for Held on its main and temporary panes.",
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
        "Try Allow and Deny on harmless requests. Pair two test servers in Plugins > Approval code. Test each pair. " +
            "Try a routine tap and an override. Cancel a fingerprint prompt and check the code box. " +
            "Switch servers during a prompt, lock the app and the phone, then try a changed card under a held finger. " +
            "On a test device change fingerprint enrollment and check the fallback. Remove one server and test the other.",
        "Each decision reaches only its own server once. Cancellation, changed cards and locks send nothing. " +
            "A new fingerprint requires setup again. The other server still works.",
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
        "Choose Show warnings while Codex is working. Check the warning matches that session and no new pane opens. " +
            "Dismiss the last warning or hide the badge, refresh, then restart the app.",
        "The original session keeps working without a toast. The badge stays hidden until restart and returns only if still present.",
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
        val rawEvidence = "token=$secret user@host /opt/bench/private https://x.test"
        val report = benchReport(version(), false, mapOf("B01" to BenchMark.Passed), mapOf("B01" to 1L), mapOf("B01" to rawEvidence), 1L)
        val pass = !report.contains(secret) && !report.contains("user@host") && !report.contains("/opt/bench/private") && !report.contains("https://x.test") &&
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

/**
 * 2.2.20 (hd2220-bench-filing): one failed bench row parsed from a shared report, in either the
 * HerdrDroid or the Lodestone Companion format. Only known fields are kept; the raw report, its
 * telemetry and its measurements never leave this parser.
 */
data class BenchFailure(
    val source: String,
    val id: String,
    val section: String,
    val screen: String,
    val timeSeconds: Long,
    val evidence: String,
    val version: String,
    val build: String,
)

/** A cached card or a queued create that already files the same source and case. */
internal sealed interface BenchMatch {
    data class Card(val card: BoardCard) : BenchMatch
    data class Queued(val token: String, val title: String) : BenchMatch
}

/** A draft for the existing Board editor: the fields it seeds and the server they belong to. */
data class BenchDraft(val server: String, val fields: JSONObject)

private val HERDRDROID_HEADER = Regex("""^HERDRDROID BENCH REPORT version=(\S+) build=(\S+)""")
private val HERDRDROID_ROW = Regex("""^([AB]\d{2}) (UNRUN|UNAVAILABLE|PASS|FAIL) screen=(.*?) time=(\d+)s evidence=(.*)$""")
private val LODESTONE_SECTION = Regex("""^LODESTONE (BENCH|PENDING|RECOVERY) REPORT fw=(\S+) build=(\S+)""")
private val LODESTONE_SAFE = Regex("""^LODESTONE SAFE DIAGNOSTICS app=(\S+)""")
private val LODESTONE_ROW = Regex("""^([ABR]\d{2}) (UNRUN|PASS|FAIL|SKIP|UNKNOWN)(?: time=(\d+)s)?(?: evidence=(.*))?$""")

/** Header values go into the draft title, so they may hold only safe version/build characters. */
private val HEADER_VALUE = Regex("""^[A-Za-z0-9._+-]+$""")
private fun safeHeaderValue(value: String): Boolean = value.isBlank() || HEADER_VALUE.matches(value)

private val HERDRDROID_BENCH_IDS = benchChecks.map { it.id }.toSet()
private val LODESTONE_BENCH_IDS = (1..18).map { "B%02d".format(java.util.Locale.ROOT, it) }.toSet()
private val LODESTONE_PENDING_IDS = (19..25).map { "B%02d".format(java.util.Locale.ROOT, it) }.toSet()
private val LODESTONE_RECOVERY_IDS = (1..11).map { "R%02d".format(java.util.Locale.ROOT, it) }.toSet()
private val LODESTONE_SAFE_IDS = (1..10).map { "A%02d".format(java.util.Locale.ROOT, it) }.toSet()

/** Only the case ids each app actually emits in each section are filed. */
private fun knownBenchId(source: String, section: String, id: String): Boolean = when (source) {
    "HerdrDroid" -> id in HERDRDROID_BENCH_IDS
    "Lodestone" -> when (section) {
        "bench" -> id in LODESTONE_BENCH_IDS
        "pending" -> id in LODESTONE_PENDING_IDS
        "recovery" -> id in LODESTONE_RECOVERY_IDS
        "safe" -> id in LODESTONE_SAFE_IDS
        else -> false
    }
    else -> false
}

/**
 * Reads the failed rows of a shared bench report, in either app's format. The incoming text is
 * untrusted: unknown lines, unknown ids and malformed times are ignored, and only failed rows are
 * returned. The four LODESTONE sections (bench, pending, recovery, safe) are all read; the
 * telemetry and measurements lines are not rows and never enter a result.
 */
fun parseBenchFailures(text: String): List<BenchFailure> {
    val out = mutableListOf<BenchFailure>()
    var source = ""
    var section = ""
    var version = ""
    var build = ""
    for (raw in text.lines()) {
        val line = raw.trimEnd()
        val herd = HERDRDROID_HEADER.find(line)
        val lodge = LODESTONE_SECTION.find(line)
        val safe = LODESTONE_SAFE.find(line)
        when {
            herd != null -> {
                source = "HerdrDroid"; section = "HerdrDroid"
                version = herd.groupValues[1]; build = herd.groupValues[2]
            }
            lodge != null -> {
                source = "Lodestone"; section = lodge.groupValues[1].lowercase()
                version = lodge.groupValues[2]; build = lodge.groupValues[3]
            }
            safe != null -> {
                source = "Lodestone"; section = "safe"; version = safe.groupValues[1]; build = ""
            }
            source.isEmpty() -> {}
            else -> {
                val row = (if (source == "HerdrDroid") HERDRDROID_ROW else LODESTONE_ROW).matchEntire(line) ?: continue
                if (row.groupValues[2] != "FAIL") continue
                if (!knownBenchId(source, section, row.groupValues[1])) continue
                if (!safeHeaderValue(version) || !safeHeaderValue(build)) continue
                val timeText = if (source == "HerdrDroid") row.groupValues[4] else row.groupValues[3]
                val timeSeconds = if (timeText.isBlank()) 0L else timeText.toLongOrNull() ?: continue
                val evidence = if (source == "HerdrDroid") row.groupValues[5] else row.groupValues[4].orEmpty()
                out += BenchFailure(
                    source = source,
                    id = row.groupValues[1],
                    section = section,
                    screen = if (source == "HerdrDroid") row.groupValues[3] else "",
                    timeSeconds = timeSeconds,
                    evidence = safeBenchEvidence(evidence),
                    version = version,
                    build = build,
                )
            }
        }
    }
    return out.distinctBy { Triple(it.source, it.section, it.id) }
}

/** The stable marker in a card's notes, e.g. `bench herdrdroid b02`. */
fun benchMarker(source: String, id: String) = "bench ${source.lowercase()} ${id.lowercase()}"

/** The same marker in the title form, e.g. `herdrdroid bench b02`. */
private fun benchTitleMarker(source: String, id: String) = "${source.lowercase()} bench ${id.lowercase()}"

/** The Board editor fields for one failed case. Only known, redacted fields; no raw report text. */
fun benchCardDraft(failure: BenchFailure): JSONObject {
    // The screen comes from the app's own check list, never from the untrusted report text.
    val knownScreen = if (failure.source == "HerdrDroid") {
        benchChecks.firstOrNull { it.id == failure.id }?.screen.orEmpty()
    } else ""
    return JSONObject()
        .put("title", "${failure.source} bench ${failure.id} failed on ${failure.version}")
        .put("requested", "Bench case ${failure.id} (${failure.section}) failed on ${failure.version} (${failure.build}).")
        .put("goal", "Reproduce ${failure.id} on the device, fix, then re-run it.")
        .put("next", "Reproduce ${failure.id} on the device, fix, then re-run bench case ${failure.id}.")
        .put("state", "backlog")
        .put(
            "resume_notes",
            "${benchMarker(failure.source, failure.id)} FAIL section=${failure.section}" +
                (if (knownScreen.isNotBlank()) " screen=$knownScreen" else "") +
                " time=${failure.timeSeconds}s evidence=${failure.evidence}",
        )
}

/** The cached card or queued create that already files [source] + [id] on [server], if any. */
internal fun findBenchCard(state: Map<String, BoardServer>, server: String, source: String, id: String): BenchMatch? {
    val board = state[server] ?: return null
    val markers = listOf(benchMarker(source, id), benchTitleMarker(source, id))
    fun matches(value: String): Boolean {
        val lower = value.lowercase()
        for (marker in markers) {
            var at = lower.indexOf(marker)
            while (at >= 0) {
                val end = at + marker.length
                val leftOk = at == 0 || !lower[at - 1].isLetterOrDigit()
                val rightOk = end >= lower.length || !lower[end].isLetterOrDigit()
                if (leftOk && rightOk) return true
                at = lower.indexOf(marker, end)
            }
        }
        return false
    }
    board.cards.values.firstOrNull { matches(it.title) || matches(it.data.string("resume_notes").orEmpty()) }
        ?.let { return BenchMatch.Card(it) }
    board.edits.filter { it.kind == BoardEditKind.Create }
        .firstOrNull { matches(it.fields.optString("title")) || matches(it.fields.optString("resume_notes")) }
        ?.let { return BenchMatch.Queued(it.token, it.fields.optString("title")) }
    return null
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
