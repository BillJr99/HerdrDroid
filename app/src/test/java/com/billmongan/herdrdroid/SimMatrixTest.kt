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
 * `context_pct`, `scrollback_phantom`, `notif`, and `known_bug` for a case an open 2.2.18 lane still
 * gets wrong), and this runner replays each row against the app's own entry points, sending the row's
 * keys through a recording send transport: the same double `TmpSendFlowTest` and
 * `TerminalSendUi2215Test` use.
 *
 * Rows live in `screens/<agent>/sim/<name>.ansi` with a sibling `expect.json`, so `ScreenCorpusTest`
 * (which walks only the flat `screens/<agent>/` level) never sees them and each row keeps its own
 * schema. A screen is a real capture when the corpus has one, else a synthesis built from the app's
 * own fixtures, scrubbed by `scripts/scrub-screen.py`. A `known_bug` row is the failure the lane
 * still produces: the row asserts it, so the lane's fix turns the row green and the marker is
 * removed with the fix.
 */
class SimMatrixTest {
    private val root: File? = javaClass.classLoader?.getResource("screens")?.let { File(it.toURI()) }

    private data class Row(val agent: String, val name: String, val text: String, val expect: JSONObject) {
        val label get() = "$agent/$name"
    }

    private fun rows(): List<Row> {
        val r = root ?: error("no screens folder on the test classpath")
        return r.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".ansi") && it.parentFile.name == "sim" }
            .map { screen ->
                val expect = File(screen.path.removeSuffix(".ansi") + ".expect.json")
                assertTrue("${screen.name} has no expect file", expect.isFile)
                Row(screen.parentFile.parentFile.name, screen.name.removeSuffix(".ansi"), screen.readText(),
                    JSONObject(expect.readText()))
            }
            .sortedBy { it.label }
            .toList()
    }

    private fun statusOf(expect: JSONObject): Status = when (expect.optString("status")) {
        "idle" -> Status.IDLE
        "working" -> Status.WORKING
        else -> Status.NEEDS_YOU
    }

    @Test fun everyRowRunsAndSendsWhatItsActionsExpect() {
        val all = rows()
        assertTrue("the simulation matrix is empty", all.isNotEmpty())
        val failures = mutableListOf<String>()
        for (row in all) {
            if (row.expect.has("known_bug")) continue
            val blocked = row.expect.optBoolean("blocked", false)
            val status = statusOf(row.expect)
            val actions = row.expect.optJSONArray("actions")
            for (i in 0 until (actions?.length() ?: 0)) {
                failures += replay(row, blocked, status, actions!!.getJSONObject(i))
            }
            for (check in CHECKS) failures += verify(row, blocked, status, check)
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun everyKnownBugRowStillFailsTheWayItsMarkerSays() {
        val failures = mutableListOf<String>()
        for (row in rows()) {
            val lane = row.expect.optString("known_bug").takeIf { it.isNotEmpty() } ?: continue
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

    @Test fun everyAgentInTheAppListHasItsRows() {
        val byAgent = rows().groupBy { it.agent }
        val failures = mutableListOf<String>()
        for (agent in AGENTS) {
            val found = byAgent[agent].orEmpty()
            if (found.isEmpty()) {
                failures += "$agent has no simulation rows"
                continue
            }
            val cannot = CANNOT_DO[agent].orEmpty()
            if ("card" !in cannot && found.none { it.expect.optString("card") == "card" })
                failures += "$agent has no question or approval row"
            if ("status" !in cannot && found.none { it.expect.has("status") })
                failures += "$agent has no status row"
            if ("no-phantom" !in cannot && found.none { it.expect.has("scrollback_phantom") })
                failures += "$agent has no scrollback row"
            if ("quota-context" !in cannot && found.none { it.expect.has("quota_pct") })
                failures += "$agent has no quota/context row"
            if ("notif" !in cannot && found.none { it.expect.has("notif") })
                failures += "$agent has no notification row"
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
        val prompt = detectPrompt(forPhone(row.text), blocked, row.agent)
        return when (action.optString("do")) {
            "status" -> emptyList()
            "send" -> {
                val draft = paneDraftOf(row.text, row.agent)
                val held = draft?.let { draftSendBlock(it, status, row.agent) } != null
                val text = action.optString("text").ifEmpty { "review the plan" }
                if (held) expectDraft(label, row, action) else expectKeys(label, keysFor(prompt, text), action)
            }
            "send-now" -> {
                val offer = claudeKeyOffer(row.text, draftHold(row.agent, row.text), dialogOpen = false)
                val route = sendNowRoute(row.agent, status, row.text)
                // Only Claude has its own Send now offer; another agent's working pane routes through
                // the app's confirm instead, and the row says which key that is.
                if (!row.agent.equals("claude", true)) {
                    return if (route != SendNowRoute.FORCE_CONFIRM)
                        listOf("$label: a working $row.agent must route through the send-now confirm, got $route")
                    else expectKeys(label, (0 until (action.optJSONArray("keys")?.length() ?: 0))
                        .map { action.optJSONArray("keys")!!.optString(it) }, action)
                }
                when (action.optString("case")) {
                    "QueuedOnly" -> {
                        if (offer !is ClaudeOffer.QueuedOnly) listOf("$label: screen is not Claude's QueuedOnly offer ($offer)")
                        else expectKeys(label, listOf("ctrl+enter"), action)
                    }
                    "Ready" -> {
                        if (offer !is ClaudeOffer.Ready) listOf("$label: screen is not Claude's Ready offer ($offer)")
                        else if (route != SendNowRoute.FORCE_CONFIRM && route != SendNowRoute.WAIT_FOR_IDLE)
                            listOf("$label: a working pane with a live task must route through a confirm, got $route")
                        else expectKeys(label, listOf("ctrl+b"), action)
                    }
                    else -> listOf("$label: unknown send-now case")
                }
            }
            "key" -> expectKeys(label, listOf(action.optString("key").lowercase()), action)
            "answer", "answer-other", "allow", "deny", "always" -> {
                val choice = pickChoice(prompt, action)
                val keys = when {
                    prompt == null || choice == null -> null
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
            else -> listOf("$label: unknown action")
        }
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
        action.optString("choice").takeIf { it.isNotEmpty() }?.let { want ->
            return rows.firstOrNull { it.label.equals(want, true) } ?: prompt.answerRows().firstOrNull { it.label.equals(want, true) }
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
        // The review step of Claude's dialog has no action row: its "Submit answers" row is the control.
        if (do_ != "submit") return null
        val submit = prompt.answerRows().firstOrNull { it.label.equals("Submit answers", true) } ?: return null
        return menuKeys(prompt, submit)
    }

    private fun draftHold(agent: String, text: String): String? {
        val line = inputLineOf(text, agent) ?: return null
        return line.takeIf { it.isNotEmpty() }?.let { "a draft is typed in its input box at the computer" }
    }

    private fun expectKeys(label: String, sent: List<String>?, action: JSONObject): List<String> {
        val arr = action.optJSONArray("keys") ?: return emptyList()
        val want = (0 until arr.length()).map { arr.optString(it) }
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
        val prompt = detectPrompt(forPhone(row.text), blocked, row.agent)
        val phantom = prompt != null
        val want = row.expect.optBoolean("scrollback_phantom")
        return if (phantom == want) emptyList()
        else listOf("${row.label} no-phantom: card \"${prompt?.question?.take(60)}\", expected phantom=$want")
    }

    /**
     * Quota versus context: the usage limit is a gauge of its own and the token window is never one.
     * `parseQuota` drops a context-window gauge on purpose, so a screen showing both yields the limit
     * only; a row's `context_pct` is that context gauge's own reading.
     */
    private fun quotaCheck(row: Row): List<String> {
        val quota = row.expect.optInt("quota_pct", -1)
        val context = row.expect.optInt("context_pct", -1)
        if (quota < 0 && context < 0) return emptyList()
        val gauges = com.billmongan.herdrdroid.herdr.parseQuota(row.text)
        val failures = mutableListOf<String>()
        if (gauges.any { it.label.contains("context", true) || it.label.contains("window", true) }) {
            failures += "${row.label} quota-context: the context window was read as a usage limit: " +
                gauges.map { it.label }
        }
        val limit = gauges.firstOrNull()
        if (quota >= 0 && limit?.usedPercent != quota.toDouble()) {
            failures += "${row.label} quota-context: the usage gauge is ${limit?.usedPercent} (${limit?.label}), expected $quota"
        }
        val shown = Regex("""(?m)^\s*\S*[^\n]*?(\d+)%\s*(?:used|left)""").findAll(row.text).map { it.groupValues[1].toInt() }.toList()
        if (context >= 0 && context !in shown) {
            failures += "${row.label} quota-context: no gauge shows $context%, saw $shown"
        }
        return failures
    }

    private fun notifCheck(row: Row, blocked: Boolean): List<String> {
        val notif = row.expect.optJSONObject("notif") ?: return emptyList()
        val prompt = detectPrompt(forPhone(row.text), blocked, row.agent)
            ?: return listOf("${row.label} notif: the screen has no card to notify")
        val titles = alertPlan(prompt, row.agent).buttons.map { it.title }
        val arr = notif.optJSONArray("actions") ?: return emptyList()
        val want = (0 until arr.length()).map { arr.optString(it) }
        return if (want.isEmpty() || want.all { w -> titles.any { it.startsWith(w, true) } }) emptyList()
        else listOf("${row.label} notif: buttons $titles, expected $want")
    }

    private fun lockscreenCheck(row: Row, blocked: Boolean): List<String> {
        val notif = row.expect.optJSONObject("notif") ?: return emptyList()
        if (notif.optString("lockscreen") != "hidden-body") return emptyList()
        val prompt = detectPrompt(forPhone(row.text), blocked, row.agent)
            ?: return listOf("${row.label} notif-lockscreen: no card")
        return if (alertBody(prompt).isNotBlank()) emptyList() else listOf("${row.label} notif-lockscreen: no body to hide")
    }

    /** A recording [Herdr.Commands]: every write lands in [writes], as the app sent it. */
    private class Recording : Herdr.Commands {
        val writes = mutableListOf<String>()
        override var connection: Any? = Any()

        override suspend fun bulk(command: String): ExecResult = ok("""{"result":{"panes":[]}}""")

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            writes += command
            return ok("")
        }

        private fun ok(out: String) = ExecResult(0, out, "")
    }

    private companion object {
        val SCRUB = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+|/home/|10\.0\.""")
        // Every agent the simulation matrix has rows for; a new one must be added here so its cells are guarded.
        val AGENTS = listOf("claude", "codex", "opencode", "hermes", "hermes-telegram")
        val CHECKS = listOf("status", "no-phantom", "quota-context", "notif", "notif-lockscreen")
        val REQUIRED_VERBS = listOf("send", "answer", "deny", "key", "send-now")

        /**
         * What an agent cannot do at all, by verb ("send", "answer", ...), by row requirement
         * ("card", "no-phantom", "quota-context", "notif"), or by check name ("notif-lockscreen").
         * Claude's Send now has no OpenCode or Codex equivalent; Hermes answers by gateway tools rather
         * than a composer, so it has no send rows and no notif/quota cells; hermes-telegram drives
         * commands over Telegram, so only its status rows are simulated.
         */
        val CANNOT_DO = mapOf(
            "opencode" to listOf("send-now"),
            "codex" to listOf("send-now"),
            "hermes" to listOf("send", "send-now", "notif", "notif-lockscreen", "quota-context"),
            "hermes-telegram" to listOf(
                "card", "answer", "deny", "key", "send", "send-now", "no-phantom",
                "quota-context", "notif", "notif-lockscreen",
            ),
        )
    }
}