package com.billmongan.herdrdroid.herdr

// Muse's trust dialog (2.2.12) and Vibe's subagent wait and answered "Asked" blocks (2.2.15), moved out of Herdr.kt
// for its size budget (2.2.15 integration).

/**
 * 2.2.12: Muse's native workspace-trust dialog. Proven only by its whole frame in the last rows of the
 * screen: the heading "Do you trust this workspace?", its "Trusting allows ..." line, the two exact
 * options and the closing key hint. Only this Muse parser sets museTrust; the shared menu parser never does.
 */
internal fun detectMuseTrustDialog(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }.takeLast(14)
    val head = rows.indexOfLast { it.trim() == "Do you trust this workspace?" }
    if (head < 0) return null
    val frame = rows.drop(head)
    if (frame.none { it.trim().startsWith("Trusting allows project-local skills") }) return null
    if (frame.last().trim() != "Use Up/Down or 1/2, then Enter. Esc quits.") return null
    // The two native option rows must end immediately before the footer (blank rows ignored). The card is
    // built from those same two rows; nothing else in the frame may look like a choice or carry a focus marker.
    val body = frame.dropLast(1).dropLastWhile { it.isBlank() }
    if (body.size < 2) return null
    val optionRow = Regex("""^\s*([⟩❯›])?\s*(\d)\s+(\S.*)$""")
    val last = optionRow.matchEntire(body[body.size - 1]) ?: return null
    val first = optionRow.matchEntire(body[body.size - 2]) ?: return null
    fun text(m: MatchResult) = m.groupValues[3].trim().replace(Regex("""\s+"""), " ")
    if (first.groupValues[2] != "1" || text(first) != "Trust and continue") return null
    if (last.groupValues[2] != "2" || text(last) != "Quit") return null
    val marks = listOf(first, last).count { it.groupValues[1].isNotEmpty() }
    if (marks != 1) return null
    val others = body.dropLast(2)
    if (others.any { Regex("""^\s*([⟩❯›]|\d+[.)]?\s+\S)""").containsMatchIn(it) }) return null
    val question = others.lastOrNull { it.isNotBlank() }?.trim() ?: "Do you trust this workspace?"
    val selected = if (first.groupValues[1].isNotEmpty()) "1" else "2"
    return Prompt(
        question,
        listOf(Choice("Trust and continue", "1", false), Choice("Quit", "2", false)),
        selected,
        museTrust = true,
    )
}

/** Vibe's line while its main agent waits on subagents: "◷ Waiting for 1 subagent… (25m18s Esc/Ctrl+C to interrupt)". */
private val VIBE_SUBAGENT_WAIT = Regex("""^\s*\S?\s*Waiting for (\d+) subagents?\b""")

/** What the card says when Vibe is reported waiting but its main view shows no question, only a subagent wait (2.2.15). */
const val VIBE_SUBAGENT_WAIT_NOTE =
    "Vibe is waiting on a hidden subagent prompt: Open the pane. " +
        "Its main view shows only the subagent wait. The app presses Left once, which only navigates, to bring the prompt up; " +
        "if none shows, the subagent is still running and Vibe is not asking you anything. " +
        "A subagent's question or approval shows only in Vibe's subagent view (Ctrl+X, then s, choose the subagent, Enter; Esc returns)."

/** Whether [p] is the card for Vibe's bare subagent wait ([vibeSubagentWait]). */
internal fun isVibeSubagentWaitCard(p: Prompt?): Boolean = p != null && p.terminalReview && p.choices.isEmpty() && p.question == VIBE_SUBAGENT_WAIT_NOTE

/** Vibe's session browser, opened by Left on the main view: "↑↓/jk navigate  →/Enter open  ← folders". */
internal fun vibeSessionBrowser(plain: String): Boolean =
    plain.lines().any { Regex("""navigate\s+→/Enter\s+open\s+←\s+folders""").containsMatchIn(it) }

/** A session row marked "◎" (waiting for you) in the browser; the legend "◎ waiting for you" alone is not one. */
internal fun vibeBrowserWaitingSession(plain: String): Boolean =
    vibeSessionBrowser(plain) && plain.lines().any { "◎" in it && !Regex("""◎\s*waiting for you""").containsMatchIn(it) }

/** The card for a browser that shows a session waiting for you: only the pane can answer it. */
internal fun vibeWaitingSessionCard(plain: String, blocked: Boolean): Prompt? {
    if (!blocked || !vibeBrowserWaitingSession(plain)) return null
    val row = plain.lines().first { "◎" in it && !Regex("""◎\s*waiting for you""").containsMatchIn(it) }
    return Prompt("A Vibe session is waiting for you: Open the pane to answer it there.", emptyList(), region = listOf(row.trim()), terminalReview = true)
}

/**
 * 2.2.15: herdr's wait on a Vibe pane whose main view shows only "Waiting for N subagent" (the newest status row, nothing
 * under it but the input box): a card that says where any question would be, so no wait shows without a card.
 */
internal fun vibeSubagentWait(plain: String, blocked: Boolean): Prompt? {
    if (!blocked) return null
    val lines = plain.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
    val at = lines.indexOfLast { VIBE_SUBAGENT_WAIT.containsMatchIn(it) }
    if (at < 0 || at < lines.size - 6) return null
    // Only Vibe's input chrome under it: the model rule, the "> " input row, the rule, the sessions footer.
    val chrome = Regex("""^\s*([─━]|>|←|Tip:)""")
    if (lines.drop(at + 1).any { !chrome.containsMatchIn(it) }) return null
    return Prompt(VIBE_SUBAGENT_WAIT_NOTE, emptyList(), region = listOf(lines[at].trim()), terminalReview = true)
}

/**
 * 2.2.15: [plain] with each Vibe "Asked" block that is already over blanked: one whose rows end in Vibe's refusal
 * ("└ Error: Only the main agent can ask the user a question"), or one the agent went on after (any later row that
 * is not Vibe's input box). A pending question is drawn as Vibe's own dialog, not as an "Asked" row.
 */
internal fun vibeAnsweredAsks(plain: String): String {
    val lines = plain.lines().toMutableList()
    val asked = Regex("""^\s{0,2}[⏷⏵▾▸•●]?\s*Asked\b""")
    val chrome = Regex("""^\s*([─━]|>|←|Tip:)""")
    var changed = false
    var i = 0
    while (i < lines.size) {
        if (!asked.containsMatchIn(lines[i])) { i++; continue }
        // The block: the Asked row and the indented rows under it.
        var end = i + 1
        while (end < lines.size && (lines[end].isBlank() || lines[end].startsWith("  ") && !asked.containsMatchIn(lines[end]))) end++
        val block = lines.subList(i, end).toList()
        val refused = block.any { it.contains("Only the main agent can ask the user a question", ignoreCase = true) }
        val wentOn = lines.drop(end).any { it.isNotBlank() && !chrome.containsMatchIn(it) }
        if (refused || wentOn) { for (k in i until end) lines[k] = ""; changed = true }
        i = end
    }
    return if (changed) lines.joinToString("\n") else plain
}


/**
 * 2.2.15 (the user, 2026-12-05: Grok showed "blocked" with no way to clear it): Grok's usage-limit dialog ("You hit your
 * weekly limit." with "Upgrade tier / Buy more credits / Try Again" and the footer "Shift+x:dismiss") is a notice, not
 * a question. Its one card action is Dismiss, which sends Shift+x. Upgrade, Buy and Try Again are never offered, so
 * their digits are never sent; Esc and Ctrl+C do not close it.
 */
internal fun grokLimitNotice(plain: String, agent: String?): Prompt? {
    if (!agent.equals("grok", true)) return null
    val rows = grokLimitRows(plain)
    val head = Regex("""You hit your (\w+ )?limit\b""", RegexOption.IGNORE_CASE)
    // herdr's blocked flag is not reliable for this dialog (Grok shows it while herdr says done), so the screen decides:
    // the headline together with the Upgrade and Buy rows is the dialog.
    if (rows.none { head.containsMatchIn(it) } || !grokOffersOnScreen(rows)) return null
    // Whatever the footer shows (Shift+x is listed in one footer and works in both), this dialog never falls through to
    // the menu parser: its rows 1 (Upgrade tier) and 2 (Buy more credits) must never become buttons.
    val region = rows.filter { r -> val l = r.lowercase()
        "limit" in l || "shift+x" in l || "tab:" in l || "upgrade" in l || "buy more" in l || "try again" in l }.take(8)
    return Prompt("grok hit its usage limit", listOf(Choice("Dismiss", "X", false)), letterKeys = true, limitNotice = true, region = region)
}

private fun grokLimitRows(plain: String) =
    plain.lines().map { it.trim().trim('│', '┃', ' ').trim() }.filter { it.isNotEmpty() }.takeLast(30)

private fun grokOffersOnScreen(rows: List<String>) =
    rows.any { Regex("""Upgrade tier|Buy more credits""", RegexOption.IGNORE_CASE).containsMatchIn(it) }

/** True when the screen shows Grok's Upgrade or Buy rows: no generic option parser may make buttons from it. */
internal fun grokLimitOffersShown(plain: String): Boolean = grokOffersOnScreen(grokLimitRows(plain))

private val AGY_PRO_LIMIT_HEAD = Regex(
    """You(?:'ve| have) reached your Google AI(?: Pro| Ultra)? quota limit\.?(?:\s*Resets\s+([^.\n]+?))?\.?\s*$""",
    RegexOption.IGNORE_CASE,
)
private val AGY_LIMIT_ROW = Regex("""^\s*([❯>›])?\s*(\d+)[.)]\s+(.+?)\s*$""")
private val AGY_LIMIT_KNOWN_LABEL = Regex("""^(?:upgrade|add\s+ai\s+credits|switch\s+model|not\s+now)\b""", RegexOption.IGNORE_CASE)
private val AGY_LIMIT_SAFE_LABEL = Regex("""^(?:switch\s+model|not\s+now)\b""", RegexOption.IGNORE_CASE)
private val AGY_USER_PROMPT_ROW = Regex("""^\s*[❯>›]\s+\S""")

private fun agyLimitTail(plain: String): List<String> {
    val rows = plain.lines().map { it.trim().trim('│', '┃', ' ').trim() }.filter { it.isNotEmpty() }.takeLast(30)
    // Ignore stale limit menus above a later user prompt.
    var start = 0
    for (i in rows.indices.reversed()) {
        val row = rows[i]
        if (AGY_USER_PROMPT_ROW.containsMatchIn(row)) {
            val menu = AGY_LIMIT_ROW.matchEntire(row)
            if (menu == null || !AGY_LIMIT_KNOWN_LABEL.containsMatchIn(menu.groupValues[3])) {
                start = i + 1
                break
            }
        }
    }
    return rows.drop(start)
}

/** True when Antigravity's Google AI Pro/Ultra limit menu or purchase rows sit at the bottom of the screen. */
internal fun agyLimitOffersShown(plain: String): Boolean {
    val rows = agyLimitTail(plain)
    if (rows.any { AGY_PRO_LIMIT_HEAD.containsMatchIn(it) }) return true
    val labels = rows.mapNotNull { AGY_LIMIT_ROW.matchEntire(it)?.groupValues?.get(3)?.trim() }
    return labels.any { it.equals("Upgrade", ignoreCase = true) } &&
        labels.any { it.contains("AI credits", ignoreCase = true) }
}

/**
 * 2.3.8 (hd238-agy-5h-quota): Antigravity's Google AI Pro/Ultra quota-limit menu ("You've/You have reached your
 * Google AI Pro quota limit. Resets H:MM [AM/PM]." with "1. Upgrade / 2. Add AI credits / 3. Switch model / 4. Not now").
 * Offers only Switch model and Not now with their real row numbers and captured cursor, never Upgrade or Add AI credits.
 */
internal fun agyLimitNotice(plain: String, agent: String?): Prompt? {
    if (agent?.let(::canonicalAgent) != "agy") return null
    val rows = agyLimitTail(plain)
    val headIdx = rows.indexOfLast { AGY_PRO_LIMIT_HEAD.containsMatchIn(it) }
    val headMatch = if (headIdx >= 0) AGY_PRO_LIMIT_HEAD.find(rows[headIdx]) else null
    val menuRows = (if (headIdx >= 0) rows.drop(headIdx + 1) else rows).mapNotNull { AGY_LIMIT_ROW.matchEntire(it) }
    val selected = menuRows.firstOrNull { it.groupValues[1].isNotEmpty() }?.groupValues?.get(2)
    val safeChoices = menuRows.mapNotNull { m ->
        val label = m.groupValues[3].trim()
        if (AGY_LIMIT_SAFE_LABEL.containsMatchIn(label)) Choice(label, m.groupValues[2], false) else null
    }
    if (headMatch == null && safeChoices.isEmpty()) return null
    val groupName = footerModel("agy", plain)?.let(::quotaGroupOfModel)?.let(::quotaGroupName)
    val base = headMatch?.value?.trim()?.trimEnd('.') ?: "Google AI quota limit reached"
    val question = if (groupName != null) "$groupName: $base" else base
    val region = buildList {
        if (headIdx >= 0) add(rows[headIdx])
        menuRows.forEach { add(it.value.trim()) }
    }.take(8)
    return Prompt(question, safeChoices, selected = selected, limitNotice = true, region = region)
}

/**
 * "0% left" after a usage window's name: Muse's "5h: 0% left", Codex's "Weekly limit: [...] 0% left", Antigravity's
 * "Gemini Week 0% left". 2.2.18: a bare "0% left" in text (a relayed message naming "usageLimitScreen 0% left") is not one.
 */
private const val WINDOW_ZERO_LEFT = """(?:\b\d+h(?:\s+limit)?|\bweek(?:ly)?(?:\s+limit)?)\s*:?\s*(?:\[[^\]]*]\s*)?\b0% left\b"""

/**
 * 2.2.15 (the user: the app sent Grok a notice while it was out of credits and the dialog reopened): the screen of an
 * agent that has run out of usage, from the markers in the fixtures (Grok's "Weekly limit left: 0%" status or limit
 * dialog, Kiro's monthly limit, Muse's "usage limit was reached" or "0% left", Claude's and Codex's banners). The
 * label names it. Only the last rows are read, so history above the box does not count.
 */
internal fun usageLimitScreen(screen: String): String? {
    val rows = stripAnsi(screen).lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(24)
    val flat = rows.joinToString("\n")
    return when {
        Regex("""Weekly limit left:\s*0%""", RegexOption.IGNORE_CASE).containsMatchIn(flat) -> "weekly limit reached"
        Regex("""You hit your (\w+ )?limit\b""", RegexOption.IGNORE_CASE).containsMatchIn(flat) && flat.contains("Upgrade tier") -> "usage limit reached"
        Regex("""You(?:'ve| have) reached your Google AI(?: Pro| Ultra)? quota limit""", RegexOption.IGNORE_CASE).containsMatchIn(flat) -> "quota limit reached"
        Regex("""5\s*-?\s*hour\b.*?\busage\s+limit\s+reached""", RegexOption.IGNORE_CASE).containsMatchIn(flat) -> "5-hour usage limit reached"
        Regex("""reached your monthly (premium request )?usage limit""", RegexOption.IGNORE_CASE).containsMatchIn(flat) -> "monthly limit reached"
        Regex("""Usage exhausted|usage limit was reached|$WINDOW_ZERO_LEFT""", RegexOption.IGNORE_CASE).containsMatchIn(flat) -> "usage exhausted"
        Regex("""Claude usage limit reached|You've hit your usage limit|reached your usage limit""", RegexOption.IGNORE_CASE).containsMatchIn(flat) -> "usage limit reached"
        else -> null
    }
}
