package com.billmongan.herdrdroid.herdr

import java.io.File

/**
 * 2.2.15 (the user: "It still doesn't render all questions"): every captured native question or dialog in the test
 * resources (captures/ and claudecorpus/), with its history read where the capture has one, run through the same
 * steps the app runs for a card: detect, then the history recoveries, then the card.
 */
internal object QuestionCaptures {
    data class Capture(val id: String, val agent: String, val screen: File, val history: File?,
        /** The plain history read of the same moment, when the capture has one (see [mergeHistoryReads]). */
        val plainHistory: File? = null,
        /** The AskUserQuestion input Claude's log recorded for the dialog (resources asklog/), when known. */
        val ask: String? = null,
        /** The case's expected.json (qcorpus/): the question text and options the harness was asked to show. */
        val expected: File? = null)

    private val HARNESSES = listOf("claude", "codex", "copilot", "grok", "agy", "opencode", "omp", "pi", "hermes",
        "kiro", "vibe", "muse", "junie", "freehand")

    private fun root(name: String): File = File(checkNotNull(QuestionCaptures::class.java.getResource("/$name")).toURI())

    private fun agentOf(rel: String): String {
        val segs = rel.split('/')
        segs.dropLast(1).asReversed().forEach { s ->
            HARNESSES.firstOrNull { s == it || s.startsWith("$it-") || s.endsWith("-$it") }?.let { return it }
        }
        val file = segs.last()
        return HARNESSES.firstOrNull { file.startsWith("$it-") } ?: "claude"
    }

    fun all(): List<Capture> {
        val list = mutableListOf<Capture>()
        val caps = root("captures")
        caps.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
            val rel = f.relativeTo(caps).path.replace(File.separatorChar, '/')
            val name = f.name
            when {
                name.endsWith(".visible.ansi") -> {
                    val base = name.removeSuffix(".visible.ansi")
                    list += Capture("captures/" + rel.removeSuffix(".visible.ansi"), agentOf(rel), f,
                        File(f.parentFile, "$base.recent.ansi").takeIf { it.isFile },
                        File(f.parentFile, "$base.recent.txt").takeIf { it.isFile }, askFor(rel))
                }
                name.endsWith(".recent.ansi") || name.endsWith(".recent.txt") || name.endsWith(".size") || name == "SOURCE" -> Unit
                name.endsWith(".ansi") -> list += Capture("captures/" + rel.removeSuffix(".ansi"), agentOf(rel), f, null)
                name.endsWith(".txt") && !File(f.parentFile, name.removeSuffix(".txt") + ".ansi").isFile ->
                    list += Capture("captures/" + rel.removeSuffix(".txt"), agentOf(rel), f, null)
            }
        }
        val corpus = root("claudecorpus")
        corpus.walkTopDown().filter { it.isFile && it.name.endsWith(".visible.txt") }.sortedBy { it.path }.forEach { f ->
            val base = f.name.removeSuffix(".visible.txt")
            val rel = f.relativeTo(corpus).path.replace(File.separatorChar, '/').removeSuffix(".visible.txt")
            val screen = File(f.parentFile, "$base.visible.ansi").takeIf { it.isFile } ?: f
            list += Capture("claudecorpus/$rel", "claude", screen, File(f.parentFile, "$base.recent.txt").takeIf { it.isFile },
                ask = askFor(rel.substringBefore('/')))
        }
        // 2.2.15: the adversarial live corpus (qcorpus/<harness>/<case>/: viewport, scrollback, expected.json).
        val q = root("qcorpus")
        q.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.forEach { h ->
            h.listFiles().orEmpty().filter { File(it, "viewport.ansi").isFile }.sortedBy { it.name }.forEach { d ->
                list += Capture("qcorpus/${h.name}/${d.name}", h.name, File(d, "viewport.ansi"),
                    File(d, "scrollback.ansi").takeIf { it.isFile }, File(d, "scrollback.txt").takeIf { it.isFile },
                    File(d, "ask.json").takeIf { it.isFile }?.readText(), File(d, "expected.json").takeIf { it.isFile })
            }
        }
        return list
    }

    /** The logged AskUserQuestion input for a capture: asklog/<case>.json by the capture's case name. */
    private fun askFor(rel: String): String? {
        val name = rel.substringAfterLast('/')
        val case = when {
            rel.startsWith("hd2215-tall/claude/") -> "tall-" + name.substringBefore('-').replace(Regex("b$"), "")
            rel.startsWith("hd2215-long/claude/preauth-") -> "long-preauth"
            rel.startsWith("hd2215-long/claude/") -> "long-hermes47"
            '/' !in rel -> rel
            else -> return null
        }
        return QuestionCaptures::class.java.getResource("/asklog/$case.json")?.readText()
    }

    /** The card the app shows for [c] (the pane screen's card path, history reads answered from the capture). */
    suspend fun card(c: Capture, blocked: Boolean = true, useLog: Boolean = true, merge: Boolean = true): Prompt? {
        val raw = c.screen.readText()
        val styled = c.history?.readText()
        val history = if (merge && styled != null && c.plainHistory != null) mergeHistoryReads(styled, c.plainHistory.readText()) else styled
        return pipelineCard(raw, c.agent, blocked, null, if (useLog) LoggedAsk.parse(c.ask) else null) { history }
    }

    /** The same steps as the view model's pane and Questions reads, minus the live re-reads and arrow scans. */
    suspend fun pipelineCard(raw: String, agent: String, blocked: Boolean, version: String?, ask: LoggedAsk?, read: suspend (Int) -> String?): Prompt? =
        pipelineRead(raw, agent, blocked, version, ask, read).first

    /** [pipelineCard] with the text it was read from: a tall dialog's is the rebuilt one, which the app confirms the card from. */
    suspend fun pipelineRead(raw: String, agent: String, blocked: Boolean, version: String?, ask: LoggedAsk?, read: suspend (Int) -> String?): Pair<Prompt?, String> {
        val claude = agent == "claude"
        var plain = sanitizeLivePaneText(stripUntrustedAnsi(raw))
        var parseText = when {
            claude -> sanitizeStyledLivePaneText(raw)
            isOpenCode(agent) || agent == "muse" -> raw
            else -> plain
        }
        var parsed = if (plain.isBlank()) null else detectPrompt(parseText, blocked, agent, version)
        if (parsed != null && claude && (
                (parsed.topOffScreen && (parsed.choices.isNotEmpty() || parsed.claudeAsk || claudeClippedAskReview(plain) != null)) ||
                (parsed.claudeAsk && claudeAskMissingHeader(plain))
            )) {
            val completed = completeTallDialogStyled(raw, blocked, version, ask = ask, read = read)
            if (completed != null && isVerifiedTallAsk(completed.plain)) {
                plain = completed.plain
                parseText = completed.styled ?: completed.plain
                parsed = detectPrompt(parseText, blocked, agent, version)
            }
        } else if (parsed?.claudeExitControl != true && isClippedDialogViewport(raw, agent) &&
            (parsed == null || parsed.terminalReview || parsed.topOffScreen)) {
            val rebuilt = completeClippedDialog(raw, blocked, agent, version, read)
            val recovered = if (rebuilt != raw) detectPrompt(rebuilt, blocked, agent, version)?.takeIf {
                (it.choices.isNotEmpty() && !it.terminalReview) || it.historyReviewOnly && it.terminalReview || it.recoveredClippedApproval
            } else clippedDialogReview(raw, agent)
            if (recovered != null) return recovered.forCard() to rebuilt
        }
        val card = parsed?.forCard()?.takeIf { it.terminalReview || it.choices.isNotEmpty() }
        if (claude) withLoggedAskReview(card, raw, ask)?.takeIf { it !== card }?.let { return it.forCard() to parseText }
        return (card ?: if (claude) claudeReviewPreview(plain, null) else null) to parseText
    }

    private fun alnum(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** Everything the card shows as text: question, parts, options (labels and descriptions). */
    fun cardText(p: Prompt): String = buildString {
        append(p.question).append(' ')
        p.shownParts().tabs.forEach { append(it.toString()).append(' ') }
        p.shownParts().blocks.forEach { append(it.text).append(' ') }
        p.choices.forEach { append(it.label).append(' ').append(it.description.orEmpty()).append(' ') }
    }

    /**
     * What of [c]'s expected.json the card lacks: "" when it shows the whole question text and every option
     * (compared on letters and digits only, so markdown marks and wrapping do not count), else what is missing.
     */
    fun missing(c: Capture, card: Prompt?): String? {
        val exp = c.expected?.let { org.json.JSONObject(it.readText()) } ?: return null
        if (card == null) return "no card"
        val text = alnum(cardText(card))
        val miss = mutableListOf<String>()
        // Only what the harness drew into what the app can read (the screen and the history read; the corpus's
        // script-computed "checks") can be asked of the card; the rest is listed by [unrecoverable].
        val checks = exp.optJSONObject("checks")
        val q = exp.optString("question_text")
        if (q.isNotBlank() && checks?.optBoolean("question_in_scrollback", true) != false && alnum(q) !in text) miss += "question"
        val opts = exp.optJSONArray("options")
        val seen = checks?.optJSONArray("options_in_scrollback")
        if (opts != null) for (i in 0 until opts.length()) {
            val o = opts.optString(i)
            if (seen?.optBoolean(i, true) != false && alnum(o) !in text) miss += "option \"$o\""
        }
        return miss.joinToString(", ")
    }

    /** What of [c]'s question the harness never drew where the app can read it ("" when nothing). */
    fun unrecoverable(c: Capture): String {
        val exp = c.expected?.let { org.json.JSONObject(it.readText()) } ?: return ""
        val checks = exp.optJSONObject("checks") ?: return ""
        val out = mutableListOf<String>()
        if (!checks.optBoolean("question_in_scrollback", true)) out += "question"
        val seen = checks.optJSONArray("options_in_scrollback")
        val opts = exp.optJSONArray("options")
        if (seen != null && opts != null) for (i in 0 until opts.length()) if (!seen.optBoolean(i, true)) out += "option \"${opts.optString(i)}\""
        return out.joinToString(", ")
    }

    const val CLIPPED_TITLE = "The start of this question is above the screen and not in the pane's history yet. The app keeps reading it."
    const val TOP_OFF_TITLE = "Claude question (top off screen)"

    fun verdict(p: Prompt?): String = when {
        p == null -> "NONE"
        p.question == CLIPPED_TITLE -> "CLIPPED"
        p.question == TOP_OFF_TITLE -> "TOPOFF"
        p.unreadQuestion -> "UNREAD"
        p.terminalReview -> "REVIEW"
        else -> "CARD"
    }
}
