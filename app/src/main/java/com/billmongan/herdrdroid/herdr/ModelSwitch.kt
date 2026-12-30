package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17 (the user, 2026-12-08: "model picker isn't in the three dot menu", "for all agents"): how each agent
 * changes its model, in one table. [Kind.ARG]: the command takes a model name ("/model opus"). [Kind.PICKER]:
 * the command opens a list the app reads and lists (captured for each, see VibeModels2215Test).
 * [Kind.TERMINAL]: the list cannot be stepped through safely from the phone, so it is answered in Terminal.
 * [Kind.GUIDED]: OpenCode's "/models": a searchable list; the app types a search, checks the first row, Enter.
 * [freeText]: a typed model name can be sent (ARG: as the command's argument; GUIDED: as the search).
 */
internal object ModelSwitch {
    enum class Kind { ARG, PICKER, TERMINAL, GUIDED }
    data class Support(val agent: String, val command: String, val kind: Kind, val freeText: Boolean, val confirmed: String)

    /** Per agent (by [ruleAgent]). [Support.confirmed] says where the command was confirmed. */
    private val table: Map<String, Support> = listOf(
        Support("claude", "/model", Kind.ARG, true, "slash list, one-tap presets, 2.2.15 captures"),
        Support("codex", "/model", Kind.PICKER, false, "2.2.15 live capture; /model takes no name"),
        Support("pi", "/model", Kind.PICKER, false, "2.2.15 live capture"),
        Support("omp", "/model", Kind.TERMINAL, false, "slash list; two-column browser, 2.2.15 note"),
        Support("opencode", "/models", Kind.GUIDED, true, "2.2.15 capture; 2.2.17 by hand on 2026-12-08"),
        Support("hermes", "/model", Kind.ARG, true, "2.2.15 captures (two-step picker); /model <name> is Hermes's own"),
        Support("grok", "/model", Kind.ARG, true, "2.2.15 note: /model then the name; not captured"),
        Support("copilot", "/model", Kind.ARG, true, "2.2.15 note: /model then the name; not captured"),
        Support("agy", "/model", Kind.PICKER, false, "2.2.15 live capture"),
        Support("kiro", "/model", Kind.PICKER, false, "2.2.15 live capture, Kiro 3.3.0 /help"),
        Support("vibe", "/model", Kind.PICKER, false, "2.2.15 live capture"),
        Support("muse", "/model", Kind.PICKER, false, "2.2.15 live capture"),
    ).associateBy { it.agent }

    /** The support for [agent] ("antigravity" and "gemini" are agy; any "opencode-name" is OpenCode), or null when unknown. */
    fun support(agent: String?): Support? {
        val key = when (val r = ruleAgent(agent)) { "antigravity", "gemini" -> "agy"; else -> r }
        return table[key]
    }

    fun knownAgents(): Set<String> = table.keys

    /** Why there is no model change for [agent], said in the menu. */
    fun unavailableReason(agent: String?): String = "Change model: not available for ${agent?.takeIf { it.isNotBlank() } ?: "this agent"}"

    private val NAME = Regex("""[A-Za-z0-9\[][A-Za-z0-9 ._/:@+()\[\]-]{0,99}""")

    /** The command a typed model [text] sends (ARG agents), or null (not a model name, or the agent takes none). */
    fun freeTextCommand(agent: String?, text: String): String? {
        val s = support(agent)?.takeIf { it.kind == Kind.ARG && it.freeText } ?: return null
        val t = text.trim()
        return if (NAME.matches(t)) s.command + " " + t else null
    }

    /** The search text OpenCode's "/models" list is given for [text], or null. */
    fun guidedQuery(text: String): String? = text.trim().takeIf { NAME.matches(it) }

    // ---- OpenCode's list -----------------------------------------------------------------------

    private val FOOTER_ROW = Regex("""\bctrl\+a\b|\bfavorite\s+ctrl\+f\b""")
    private val ESC_ROW = Regex("""^(\s*)(\S.*?)\s{3,}esc\s*$""")

    /** The search row of OpenCode's list ("Search models" or the typed search): its text starts at the list's left edge and ends in "esc". */
    private fun searchRow(lines: List<String>): Pair<Int, Int>? {
        for ((i, l) in lines.withIndex()) {
            val m = ESC_ROW.matchEntire(l) ?: continue
            return i to m.groupValues[1].length
        }
        return null
    }

    /** True when OpenCode's model list is open (a search row ending in "esc" and its footer). */
    fun openCodeListOpen(screen: String): Boolean {
        val lines = stripAnsi(screen).lines()
        return searchRow(lines) != null && lines.any { FOOTER_ROW.containsMatchIn(it) }
    }

    /** The search text typed in OpenCode's list, "" when empty or the list is not open. */
    fun openCodeQuery(screen: String): String {
        val lines = stripAnsi(screen).lines()
        val (i, _) = searchRow(lines) ?: return ""
        val q = ESC_ROW.matchEntire(lines[i])!!.groupValues[2]
        return if (q == "Search models") "" else q
    }

    /**
     * The models OpenCode's list shows, top to bottom: the rows between the search row and the footer, read at the
     * list's left edge. "Recent" and a provider's own heading (a row that another row ends with, like
     * "llmproxy (local)") are not models. Null when the list is not open.
     */
    fun openCodeRows(screen: String): List<String>? {
        val lines = stripAnsi(screen).lines()
        val (head, edge) = searchRow(lines) ?: return null
        val foot = lines.indexOfFirst { FOOTER_ROW.containsMatchIn(it) }
        if (foot <= head) return null
        val texts = lines.subList(head + 1, foot).map { r ->
            // The composer behind the list is further left (cut by the edge) and right (split off by its wide gap).
            r.drop(edge).split(Regex("""\s{3,}""")).firstOrNull().orEmpty().trim()
        }.filter { it.isNotBlank() && !it.all { c -> c in "┃│▀╹▪ " } }
        val headings = texts.filter { h -> texts.any { it != h && it.endsWith(" $h") } }.toSet() + setOf("Recent", "Favorites")
        return texts.filter { it !in headings }.distinct()
    }

    /** Whether the first listed row is [label], for the check before Enter. */
    fun firstRowIs(screen: String, label: String): Boolean =
        openCodeRows(screen)?.firstOrNull()?.equals(label.trim(), ignoreCase = true) == true

    // ---- The read-back ---------------------------------------------------------------------------

    enum class ReadBack { CONFIRMED, UNCHANGED, UNKNOWN }

    /**
     * Whether the model the pane now shows ([after], from [footerModel]) is [requested]. CONFIRMED when [after]
     * contains the requested name; UNCHANGED when it still equals [before] or shows anything else; UNKNOWN when
     * the agent shows no model line (never reported as changed). The model the pane already showed is never a
     * confirmation, even when its name sits inside the requested one (review M1).
     */
    fun readBack(requested: String, before: String?, after: String?): ReadBack {
        if (after.isNullOrBlank()) return ReadBack.UNKNOWN
        fun norm(s: String) = s.lowercase().replace(Regex("""[^a-z0-9]+"""), "")
        val want = norm(requested)
        if (before != null && norm(before) == norm(after)) return ReadBack.UNCHANGED
        if (want.isNotEmpty() && (norm(after).contains(want) || want.contains(norm(after)) && norm(after).length >= 4)) return ReadBack.CONFIRMED
        return ReadBack.UNCHANGED
    }

    fun readBackNote(agentName: String, requested: String, r: ReadBack, shown: String?): String = when (r) {
        ReadBack.CONFIRMED -> "$agentName is now on ${shown ?: requested}."
        ReadBack.UNCHANGED -> "Not changed: $agentName still shows ${shown ?: "its old model"}, not $requested. Check Terminal."
        ReadBack.UNKNOWN -> "Sent. $agentName shows no model line, so the app can't confirm the change."
    }
}

private val OPENCODE_VERSION_ROW = Regex("""^(?:⊙\s+\d+\s+MCP\s+/mcps\s+)?\d+\.\d+\.\d+(?:[-+][A-Za-z0-9.]+)?$""")

/** Last non-blank row of an OpenCode screen, skipping the version stamp, which may share its row with the MCP count. */
internal fun openCodeFooterRow(rows: List<String>): Int {
    val last = rows.indexOfLast { it.isNotBlank() }
    if (last > 0 && OPENCODE_VERSION_ROW.matches(rows[last].trim())) {
        return rows.subList(0, last).indexOfLast { it.isNotBlank() }
    }
    return last
}
