package com.billmongan.herdrdroid.herdr

import java.io.File

/**
 * 2.2.15 (the user, 2026-12-04: "Herdrdroid is doing a terrible job letting me hit question card buttons and rendering
 * them properly in chat view please fix for all agents"): the cross-harness card matrix. Every captured dialog in the
 * test resources (captures/, claudecorpus/, qcorpus/ through [QuestionCaptures], and screens/) is read as the app
 * reads it for the Chat card, and every button the card shows is followed to what it sends:
 *
 * - the route the tap takes ([AppViewModel.answerChoice]'s order: special rows, disabled rows, typed rows, keys);
 * - the keys, computed on the fresh read the answer path makes (the same text rules as `freshAnswerGuarded`);
 * - those keys applied to the capture's own screen by [Sim], which reads the rows, their numbers, letter keys and
 *   the highlight from the screen itself (cursor glyphs, reverse video), not from the parser, and says which row the
 *   keys land on.
 *
 * A row is a GAP when a button sends nothing (dead), its keys land on another row, the screen's highlight differs from
 * the card's, the fresh read no longer fits the card shown, or the blue (primary) button of an approval grants a
 * standing permission.
 */
internal object CardMatrix2215 {
    data class Source(val id: String, val agent: String, val raw: String, val blocked: Boolean,
        val capture: QuestionCaptures.Capture?)

    data class Row(val agent: String, val kind: String, val role: String, val id: String, val label: String,
        val route: String, val keys: String, val sim: String, val status: String, val why: String) {
        fun tsv() = listOf(agent, kind, role, id, label.replace('\t', ' ').replace('\n', ' ').take(90), route, keys, sim, status, why)
            .joinToString("\t")
    }

    private val SCREEN_AGENTS = mapOf("opencode-second" to "opencode")

    private fun res(name: String): File = File(checkNotNull(CardMatrix2215::class.java.getResource("/$name")).toURI())

    /** screens/<agent>/...: every .ansi, and every .txt with no .ansi of the same name. */
    fun screenSources(): List<Source> {
        val root = res("screens")
        val out = mutableListOf<Source>()
        root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
            val rel = f.relativeTo(root).path.replace(File.separatorChar, '/')
            val top = rel.substringBefore('/')
            if (top == "hermes-telegram" || top.startsWith("corpus-")) return@forEach
            val ok = f.name.endsWith(".ansi") || f.name.endsWith(".txt") && !File(f.parentFile, f.name.removeSuffix(".txt") + ".ansi").isFile
            if (!ok) return@forEach
            val agent = when {
                top.startsWith("update-") -> rel.split('/').let { s -> if (s.size > 2) s[1] else s.last().substringBefore('-') }
                else -> SCREEN_AGENTS[top] ?: top
            }
            val expect = File(f.parentFile, f.name.substringBeforeLast('.') + ".expect").takeIf { it.isFile }?.readText()
            val blocked = expect?.lines()?.firstOrNull { it.startsWith("blocked:") }?.substringAfter(':')?.trim()?.toBooleanStrictOrNull()
                // A screen of a working agent (its footer says "esc to interrupt", nothing waits) is read as Herdr reports
                // it, working; any other screen without an .expect as waiting on you.
                ?: !stripAnsi(f.readText()).lines().takeLast(4).any { "esc to interrupt" in it }
            out += Source("screens/" + rel.substringBeforeLast('.'), agent, f.readText(), blocked, null)
        }
        return out
    }

    fun sources(): List<Source> =
        QuestionCaptures.all().map { Source(it.id, it.agent, it.screen.readText(), true, it) } + screenSources()

    /** The card the Chat view shows for [s]. */
    suspend fun card(s: Source): Prompt? {
        // 2.2.15: the app parses a Vibe card from its styled live read (AppViewModel's styledCardRead), where the
        // reverse video is the highlight; a capture without styles falls back to the plain card.
        if (s.agent == "vibe" && '\u001B' in s.raw)
            detectPrompt(sanitizeLivePaneText(s.raw), s.blocked, "vibe", null)?.forCard()
                ?.takeIf { it.terminalReview || it.choices.isNotEmpty() }?.let { return it }
        return s.capture?.let { QuestionCaptures.card(it) }
            ?: QuestionCaptures.pipelineCard(s.raw, s.agent, s.blocked, null, null) { null }
    }

    /** The fresh read the answer path makes just before the keys (`freshAnswerGuarded`'s text rules). */
    fun fresh(raw: String, agent: String, shown: Prompt): Prompt? {
        if (shown.recoveredClaudeAsk || shown.recoveredClippedApproval) return shown
        val text = when {
            isOpenCode(agent) || shown.museQuota || shown.vibeRelease -> raw
            agent == "vibe" -> sanitizeLivePaneText(raw)
            agent == "claude" -> sanitizeStyledLivePaneText(raw)
            else -> sanitizeLivePaneText(stripUntrustedAnsi(raw))
        }.takeUnless { it.isBlank() } ?: return null
        if (agent == "pi") activePiQuestion(text, null)?.let { return it }
        val p = detectPrompt(text, true, agent, null)
        return if (agent == "claude" && p != null) withLoggedAskReview(p, text, null) ?: p else p
    }

    fun kind(p: Prompt): String {
        val k = when {
            p.terminalReview -> "review"
            p.claudeModelControl -> "model-picker"
            p.claudeExitControl -> "exit-dialog"
            p.updateAvailable || p.vibeRelease -> "update"
            p.codexHooksReview -> "hooks-review"
            p.museQuota -> "quota"
            p.museTrust || p.kiroStartupMigration -> "startup"
            p.hermesTypedClarify -> "clarify-typed"
            p.hermesClarify -> "clarify"
            p.hermesExpandCommand -> "expand-command"
            p.clipped -> "clipped-command"
            p.ompForm != null -> "form"
            p.ompAsk != null || p.openCodeForm || p.openCodeQuestionFrame != null || p.copilotAsk || p.grokAsk ||
                p.claudeAsk || p.codexQuestion -> "ask"
            p.copilotPermissionControl -> "permission-mode"
            p.ompApproval || p.openCodePermission || p.agyApproval || p.agyFileAccess || p.kiroOnceShortcuts -> "approval"
            p.choices.any { it.keys.startsWith("grok-privacy:") } -> "privacy"
            p.letterKeys -> "letter-menu"
            p.horizontal -> "button-row"
            p.choices.any { APPROVE.containsMatchIn(it.label) } -> "approval"
            else -> "menu"
        }
        return if (p.multi) "$k-multi" else k
    }

    private val APPROVE = Regex("""^\W*(yes|allow|approve|proceed|accept|run|trust|continue)\b""", RegexOption.IGNORE_CASE)
    private val DENY = Regex("""^\W*(no|deny|reject|cancel|don'?t|block|quit|exit|stop|skip)\b|\((?:esc)\b""", RegexOption.IGNORE_CASE)

    fun role(p: Prompt, c: Choice): String = when {
        blockedChoiceReason(c) != null -> "disabled"
        grantsStandingPermission(c.label) -> "approve-always"
        !p.hermesClarify && isCardTypedRow(p, c) || c.keys == OMP_STEER -> "typed"
        isCheckbox(c.label) -> "toggle"
        c.keys == OmpAsk.SUBMIT || c.label.trim().matches(Regex("""(?i)(submit|next|submit answers)""")) -> "submit"
        DENY.containsMatchIn(c.label) -> "deny"
        APPROVE.containsMatchIn(c.label) -> "approve-once"
        else -> "option"
    }

    /** Dialogs that show their highlight only in colour: a capture without styles cannot show where Enter goes. */
    private fun colourOnlyHighlight(p: Prompt, agent: String) =
        p.museQuota || p.vibeRelease || p.openCodePermission || agent == "vibe" || isOpenCode(agent) && p.horizontal

    /** Every row of the matrix for [s] (none when the screen has no answerable card). */
    suspend fun rows(s: Source): List<Row> {
        val shown = card(s) ?: return emptyList()
        val kind = kind(shown)
        if (shown.terminalReview || shown.choices.isEmpty())
            return listOf(Row(s.agent, kind, "terminal-keys", s.id, shown.question.take(60), "review", "", "", "OK", "read-only card: terminal keys"))
        val sim = Sim(s.raw)
        val fresh = fresh(s.raw, s.agent, shown)
        val chat = shown.hasNativeClaudeChatAnswer()
        val fits = fresh != null && (if (chat) claudeChatAnswerFits(shown, fresh) else cardAnswerStillFits(shown, fresh))
        val plainCapture = '\u001B' !in s.raw
        val out = mutableListOf<Row>()
        val rows = shown.answerRows()
        val shownRows = shownChoices(rows, shown.copilotAsk)
        val blue = cardPrimaryChoice(shown, shownRows)
        // 2.2.20: Junie's focus can be on "Chat about this", the row under the last one the card offers. [Sim] knows only the
        // offered rows and starts on the last, so the first Up, which goes there (seen live on 26.12.2), is left out.
        val onChatRow = shown.junieDialog && rows.none { it.keys == shown.selected }
        fun simmed(keys: List<String>) = if (onChatRow && keys.firstOrNull() == "up") keys.drop(1) else keys
        for (c in shownRows) {
            val role = role(shown, c)
            fun row(route: String, keys: List<String>?, simOut: String, status: String, why: String = "") =
                Row(s.agent, kind, role, s.id, c.label, route, keys?.joinToString(" ") ?: "", simOut, status, why)
            fun simRow(route: String, keys: List<String>, r: Sim.Result) {
                val ok = r.fail == null && r.landed == c.label
                val why = r.fail ?: if (!ok) "keys land on \"${r.landed?.take(40)}\", not \"${c.label.take(40)}\"" else ""
                // A capture without styles of a dialog that shows its highlight only in colour cannot be checked here.
                if (!ok && plainCapture && colourOnlyHighlight(shown, s.agent) && r.src.contains("hl:none"))
                    out += row(route, keys, r.describe(), "N/A", "plain capture of a colour-only highlight")
                else out += row(route, keys, r.describe(), if (ok) "OK" else "GAP", why)
            }
            // The primary (blue) button never grants a standing permission.
            if (c == blue && role == "approve-always" && shownRows.any { isRefusalLabel(it.label) } && !shown.claudeAsk && !shown.hermesClarify && !shown.copilotAsk && !shown.grokAsk && shown.ompAsk == null && !shown.codexQuestion) { out += row("primary", null, "", "GAP", "the blue button grants a standing permission"); continue }
            when {
                c.keys == OmpAsk.SUBMIT -> { out += row("omp-submit", null, "", "OK", "submits the read answers"); continue }
                shown.ompAsk != null && c.keys == "esc" && c.label == OmpAsk.CANCEL_LABEL -> { out += row("omp-cancel", listOf("esc"), "", "OK"); continue }
                // 2.2.15: a queued Codex question is answered by CodexQueuedQuestion.answer (shift+Left, a verified picker, a verified cursor, Enter).
                shown.codexQueued -> { out += row("codex-queued", null, "", "OK", "shift+Left, verified picker, verified cursor row, Enter"); continue }
                // 2.2.15: Grok's usage-limit notice: its one action sends Shift+x (Dismiss); nothing else is offered.
                s.agent == "grok" && c.keys == "X" && c.label == "Dismiss" -> { out += row("limit-dismiss", listOf("X"), "", "OK", "Shift+x closes the usage-limit notice"); continue }
                c.keys.startsWith("grok-privacy:") -> { out += row("grok-privacy", null, "", "OK", "types /privacy"); continue }
                cardChoiceBlockedReason(shown, c) != null -> { out += row("disabled", null, "", "OK", cardChoiceBlockedReason(shown, c)!!.take(70)); continue }
            }
            val typed = !shown.hermesClarify && isCardTypedRow(shown, c)
            if (!fits || fresh == null) {
                out += row(if (typed) "typed" else "keys", null, "", "GAP",
                    if (fresh == null) "the fresh read gives no card" else "the fresh read does not fit the card shown"); continue
            }
            val live = if (chat) fresh.answerRows().singleOrNull { it.keys == c.keys } ?: c else c
            if (typed) {
                if (shown.grokAsk) { out += row("grok-write-in", listOf("z"), "", "OK", "z opens the write-in row"); continue }
                // Oh My Pi's "type to deny and steer": the text goes straight into its approval box (answerTyped).
                if (live.keys == OMP_STEER) { out += row("typed-steer", null, "", "OK", "text typed into the approval box"); continue }
                // Oh My Pi's form: its text field and Skip go through answerOmpForm, which focuses the field itself.
                if (fresh.ompForm != null && live.keys in setOf(OmpAsk.FORM_EDIT, OmpAsk.FORM_SKIP)) {
                    out += row("omp-form-field", null, "", "OK", "answerOmpForm types into the form's ${if (live.keys == OmpAsk.FORM_EDIT) "field" else "Skip reply"}"); continue
                }
                val mk = moveKeys(fresh, live)
                if (mk == null) { out += row("typed", null, "", "GAP", "no keys reach the typed row (answerTyped refuses)"); continue }
                simRow("typed", mk, sim.run(rows, shown, c, simmed(mk.filter { it != "tab" }), endsOnMove = true)); continue
            }
            val ask = approveAllAsk(fresh, live)
            val keys = if (ask != null) ask.keys else menuKeys(fresh, live)
            // Oh My Pi's form: Enter submits it from its field or its Submit row (2.2.12, captured).
            if (fresh.ompForm != null && keys == listOf("enter") && live.keys == OmpAsk.FORM_SUBMIT) {
                out += row("omp-form-submit", keys, "", "OK", "Enter submits the form from ${fresh.selected}"); continue
            }
            if (keys == null) {
                val canType = cardMayTypeChoice(fresh, live) && !fresh.claudeAsk && fresh.claudeCheckboxAction == null &&
                    !fresh.guardedShortcutApproval && !fresh.hermesClarify && !fresh.museQuota && !fresh.openCodePermission &&
                    !fresh.openCodeForm && fresh.ompAsk == null && fresh.ompForm == null
                if (!canType) {
                    // OpenCode's permission confirm reads its live focus itself before any key.
                    if (ask != null && fresh.openCodePermission) { out += row("confirm-live-focus", null, "", "OK"); continue }
                    if (plainCapture && colourOnlyHighlight(shown, s.agent)) { out += row("dead", null, "", "N/A", "plain capture of a colour-only highlight"); continue }
                    out += row("dead", null, "", "GAP", ask?.reason ?: "no keys for this button"); continue
                }
                val text = listOf(live.keys) + if (live.pressEnter) listOf("enter") else emptyList()
                simRow("text", text, sim.run(rows, shown, c, text, typed = true)); continue
            }
            // 2.2.20: Junie's permission dialog names no Esc, but Esc denies it from any row (seen live on 26.12.2).
            if (shown.junieDialog && shown.escRejects && live.label == "Deny" && keys == listOf("esc")) {
                out += row("junie-deny", keys, "", "OK", "Esc denies the permission dialog"); continue
            }
            simRow(if (ask != null) "confirm-keys" else "keys", keys, sim.run(rows, shown, c, simmed(keys)))
        }
        return out
    }

    fun summary(rows: List<Row>): List<String> {
        val head = "harness\tkind\trole\tdialogs\tbuttons\tok\tgaps\tn/a"
        return listOf(head) + rows.groupBy { Triple(it.agent, it.kind, it.role) }.toSortedMap(compareBy({ it.first }, { it.second }, { it.third }))
            .map { (k, v) -> listOf(k.first, k.second, k.third, v.map { it.id }.distinct().size, v.size, v.count { it.status == "OK" },
                v.count { it.status == "GAP" }, v.count { it.status == "N/A" }).joinToString("\t") }
    }
}
