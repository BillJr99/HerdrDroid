package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17 (the user: "a hidden parser self-check page"): one pure read of a pane screen, for the page
 * opened by tapping the version row seven times in Settings. It runs each detector family the app
 * uses on a screen (the composer, the prompt and its options, the model chip, the status reason,
 * the draft and its region, and quota) and reports which detector matched, the line or region it
 * read and the value it produced. There is no UI and no state here: the page shows exactly what the
 * parsers decide, so a screen that reads wrong can be compared against the captures.
 */

/**
 * One detector's match. [detector] is the function name, [line] the 1-based row of the screen it
 * read (null when it reads a region or the whole screen), [region] the text it matched and [value]
 * what it produced. Any field is null when it does not apply.
 */
data class DetectorHit(
    val detector: String,
    val line: Int? = null,
    val region: String? = null,
    val value: String? = null,
)

/** The detectors that matched on one screen, by family. An empty family matched nothing. */
data class DetectorReport(
    val composer: List<DetectorHit> = emptyList(),
    val prompt: List<DetectorHit> = emptyList(),
    val model: List<DetectorHit> = emptyList(),
    val status: List<DetectorHit> = emptyList(),
    val draft: List<DetectorHit> = emptyList(),
    val quota: List<DetectorHit> = emptyList(),
) {
    val isEmpty: Boolean get() = composer.isEmpty() && prompt.isEmpty() && model.isEmpty() &&
        status.isEmpty() && draft.isEmpty() && quota.isEmpty()
}

/**
 * Every detector that matches [screen] for [agent], by family. [screen] is the pane's live read,
 * styles included, exactly as the app reads it; [agent] is the agent herdr reports for the pane.
 */
internal fun runDetectors(agent: String?, screen: String): DetectorReport {
    if (screen.isBlank()) return DetectorReport()
    val plain = stripAnsi(screen)
    return DetectorReport(
        composer = composerHits(agent, screen, plain),
        prompt = promptHits(agent, screen),
        model = modelHits(agent, plain),
        status = statusHits(agent, screen, plain),
        draft = draftHits(agent, screen, plain),
        quota = quotaHits(agent, screen, plain),
    )
}

private fun composerHits(agent: String?, screen: String, plain: String): List<DetectorHit> {
    val hits = mutableListOf<DetectorHit>()
    inputLineOf(screen, agent)?.let { line ->
        hits += DetectorHit("inputLineOf", composerLine(screen, line) ?: bestLine(screen, line), line, line)
    }
    val chips = composerFooterChips(screen)
    if (chips.isNotEmpty()) hits += DetectorHit(
        "composerFooterChips", bestLine(screen, chips.first()), chips.joinToString(" · "), chips.joinToString(" · "),
    )
    if (composerFooterSaysWorking(plain)) hits += DetectorHit(
        "composerFooterSaysWorking", bestLine(screen, "esc to interrupt"), "esc to interrupt", "working",
    )
    if (paneBoxEmpty(screen, agent)) hits += DetectorHit("paneBoxEmpty", null, null, "empty")
    return hits
}

private fun promptHits(agent: String?, screen: String): List<DetectorHit> {
    // The app's card path reads the live screen with its styles, so the self-check does the same.
    val p = detectPrompt(screen, blocked = true, agent) ?: return emptyList()
    val options = p.choices.joinToString(" | ") { it.label }
    val value = p.question + (if (options.isBlank()) "" else "  [$options]")
    val hit = DetectorHit("detectPrompt", bestLine(screen, p.question), p.question.take(120), value)
    val region = p.region
    return if (region.isNullOrEmpty()) listOf(hit) else listOf(
        hit,
        DetectorHit("detectPrompt.region", bestLine(screen, region.first()), region.joinToString("\n").take(120), null),
    )
}

private fun modelHits(agent: String?, plain: String): List<DetectorHit> {
    val hits = mutableListOf<DetectorHit>()
    footerModel(agent, plain)?.let { hits += DetectorHit("footerModel", bestLine(plain, it), it, it) }
    bannerModel(agent, plain)?.let { hits += DetectorHit("bannerModel", bestLine(plain, it), it, it) }
    headerModel(agent, known = null, screen = plain, terminalTitle = "")?.let {
        hits += DetectorHit("headerModel", bestLine(plain, it), it, it)
    }
    return hits
}

private fun statusHits(agent: String?, screen: String, plain: String): List<DetectorHit> {
    val hits = mutableListOf<DetectorHit>()
    val reason: Pair<String, String?> = when {
        agent.equals("claude", true) -> "claudeNeedsYouReason" to claudeNeedsYouReason(plain)
        agent.equals("codex", true) -> "codexNeedsYouReason" to codexNeedsYouReason(plain)
        agent.equals("copilot", true) -> "copilotNeedsYouReason" to
            (copilotNeedsYouReason(plain) ?: extraScreenNeedsYouReason(plain, agent))
        agent.equals("vibe", true) -> "vibeNeedsYouReason" to vibeNeedsYouReason(plain)
        isOpenCode(agent) -> "openCodeNeedsYouReason" to openCodeNeedsYouReason(plain)
        agent.equals("hermes", true) -> "hermesComposer" to hermesComposer(plain)?.let {
            if (it.waiting) "a prompt owns the composer" else if (it.busy) "a turn is running" else null
        }
        else -> "extraScreenNeedsYouReason" to extraScreenNeedsYouReason(plain, agent)
    }
    reason.second?.let { hits += DetectorHit(reason.first, bestLine(screen, it), null, it) }
    if (composerFooterSaysWorking(plain)) hits += DetectorHit(
        "composerFooterSaysWorking", bestLine(screen, "esc to interrupt"), "esc to interrupt", "working",
    )
    return hits
}

private fun draftHits(agent: String?, screen: String, plain: String): List<DetectorHit> {
    val hits = mutableListOf<DetectorHit>()
    paneDraftOf(screen, agent)?.let {
        hits += DetectorHit("paneDraftOf", composerLine(screen, it.text) ?: bestLine(screen, it.text), it.text.take(120), it.text)
    }
    draftRegion(screen, agent)?.let { region ->
        val rows = plain.lines()
        val text = region.mapNotNull { rows.getOrNull(it) }.joinToString("\n").trim()
        hits += DetectorHit("draftRegion", region.first + 1, text.take(120), "${region.first + 1}..${region.last + 1}")
    }
    return hits
}

private fun quotaHits(agent: String?, screen: String, plain: String): List<DetectorHit> {
    val hits = mutableListOf<DetectorHit>()
    val screenUsage = QuotaProfiles.forAgent(agent)?.screenUsage
    if (screenUsage != null) {
        val items = screenUsage.invoke(plain)
        if (items.isNotEmpty()) hits += DetectorHit(
            "screenUsage", bestLine(screen, items.first().label), items.first().label, items.joinToString(" | ") { it.label },
        )
    }
    if (usageScreenShown(agent, plain)) {
        hits += DetectorHit("usageScreenShown", bestLine(screen, "%"), null, "usage screen drawn")
        val frame = dismissibleUsageFrame(agent, plain)
        if (frame != null) {
            val items = parseQuota(frame.joinToString("\n"))
            if (items.isNotEmpty()) hits += DetectorHit(
                "parseQuota", bestLine(screen, items.first().label), items.first().label,
                items.joinToString(" | ") { "${it.label} ${it.usedPercent.toInt()}%" },
            )
        }
    }
    return hits
}

/** 1-based row of the line that shares the most words with [text], or null when no word matches. Ties go
 *  to the last (bottom) such row: the dialog, the footer and the usage screen a detector reads sit low
 *  on the screen, so a short value that also appears in an earlier transcript row points at the row the
 *  detector read. The composer rows use [composerLine] instead, so a later footer chip cannot take their
 *  match. */
private fun bestLine(screen: String, text: String): Int? {
    val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
    if (words.isEmpty()) return null
    var best = 0
    var bestScore = 0
    screen.lines().map { stripAnsi(it.replace("\r", "")) }.forEachIndexed { i, line ->
        val score = words.count { line.contains(it) }
        if (score >= bestScore) { bestScore = score; best = i + 1 }
    }
    return best.takeIf { bestScore > 0 }
}

/**
 * 1-based row of the last line that shares the most words with [text] and carries a prompt glyph, or
 * null when no such line matches. [inputLineOf] and [paneDraftOf] read the composer row; an earlier
 * transcript row and a later footer chip can hold the same words, and only the composer row has the
 * glyph.
 */
private fun composerLine(screen: String, text: String): Int? {
    val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
    if (words.isEmpty()) return null
    val glyph = Regex("""[❯›>]""")
    var best = 0
    var bestScore = 0
    screen.lines().map { stripAnsi(it.replace("\r", "")) }.forEachIndexed { i, line ->
        if (!glyph.containsMatchIn(line)) return@forEachIndexed
        val score = words.count { line.contains(it) }
        if (score >= bestScore) { bestScore = score; best = i + 1 }
    }
    return best.takeIf { bestScore > 0 }
}
