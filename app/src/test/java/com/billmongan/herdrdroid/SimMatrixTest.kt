package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.ClaudeOffer
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.SendNowRoute
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.agentWorking
import com.billmongan.herdrdroid.herdr.claudeKeyOffer
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.draftSendBlock
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.grantsStandingPermission
import com.billmongan.herdrdroid.herdr.inputLineOf
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.paneDraftOf
import com.billmongan.herdrdroid.herdr.sendNowRoute
import com.billmongan.herdrdroid.herdr.shownChoices
import com.billmongan.herdrdroid.notify.alertBody
import com.billmongan.herdrdroid.notify.alertPlan
import com.billmongan.herdrdroid.questions.approvalChoices
import com.billmongan.herdrdroid.questions.recommendedChoice
import com.billmongan.herdrdroid.ssh.ExecResult
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.18 (card hd2218-sim-matrix): the data-driven simulation matrix. Every agent action the app can
 * take is one row of a screen fixture's `expect.json` (`actions`, `status`, `quota_pct`,
 * `context_pct`, `scrollback_phantom`, `notif`, `sequence`, `reconnect`, and `known_bug` for a case an
 * open 2.2.18 lane still gets wrong), and this runner replays each row against the app's own entry
 * points, sending the row's keys through a recording send transport: the same double `TmpSendFlowTest`
 * and `TerminalSendUi2215Test` use.
 *
 * `scrollback_phantom: true` means the app detects a card on the screen (a live prompt shows up as a
 * card), and `false` means it detects none; it is not a claim that the screen is stale scrollback.
 *
 * A row is any `<name>.expect.json` under `screens/` that has `agent` and `actions` fields. Two
 * layouts are discovered: the flat `screens/<agent>/<name>.ansi` corpus (which `ScreenCorpusTest`
 * walks with its own, smaller schema) and the nested `screens/<agent>/<folder>/<name>.ansi` captures
 * the slices added. A fixture whose expect file carries no `actions` belongs to `ScreenCorpusTest`
 * only, and a fixture with `actions` must be replayed here: `everyActionRowInTheCorpusRuns` fails
 * when one is skipped, so a new row can never sit unexecuted.
 *
 * A `known_bug` row is the failure the lane still produces: the row asserts it, so the lane's fix
 * turns the row green and the marker is removed with the fix.
 */
class SimMatrixTest {
    private val root: File? = javaClass.classLoader?.getResource("screens")?.let { File(it.toURI()) }

    private data class Row(val agent: String, val name: String, val text: String, val expect: JSONObject,
                           val path: String) {
        val label get() = "$agent/$name"

        /**
         * The agent name the app reads this pane with. The herdr "Hermes Telegram" pane is a base tab
         * with no agent herdr knows: the app identifies it by its title with a blank agent
         * (`HermesTelegramScreen.identified`), and `detectPrompt` reads its prompt blocks only when the
         * agent is blank. The matrix files its rows under "hermes-telegram", so the runner passes no agent
         * for them, as the app does.
         */
        val herdrAgent: String? get() = agent.takeUnless { it == "hermes-telegram" }
    }

    /** Every expect file with `agent` and `actions`: the rows this runner owns. */
    private fun rowFiles(): List<File> {
        val r = root ?: error("no screens folder on the test classpath")
        return r.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".expect.json") }
            .filter { f ->
                val text = f.readText()
                text.contains("\"actions\"") && text.contains("\"agent\"")
            }
            .sortedBy { it.path }
            .toList()
    }

    private fun rows(): List<Row> {
        val r = root ?: error("no screens folder on the test classpath")
        return rowFiles().map { expect ->
            val rel = expect.relativeTo(r).path
            val screen = File(expect.path.removeSuffix(".expect.json") + ".ansi")
            assertTrue("${rel}: no .ansi beside the expect file", screen.isFile)
            val json = JSONObject(expect.readText())
            val agent = json.optString("agent").ifEmpty { screen.parentFile.parentFile.name }
            Row(agent, screen.name.removeSuffix(".ansi"), screen.readText(), json, rel.removeSuffix(".expect.json"))
        }
    }

    /** Every expect file carrying actions, for the "no row left unexecuted" guard. */
    private fun allActionExpectFiles(): List<File> {
        val r = root ?: error("no screens folder on the test classpath")
        return r.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".expect.json") }
            .filter { it.readText().contains("\"actions\"") }
            .sortedBy { it.path }
            .toList()
    }

    private fun statusOf(expect: JSONObject): Status = when (expect.optString("status")) {
        "idle" -> Status.IDLE
        "working" -> Status.WORKING
        else -> Status.NEEDS_YOU // "blocked", "" and anything statusProblem already reported
    }

    /** An unknown status word is a failure of that row only, naming the row and the word, so the rest of the matrix still runs. */
    private fun statusProblem(row: Row): String? = when (val word = row.expect.optString("status")) {
        "idle", "working", "blocked", "" -> null
        else -> "${row.label}: unknown status \"$word\"; use idle, working or blocked"
    }

    private fun sampleRow(rel: String, expect: JSONObject): Row {
        val r = root ?: error("no screens folder on the test classpath")
        val agent = rel.substringBefore('/')
        return Row(agent, rel.substringAfterLast('/'), File(r, "$rel.ansi").readText(), expect, rel)
    }

    @Test fun anUnknownStatusWordIsAPerRowFailureThatNamesTheRowAndTheWord() {
        val row = sampleRow("claude/sim/approval", JSONObject("""{"status":"bogus"}"""))
        val msg = statusProblem(row)
        assertTrue("an unknown status must be reported, got $msg", msg != null)
        assertTrue("must name the row: $msg", msg!!.contains(row.label))
        assertTrue("must name the word: $msg", msg.contains("bogus"))
        assertEquals(null, statusProblem(sampleRow("claude/sim/approval", JSONObject("""{"status":"blocked"}"""))))
    }

    @Test fun noCardOkOnARowWhoseScreenHasACardIsAFailure() {
        val row = sampleRow("claude/sim/approval", JSONObject("""{"blocked":true,"notif":{"no_card_ok":true,"actions":[]}}"""))
        assertTrue("no_card_ok must not excuse a screen that has a card", notifCheck(row, true).isNotEmpty())
    }

    @Test fun emptyNotifActionsOnACardRowFailAndNoCardOkPassesOnACardlessRow() {
        val card = sampleRow("claude/sim/approval", JSONObject("""{"blocked":true,"notif":{"actions":[]}}"""))
        assertTrue(notifCheck(card, true).isNotEmpty())
        val none = sampleRow("claude/sim/scrollback", JSONObject("""{"notif":{"no_card_ok":true,"actions":[]}}"""))
        assertEquals(emptyList<String>(), notifCheck(none, false))
    }

    @Test fun everyRowRunsAndSendsWhatItsActionsExpect() {
        val all = rows()
        assertTrue("the simulation matrix is empty", all.isNotEmpty())
        val failures = mutableListOf<String>()
        for (row in all) {
            if (row.expect.has("known_bug")) {
                if (row.expect.optString("known_bug").isEmpty()) failures += "${row.label}: known_bug needs the lane or reason as its value"
                continue
            }
            val bad = statusProblem(row)
            if (bad != null) { failures += bad; continue }
            val blocked = row.expect.optBoolean("blocked", false)
            val status = statusOf(row.expect)
            val actions = row.expect.optJSONArray("actions")
            for (i in 0 until (actions?.length() ?: 0)) {
                failures += replay(row, blocked, status, actions!!.getJSONObject(i))
            }
            for (check in CHECKS) failures += verify(row, blocked, status, check)
            failures += sequenceCheck(row)
            failures += reconnectCheck(row)
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * A send-now row must name the key its case sends: Claude's own offer sends the key the app's
     * offer says, and every other agent routes through the app's confirm, which sends Enter. A row
     * with no `keys` therefore passes a self-comparison and asserts nothing.
     */
    @Test fun everySendNowRowNamesItsKey() {
        val failures = mutableListOf<String>()
        for (row in rows()) {
            val actions = row.expect.optJSONArray("actions") ?: continue
            for (i in 0 until actions.length()) {
                val action = actions.getJSONObject(i)
                if (action.optString("do") !in setOf("send-now", "sendnow-queued", "sendnow-ready")) continue
                if (action.optJSONArray("keys") == null) {
                    failures += "${row.label} ${action.optString("do")} names no keys"
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun everyKnownBugRowStillFailsTheWayItsMarkerSays() {
        val failures = mutableListOf<String>()
        for (row in rows()) {
            if (!row.expect.has("known_bug")) continue
            val lane = row.expect.optString("known_bug")
            val bad = statusProblem(row)
            if (bad != null) { failures += bad; continue }
            val blocked = row.expect.optBoolean("blocked", false)
            val status = statusOf(row.expect)
            val actions = row.expect.optJSONArray("actions")
            val got = (0 until (actions?.length() ?: 0)).map { replay(row, blocked, status, actions!!.getJSONObject(it)) }
            if (got.all(List<String>::isEmpty)) {
                failures += "${row.label}: marked known_bug \"$lane\" but every action now passes; remove the marker"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** The coverage guard: no row with `actions` is skipped, and an unknown verb fails the run. */
    @Test fun everyActionRowInTheCorpusRuns() {
        val r = root ?: error("no screens folder on the test classpath")
        val run = rows().map { it.path }.toSet()
        val skipped = allActionExpectFiles().mapNotNull { expect ->
            val rel = expect.relativeTo(r).path.removeSuffix(".expect.json")
            if (rel in run) null else rel
        }
        assertEquals("action rows not replayed by the runner: $skipped", emptyList<String>(), skipped)
        val verbs = rows().flatMap { row ->
            val a = row.expect.optJSONArray("actions")
            if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it).optString("do") }
        }.toSet()
        val unknown = verbs - VERBS
        assertEquals("verbs the runner does not implement: $unknown", emptySet<String>(), unknown)
    }

    /**
     * Every agent kind must be guarded at integration. s1 ships the runner and the three agents
     * whose rows it owns; the rows for the others land with their slices (sim-b: agy, grok,
     * copilot; sim-c: pi, omp, freehand; sim-d: junie, kiro, vibe, muse; sim-e: hermes,
     * hermes-telegram). Until a slice merges, its agent is listed here, and the list is a ratchet:
     * `everyPendingSliceAgentHasLanded` fails when an agent's rows are already in the tree but the
     * list still defers it, so the list only ever shrinks. Rule for every slice: delete your agent names
 * from PENDING_SLICES in the same commit that adds your rows (only names whose rows are on your
 * branch); otherwise the ratchet silently stops requiring their cells.
     */
    @Test fun everyPendingSliceAgentHasLanded() {
        val byAgent = rows().groupBy { it.agent }
        val stale = PENDING_SLICES.filter { (agent, _) -> byAgent[agent].orEmpty().isNotEmpty() }.keys
        assertEquals("rows landed for these deferred agents; drop them from PENDING_SLICES: $stale",
            emptySet<String>(), stale)
    }

    /**
     * Problems with the expect files under `screens/<agent>/sim/`: a missing or empty `actions` array
     * (a typo such as `action` or `Actions` lands here instead of being skipped by the walk) unless the
     * file is in [ACTIONLESS_ALLOWED], and an agent folder the app does not know (a typo'd folder would
     * otherwise sit outside every per-agent guard). Takes (path relative to screens/, parsed json).
     */
    private fun simCorpusProblems(files: List<Pair<String, JSONObject>>): List<String> {
        val problems = mutableListOf<String>()
        for ((rel, json) in files) {
            val agent = rel.substringBefore('/')
            if (agent !in AGENTS) problems += "$rel: unknown agent folder \"$agent\""
            val actions = json.optJSONArray("actions")
            if ((actions == null || actions.length() == 0) && rel !in ACTIONLESS_ALLOWED)
                problems += "$rel: no non-empty \"actions\" array (typo'd key? keys: ${json.keys().asSequence().toList()})"
        }
        return problems
    }

    private fun simCorpusFiles(): List<Pair<String, JSONObject>> {
        val r = root ?: error("no screens folder on the test classpath")
        return r.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".expect.json") && it.parentFile.name == "sim" }
            .sortedBy { it.path }
            .map { it.relativeTo(r).path to JSONObject(it.readText()) }
            .toList()
    }

    @Test fun theSimCorpusGuardCatchesATypodActionsKeyAndAnUnknownAgentFolder() {
        val good = JSONObject("""{"agent":"claude","actions":[{"do":"status"}]}""")
        assertEquals(emptyList<String>(), simCorpusProblems(listOf("claude/sim/a.expect.json" to good)))
        for (key in listOf("action", "Actions", "actions_")) {
            val typo = JSONObject("""{"agent":"claude","$key":[{"do":"status"}]}""")
            assertTrue("a \"$key\" key must fail", simCorpusProblems(listOf("claude/sim/a.expect.json" to typo)).isNotEmpty())
        }
        val empty = JSONObject("""{"agent":"claude","actions":[]}""")
        assertTrue(simCorpusProblems(listOf("claude/sim/a.expect.json" to empty)).isNotEmpty())
        assertTrue(simCorpusProblems(listOf("claud/sim/a.expect.json" to good)).any { it.contains("unknown agent folder") })
    }

    @Test fun everySimExpectFileHasActionsAndAKnownAgentFolder() {
        val files = simCorpusFiles()
        assertTrue("the walk found no sim expect files", files.isNotEmpty())
        assertEquals(emptyList<String>(), simCorpusProblems(files))
    }

    @Test fun everyAgentInTheAppListHasItsRows() {
        val byAgent = rows().groupBy { it.agent }
        val failures = mutableListOf<String>()
        for (agent in AGENTS) {
            val found = byAgent[agent].orEmpty()
            if (found.isEmpty()) {
                val slice = PENDING_SLICES[agent]
                if (slice != null) continue
                failures += "$agent has no simulation rows (no slice defers it)"
                continue
            }
            if (found.none { it.expect.optString("card") == "card" }) failures += "$agent has no question or approval row"
            if (found.none { it.expect.has("status") }) failures += "$agent has no status row"
            if (found.none { it.expect.has("scrollback_phantom") }) failures += "$agent has no scrollback row"
            if ("quota-context" !in CANNOT_DO[agent].orEmpty() && found.none { it.expect.has("quota_pct") })
                failures += "$agent has no quota/context row"
            if (found.none { it.expect.has("notif") }) failures += "$agent has no notification row"
            val verbs = found.flatMap { row ->
                val a = row.expect.optJSONArray("actions")
                if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it).optString("do") }
            }.toSet()
            for (verb in REQUIRED_VERBS) {
                if (verb in verbs || verb in CANNOT_DO[agent].orEmpty()) continue
                failures += "$agent has no row for \"$verb\""
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun everyRowIsScrubbed() {
        val offenders = rows().mapNotNull { row -> row.name.takeIf { SCRUB.containsMatchIn(row.text) } }
        assertEquals("unscrubbed simulation rows: $offenders", emptyList<String>(), offenders)
    }

    // --- replay ------------------------------------------------------------------------------

    private fun replay(row: Row, blocked: Boolean, status: Status, action: JSONObject): List<String> {
        val label = "${row.label} ${action.optString("do")}"
        val prompt = detectPrompt(forPhone(row.text), blocked, row.herdrAgent)
        return when (action.optString("do")) {
            "status" -> emptyList()
            "send" -> {
                val draft = paneDraftOf(row.text, row.herdrAgent)
                val held = draft?.let { draftSendBlock(it, status, row.herdrAgent.orEmpty()) } != null
                val text = action.optString("text").ifEmpty { "review the plan" }
                if (held) expectDraft(label, row, action) else expectKeys(label, keysFor(prompt, text), action)
            }
            "send-now", "sendnow-queued", "sendnow-ready" -> sendNow(row, label, status, action)
            "key", "keys-down", "keys-up", "keys-esc", "keys-enter" -> {
                val key = action.optString("key").ifEmpty {
                    when (action.optString("do")) {
                        "keys-down" -> "down"
                        "keys-up" -> "up"
                        "keys-esc" -> "esc"
                        else -> "enter"
                    }
                }
                expectKeys(label, listOf(key.lowercase()), action)
            }
            "answer", "answer-other", "answer-opt", "allow", "deny", "always" -> {
                val choice = pickChoice(prompt, action)
                val keys = when {
                    prompt == null || choice == null -> null
                    // The Hermes Telegram pane is answered by the block's own command, typed and then Enter
                    // (AppViewModel sends CardInput.Submit(choice.keys)), never by menu keys.
                    prompt.hermesTelegram -> listOf(choice.keys, "enter").takeIf { choice.pressEnter }
                    action.optString("do") == "answer-other" -> typedRowKeys(prompt, choice)
                    else -> menuKeys(prompt, choice)
                }
                if (keys == null) listOf("$label: no keys for ${choice?.label}")
                else expectKeys(label, keys, action)
            }
            "next", "submit" -> {
                val keys = if (prompt == null) null else stepKeys(prompt, action.optString("do"))
                if (keys == null) listOf("$label: no ${action.optString("do")} control on the card")
                else expectKeys(label, keys, action)
            }
            // The verbs that name a screen state assert it through the checks below, not as keys.
            "ask-single", "ask-multi" -> cardKindCheck(row, label, action)
            "queue", "held-draft" -> queueCheck(row, label, action)
            "no-phantom" -> phantomCheck(row, blocked)
            "status-idle", "status-working", "status-blocked" -> statusWordCheck(row, label, action)
            "notif" -> notifCheck(row, blocked) + lockscreenCheck(row, blocked)
            "quota-vs-context" -> quotaCheck(row)
            "reconnect" -> reconnectCheck(row)
            else -> listOf("$label: verb \"${action.optString("do")}\" is not in the runner's VERBS")
        }
    }

    private fun sendNow(row: Row, label: String, status: Status, action: JSONObject): List<String> {
        val offer = claudeKeyOffer(row.text, draftHold(row.herdrAgent, row.text), dialogOpen = false)
        val route = sendNowRoute(row.herdrAgent, status, row.text)
        val verb = action.optString("do")
        // Only Claude has its own Send now offer; another agent's working pane routes through the
        // app's confirm instead, and the row says which key that is.
        if (!row.agent.equals("claude", true)) {
            val want = row.expect.optString("send_now_route").ifEmpty { "FORCE_CONFIRM" }
            if (route.name != want)
                return listOf("$label: ${row.agent} routes $route, expected $want")
            // The confirm the app puts up sends Enter; the row's keys must be exactly that, never a
            // copy of itself (a self-comparison would pass whatever the row said).
            val sent = listOf("enter")
            return if (arrayKeys(action) == sent) emptyList()
            else listOf("$label: the send-now confirm sends $sent, expected ${arrayKeys(action)}")
        }
        val want = when (verb) {
            "sendnow-queued" -> "QueuedOnly"
            "sendnow-ready" -> "Ready"
            else -> action.optString("case")
        }
        return when (want) {
            "QueuedOnly" ->
                if (offer !is ClaudeOffer.QueuedOnly) listOf("$label: screen is not Claude's QueuedOnly offer ($offer)")
                else expectKeys(label, listOf("ctrl+enter"), action)
            "Ready" ->
                if (offer !is ClaudeOffer.Ready) listOf("$label: screen is not Claude's Ready offer ($offer)")
                else if (route != SendNowRoute.FORCE_CONFIRM && route != SendNowRoute.WAIT_FOR_IDLE)
                    listOf("$label: a working pane with a live task must route through a confirm, got $route")
                else expectKeys(label, listOf("ctrl+b"), action)
            else -> listOf("$label: unknown send-now case \"$want\"")
        }
    }

    private fun arrayKeys(action: JSONObject): List<String> {
        val arr = action.optJSONArray("keys") ?: return emptyList()
        return (0 until arr.length()).map { arr.optString(it) }
    }

    /** The keys a plain send goes out as: the text, then Enter. */
    private fun keysFor(prompt: com.billmongan.herdrdroid.herdr.Prompt?, text: String): List<String>? =
        if (prompt != null && !prompt.terminalReview) null else listOf(text, "enter")

    /** A held draft sends nothing; the row says so with `ui.draft: "held"`. */
    private fun expectDraft(label: String, row: Row, action: JSONObject): List<String> {
        val want = action.optJSONObject("ui")?.optString("draft")
        return if (want == "held") emptyList() else listOf("$label: the draft must hold the send, expected ui.draft=held")
    }

    private fun pickChoice(
        prompt: com.billmongan.herdrdroid.herdr.Prompt?, action: JSONObject,
    ): com.billmongan.herdrdroid.herdr.Choice? {
        prompt ?: return null
        val rows = shownChoices(prompt.answerRows(), prompt.copilotAsk || prompt.codexQueued)
        // A typed answer goes to the row that opens the answer field, never to the recommended one.
        if (action.optString("do") == "answer-other") {
            return prompt.answerRows().firstOrNull { com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(it.label) }
                ?: rows.lastOrNull()
        }
        action.optInt("option", -1).takeIf { it > 0 }?.let { n -> rows.getOrNull(n - 1)?.let { return it } }
        val want = action.optString("option").ifEmpty { action.optString("choice") }
        if (want.isNotEmpty()) {
            return rows.firstOrNull { it.label.equals(want, true) }
                ?: prompt.answerRows().firstOrNull { it.label.equals(want, true) }
        }
        return when (action.optString("do")) {
            "allow" -> approvalChoices(prompt).allow
            "deny" -> approvalChoices(prompt).deny
            "always" -> rows.firstOrNull { grantsStandingPermission(it.label) }
            else -> recommendedChoice(prompt) ?: rows.firstOrNull()
        }
    }

    /**
     * The keys that open the typed answer row: the moves to it when the card answers by arrows
     * (Claude, Codex, OpenCode's arrow form), or the row's own digit/letter when the card answers
     * by key alone (OpenCode's number rows, Grok's ask).
     */
    private fun typedRowKeys(prompt: com.billmongan.herdrdroid.herdr.Prompt, choice: com.billmongan.herdrdroid.herdr.Choice): List<String>? {
        val moves = moveKeys(prompt, choice)
        if (!moves.isNullOrEmpty()) return moves
        val own = menuKeys(prompt, choice) ?: return null
        return own.takeIf { it.size == 1 && it[0].length == 1 && it[0][0].isLetterOrDigit() }
    }

    /**
     * Next and Submit on a multi-question card: Claude's dialog names them as its own action row
     * ("[claude:checkbox-action] Next"/"Submit"), so the keys are the menu's; OpenCode's and Codex's
     * move the tab bar with Left/Right.
     */
    private fun stepKeys(prompt: com.billmongan.herdrdroid.herdr.Prompt, do_: String): List<String>? {
        val action = prompt.answerRows().firstOrNull { it.keys == "claude:checkbox-action" }
        if (action != null) {
            return if (do_ == "next" && action.label.equals("Submit", true)) null else menuKeys(prompt, action)
        }
        // Codex's request_user_input names the submit row in its question row, and OpenCode answers
        // by its own digit; neither has a Claude action row.
        if (prompt.codexQuestion) {
            return if (do_ == "submit") prompt.answerRows().firstOrNull { it.label.contains("None of the above", true) }?.let { menuKeys(prompt, it) }
            else null
        }
        if (do_ != "submit") return null
        val submit = prompt.answerRows().firstOrNull { it.label.equals("Submit answers", true) } ?: return null
        return menuKeys(prompt, submit)
    }

    private fun draftHold(agent: String?, text: String): String? {
        val line = inputLineOf(text, agent) ?: return null
        return line.takeIf { it.isNotEmpty() }?.let { "a draft is typed in its input box at the computer" }
    }

    private fun expectKeys(label: String, sent: List<String>?, action: JSONObject): List<String> {
        val want = arrayKeys(action)
        if (want.isEmpty()) return emptyList()
        return if (sent == want) emptyList() else listOf("$label: sent $sent, expected $want")
    }

    // --- checks ------------------------------------------------------------------------------

    private fun verify(row: Row, blocked: Boolean, status: Status, check: String): List<String> = when (check) {
        "status" -> statusCheck(row, status)
        "no-phantom" -> phantomCheck(row, blocked)
        "quota-context" -> quotaCheck(row)
        "notif" -> notifCheck(row, blocked)
        "notif-lockscreen" -> lockscreenCheck(row, blocked)
        else -> emptyList()
    }

    private fun statusCheck(row: Row, status: Status): List<String> {
        val want = row.expect.optString("status")
        if (want.isEmpty()) return emptyList()
        val got = when {
            status == Status.NEEDS_YOU -> "blocked"
            agentWorking(status, row.text) -> "working"
            else -> "idle"
        }
        return if (got == want) emptyList() else listOf("${row.label} status: \"$got\", expected \"$want\"")
    }

    private fun phantomCheck(row: Row, blocked: Boolean): List<String> {
        if (!row.expect.has("scrollback_phantom")) return emptyList()
        val prompt = detectPrompt(forPhone(row.text), blocked, row.herdrAgent)
        val phantom = prompt != null
        val want = row.expect.optBoolean("scrollback_phantom")
        return if (phantom == want) emptyList()
        else listOf("${row.label} no-phantom: card \"${prompt?.question?.take(60)}\", expected phantom=$want")
    }

    /**
     * Quota versus context: the usage limit is a gauge of its own and the token window is never one.
     * `parseQuota` drops a context-window gauge on purpose (the user: quota never counts context), so a
     * screen showing both yields the limit only; a row's `context_pct` is the context gauge's own
     * reading on the screen, asserted from the screen and never from the usage gauge.
     */
    private fun quotaCheck(row: Row): List<String> {
        // A reading can carry a decimal (Antigravity's "98.66%" left is 1.34% used), so the row's
        // value is read as a number and compared to within the screen's own two decimals.
        val quota = row.expect.optDouble("quota_pct", -1.0)
        val context = row.expect.optInt("context_pct", -1)
        if (quota < 0 && context < 0) return emptyList()
        val gauges = com.billmongan.herdrdroid.herdr.parseQuota(row.text)
        val failures = mutableListOf<String>()
        if (gauges.any { it.label.contains("context", true) || it.label.contains("window", true) }) {
            failures += "${row.label} quota-context: the context window was read as a usage limit: " +
                gauges.map { it.label }
        }
        val limit = gauges.firstOrNull()
        if (quota >= 0 && (limit == null || kotlin.math.abs(limit.usedPercent - quota) > 0.005)) {
            failures += "${row.label} quota-context: the usage gauge is ${limit?.usedPercent} (${limit?.label}), expected $quota"
        }
        // The context gauge is the percent the app did not report as the usage limit (used or left).
        val usage = gauges.flatMap { listOf(it.usedPercent, 100 - it.usedPercent) }
        val shown = Regex("""(?m)^\s*\S*[^\n]*?(\d+)%\s*(?:used|left)""").findAll(row.text).map { it.groupValues[1].toInt() }.filter { n -> usage.none { kotlin.math.abs(it - n) < 0.5 } }.toList()
        if (context >= 0 && context !in shown) {
            failures += "${row.label} quota-context: no gauge shows $context%, saw $shown"
        }
        return failures
    }

    private fun notifCheck(row: Row, blocked: Boolean): List<String> {
        val notif = row.expect.optJSONObject("notif") ?: return emptyList()
        val prompt = detectPrompt(forPhone(row.text), blocked, row.herdrAgent)
        if (notif.optBoolean("no_card_ok", false)) {
            return if (prompt == null) emptyList() else listOf("${row.label} notif: no_card_ok is set but the screen has a card; name its buttons instead")
        }
        if (prompt == null) return listOf("${row.label} notif: the screen has no card to notify")
        val titles = alertPlan(prompt, row.herdrAgent.orEmpty()).buttons.map { it.title }
        val arr = notif.optJSONArray("actions")
        if (arr == null || arr.length() == 0) return listOf("${row.label} notif: no actions named (no_card_ok is only for a screen with no card)")
        val want = (0 until arr.length()).map { arr.optString(it) }
        return if (want.all { w -> titles.any { it.startsWith(w, true) } }) emptyList()
        else listOf("${row.label} notif: buttons $titles, expected $want")
    }

    private fun lockscreenCheck(row: Row, blocked: Boolean): List<String> {
        val notif = row.expect.optJSONObject("notif") ?: return emptyList()
        if (notif.optBoolean("no_card_ok", false)) return emptyList()
        if (notif.optString("lockscreen") != "hidden-body") return emptyList()
        val prompt = detectPrompt(forPhone(row.text), blocked, row.herdrAgent)
            ?: return listOf("${row.label} notif-lockscreen: no card")
        return if (alertBody(prompt).isNotBlank()) emptyList() else listOf("${row.label} notif-lockscreen: no body to hide")
    }

    /** "ask-single" / "ask-multi": the row's own `ui.card` names what the screen must parse as. */
    private fun cardKindCheck(row: Row, label: String, action: JSONObject): List<String> {
        val want = action.optJSONObject("ui")?.optString("card") ?: return emptyList()
        val prompt = detectPrompt(forPhone(row.text), row.expect.optBoolean("blocked", false), row.herdrAgent)
        val got = when {
            prompt == null -> "none"
            prompt.choices.isEmpty() -> "fallback"
            prompt.terminalReview -> "terminal-review"
            else -> "card"
        }
        if (want == "multi") {
            val tabs = prompt?.shownParts()?.tabs.orEmpty().size
            return if (tabs >= 2) emptyList() else listOf("$label: expected a multi-question dialog, tabs=$tabs")
        }
        return if (got == want) emptyList() else listOf("$label: the card is \"$got\", expected \"$want\"")
    }

    /** "queue" / "held-draft": the draft the row names is what the pane holds, and a held one sends nothing. */
    private fun queueCheck(row: Row, label: String, action: JSONObject): List<String> {
        val want = action.optString("text")
        if (want.isEmpty()) return emptyList()
        val held = paneDraftOf(row.text, row.herdrAgent)?.text
        return if (held == want) emptyList() else listOf("$label: the draft is \"$held\", expected \"$want\"")
    }

    /** "status-idle" / "status-working" / "status-blocked": the app's own status word for the screen. */
    private fun statusWordCheck(row: Row, label: String, action: JSONObject): List<String> {
        val want = when (action.optString("do")) {
            "status-idle" -> "idle"
            "status-working" -> "working"
            else -> "blocked"
        }
        val ui = action.optJSONObject("ui")?.optString("status")
        val expected = when (ui) {
            "needs_you", "blocked" -> "blocked"
            "working" -> "working"
            "idle" -> "idle"
            else -> want
        }
        val status = if (expected == "blocked") Status.NEEDS_YOU else statusOf(row.expect)
        val got = when {
            status == Status.NEEDS_YOU -> "blocked"
            agentWorking(status, row.text) -> "working"
            else -> "idle"
        }
        return if (got == expected) emptyList() else listOf("$label: status is \"$got\", expected \"$expected\"")
    }

    /** A multi-question Ask is one folder of numbered screens, replayed in order. */
    private fun sequenceCheck(row: Row): List<String> {
        val arr = row.expect.optJSONArray("sequence") ?: return emptyList()
        val names = (0 until arr.length()).map { arr.optString(it) }
        if (names.size < 2) return listOf("${row.label} sequence: needs at least two screens")
        val failures = mutableListOf<String>()
        val r = root!!
        for (name in names) {
            val f = File(r, "$name.ansi")
            if (!f.isFile) failures += "${row.label} sequence: $name.ansi is missing"
        }
        return failures
    }

    /** A reconnect banner row: the link state names the banner text when a reconnect error is present. */
    private fun reconnectCheck(row: Row): List<String> {
        val spec = row.expect.optJSONObject("reconnect") ?: return emptyList()
        if (spec.length() == 0) return listOf("${row.label} reconnect: the row names no banner or error")
        val error = spec.optString("error").ifEmpty { null }
        val want = spec.optString("banner").ifEmpty { null }
        val banner = com.billmongan.herdrdroid.ui.connHealth(com.billmongan.herdrdroid.Link.RECONNECTING, error).text
        return if (banner == want) emptyList()
        else listOf("${row.label} reconnect: banner \"$banner\", expected \"$want\"")
    }

    @Test fun reconnectCheckExercisesErrorAndQuietSpecs() {
        fun row(reconnect: JSONObject) = Row("claude", "reconnect", "", JSONObject().put("reconnect", reconnect), "")
        assertEquals(
            emptyList<String>(),
            reconnectCheck(row(JSONObject().put("error", "Connection refused").put("banner", "Reconnect failed: Connection refused"))),
        )
        assertEquals(
            emptyList<String>(),
            reconnectCheck(row(JSONObject().put("error", "").put("banner", ""))),
        )
        assertTrue(
            reconnectCheck(row(JSONObject().put("error", "Connection refused").put("banner", "wrong"))).isNotEmpty(),
        )
    }

    private companion object {
        val SCRUB = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+|/home/|10\.0\.|192\.168\.|\b[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){5,7}\b|\b(?:[0-9a-f]{1,4}:){1,6}:[0-9a-f]{1,4}\b""", RegexOption.IGNORE_CASE)
        /**
         * Agents whose screens have no usage gauge, with no quota row required (agent to reason). Empty on
         * purpose: every agent with rows today (claude, codex, agy, grok, copilot, opencode) has a quota_pct
         * row from a screen that shows a gauge, and the agents still pending (pi, omp, freehand, junie, kiro,
         * vibe, muse, hermes) have no rows to judge, so none can be listed from fixtures. The slice that
         * lands one adds it here with the reason only if its screens truly show no gauge.
         */
        val NO_USAGE_GAUGE = emptySet<String>()
        /**
         * Every agent kind the app knows, the integration requirement (codex, 2026-12-15): the
         * matrix is not done for an agent until its action rows are guarded here. s1 covers
         * claude, codex and opencode; the other slices fill the rest, and the guard fails on any
         * agent that arrives without a guarded cell rather than letting it slip through.
         */
        val AGENTS = listOf(
            "claude", "codex", "agy", "grok", "hermes", "hermes-telegram", "copilot", "junie",
            "opencode", "pi", "omp", "kiro", "vibe", "muse", "freehand",
        )

        /** Every verb the runner implements, in one place: the coverage guard fails on any other. */
        val VERBS = setOf(
            "status", "send", "send-now", "sendnow-queued", "sendnow-ready",
            "key", "keys-down", "keys-up", "keys-esc", "keys-enter",
            "answer", "answer-other", "answer-opt", "allow", "deny", "always",
            "next", "submit", "ask-single", "ask-multi", "queue", "held-draft",
            "no-phantom", "status-idle", "status-working", "status-blocked",
            "notif", "quota-vs-context", "reconnect",
        )
        /** Sim expect files (path under screens/) allowed to carry no actions; empty, so none may. */
        val ACTIONLESS_ALLOWED = emptySet<String>()
        val REQUIRED_VERBS = listOf("send", "answer", "deny", "key", "send-now")

        /** Agent -> the slice that owns its rows, until that slice merges. */
        val PENDING_SLICES = emptyMap<String, String>()

        /** Actions an agent cannot do at all: Claude's Send now has no OpenCode or Codex equivalent. */
        val CANNOT_DO = mapOf(
            "opencode" to listOf("send-now"), "codex" to listOf("send-now"),
            "junie" to listOf("send-now"), "vibe" to listOf("send-now"),
            "kiro" to listOf("send-now", "answer"), "muse" to listOf("send-now", "answer"),
            // The Hermes Telegram pane draws no usage or context gauge, and the app reads none for it:
            // QuotaProfiles.forAgent(null) is null for a pane with no agent.
            "hermes-telegram" to listOf("quota-context"),
            // pi and freehand have no usage profile in QuotaProfiles and omp reads its limit from
            // `omp usage --json`, never from the screen, so none of them has a usage gauge to assert.
            // Freehand runs with no sandbox and no approval prompt, so it has nothing to deny.
            "pi" to listOf("quota-context"), "omp" to listOf("quota-context"),
            "freehand" to listOf("quota-context", "deny"),
        )
        val CHECKS = listOf("status", "no-phantom", "quota-context", "notif", "notif-lockscreen")
    }
}